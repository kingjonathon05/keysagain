#include "AudioEngine.h"

#include <android/log.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <thread>

#include "third_party/tsf.h"

#define LOG_TAG "KeysAudio"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace keys {

namespace {
constexpr int kMaxSoundFontVoices = 96;
constexpr float kSoundFontGainDb = -4.0f;

inline float softClip(float x) {
    // Transparent below ~-3 dBFS, smooth saturation above, never exceeds +-1.
    const float ax = std::fabs(x);
    if (ax < 0.7f) return x;
    const float sign = x < 0.f ? -1.f : 1.f;
    const float over = (ax - 0.7f) / 0.3f;
    return sign * (0.7f + 0.3f * (over / (1.f + over)));
}

void copyPattern(ClickPattern& dst, const double* pos, const int32_t* types, int32_t count) {
    const int n = std::min<int32_t>(count, ClickPattern::kMaxClicks);
    dst.count = n;
    for (int i = 0; i < n; ++i) {
        dst.beatPos[i] = pos[i];
        dst.type[i] = static_cast<uint8_t>(types[i]);
    }
}
}  // namespace

AudioEngine& AudioEngine::instance() {
    static AudioEngine engine;
    return engine;
}

bool AudioEngine::loadSoundFont(const void* data, int32_t size) {
    std::lock_guard<std::mutex> lock(lifecycleMutex_);
    if (running_.load()) return false;
    tsf* loaded = tsf_load_memory(data, size);
    if (!loaded) {
        LOGW("SoundFont failed to load; using the modal piano");
        return false;
    }
    // Pre-allocate everything the audio thread will touch: the voice pool and all 16 channels.
    tsf_set_max_voices(loaded, kMaxSoundFontVoices);
    for (int ch = 15; ch >= 0; --ch) tsf_channel_set_presetindex(loaded, ch, 0);
    if (soundFont_) tsf_close(soundFont_);
    soundFont_ = loaded;
    LOGI("SoundFont loaded: %d presets", tsf_get_presetcount(loaded));
    return true;
}

bool AudioEngine::openStreamLocked() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setUsage(oboe::Usage::Game)
        ->setContentType(oboe::ContentType::Music)
        ->setFormatConversionAllowed(true)
        ->setChannelConversionAllowed(true)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    oboe::Result result = builder.openStream(stream_);
    if (result != oboe::Result::OK) {
        LOGW("Exclusive low-latency open failed (%s); retrying shared", oboe::convertToText(result));
        builder.setSharingMode(oboe::SharingMode::Shared);
        result = builder.openStream(stream_);
    }
    if (result != oboe::Result::OK) {
        LOGW("Could not open output stream: %s", oboe::convertToText(result));
        stream_.reset();
        return false;
    }

    // Tune for latency: two bursts is the smallest glitch-free buffer on most devices.
    const int32_t burst = stream_->getFramesPerBurst();
    if (burst > 0) stream_->setBufferSizeInFrames(burst * 2);

    const int32_t sr = stream_->getSampleRate();
    sampleRate_.store(sr);
    framesPerBurst_.store(burst);
    bufferSize_.store(stream_->getBufferSizeInFrames());
    exclusive_.store(stream_->getSharingMode() == oboe::SharingMode::Exclusive);

    framesRendered_ = 0;
    commands_.clear();  // safe: the callback is not running yet
    metronome_.stop();
    metronome_.setSampleRate(sr);
    modal_.setSampleRate(sr);
    modal_.soundsOff();
    if (soundFont_) {
        tsf_set_output(soundFont_, TSF_STEREO_INTERLEAVED, sr, kSoundFontGainDb);
        tsf_reset(soundFont_);
        for (int ch = 15; ch >= 0; --ch) tsf_channel_set_presetindex(soundFont_, ch, 0);
    }
    for (bool& s : sustain_) s = false;

    result = stream_->requestStart();
    if (result != oboe::Result::OK) {
        LOGW("Could not start output stream: %s", oboe::convertToText(result));
        stream_->close();
        stream_.reset();
        return false;
    }
    running_.store(true, std::memory_order_release);
    LOGI("Output stream: %d Hz, burst %d, buffer %d, %s, api %d", sr, burst, stream_->getBufferSizeInFrames(),
         exclusive_.load() ? "exclusive" : "shared", static_cast<int>(stream_->getAudioApi()));

    if (metronomeWanted_) {
        // Re-arm the metronome on the fresh stream (e.g. after a headphone change).
        for (int i = 0; i < kConfigSlots; ++i) {
            bool expected = false;
            if (slotBusy_[i].compare_exchange_strong(expected, true)) {
                slots_[i] = desiredMetronome_;
                push(Command{Cmd::SetMetronome, 0, 0, 0, i});
                break;
            }
        }
    }
    return true;
}

void AudioEngine::closeStreamLocked() {
    running_.store(false, std::memory_order_release);
    if (stream_) {
        stream_->stop();
        stream_->close();
        stream_.reset();
    }
    metronomeAnchor_.store(-1);
    for (auto& busy : slotBusy_) busy.store(false);
}

bool AudioEngine::start() {
    std::lock_guard<std::mutex> lock(lifecycleMutex_);
    wantRunning_ = true;
    if (running_.load()) return true;
    return openStreamLocked();
}

void AudioEngine::stop() {
    std::lock_guard<std::mutex> lock(lifecycleMutex_);
    wantRunning_ = false;
    closeStreamLocked();
}

void AudioEngine::onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) {
    LOGW("Stream closed with %s", oboe::convertToText(error));
    // Called on an Oboe-owned thread; restart on our own so the callback returns promptly.
    std::thread([this]() { restartAfterDisconnect(); }).detach();
}

void AudioEngine::restartAfterDisconnect() {
    std::lock_guard<std::mutex> lock(lifecycleMutex_);
    running_.store(false, std::memory_order_release);
    stream_.reset();
    for (auto& busy : slotBusy_) busy.store(false);
    if (wantRunning_) openStreamLocked();
}

bool AudioEngine::push(const Command& c) {
    std::lock_guard<std::mutex> lock(producerMutex_);
    return commands_.push(c);
}

void AudioEngine::noteOn(int channel, int note, int velocity) {
    if (!isRunning()) return;  // never queue notes that would sound late
    push(Command{Cmd::NoteOn, static_cast<uint8_t>(channel & 15), static_cast<uint8_t>(note & 127),
                 static_cast<uint8_t>(std::clamp(velocity, 0, 127)), 0});
}

void AudioEngine::noteOff(int channel, int note) {
    if (!isRunning()) return;
    push(Command{Cmd::NoteOff, static_cast<uint8_t>(channel & 15), static_cast<uint8_t>(note & 127), 0, 0});
}

void AudioEngine::control(int channel, int controller, int value) {
    if (!isRunning()) return;
    push(Command{Cmd::Control, static_cast<uint8_t>(channel & 15), static_cast<uint8_t>(controller & 127),
                 static_cast<uint8_t>(std::clamp(value, 0, 127)), 0});
}

void AudioEngine::program(int channel, int program) {
    if (!isRunning()) return;
    push(Command{Cmd::Program, static_cast<uint8_t>(channel & 15), static_cast<uint8_t>(program & 127), 0, 0});
}

void AudioEngine::allNotesOff() {
    if (!isRunning()) return;
    push(Command{Cmd::AllNotesOff, 0, 0, 0, 0});
}

bool AudioEngine::setMetronome(const double* beatPos, const int32_t* types, int32_t count,
                               const double* countInPos, const int32_t* countInTypes, int32_t countInCount,
                               double bpm, int32_t beatsPerBar, int32_t countInBars, float volume) {
    std::lock_guard<std::mutex> lock(lifecycleMutex_);
    MetronomeConfig& cfg = desiredMetronome_;
    cfg.bpm = bpm;
    cfg.beatsPerBar = beatsPerBar;
    cfg.countInBars = countInBars;
    cfg.volume = std::clamp(volume, 0.f, 1.f);
    copyPattern(cfg.main, beatPos, types, count);
    copyPattern(cfg.countIn, countInPos, countInTypes, countInCount);
    metronomeWanted_ = true;
    if (!running_.load()) return true;  // applied when the stream starts
    for (int i = 0; i < kConfigSlots; ++i) {
        bool expected = false;
        if (slotBusy_[i].compare_exchange_strong(expected, true)) {
            slots_[i] = cfg;
            if (push(Command{Cmd::SetMetronome, 0, 0, 0, i})) return true;
            slotBusy_[i].store(false);
            return false;
        }
    }
    LOGW("No free metronome slot");
    return false;
}

void AudioEngine::stopMetronome() {
    std::lock_guard<std::mutex> lock(lifecycleMutex_);
    metronomeWanted_ = false;
    if (running_.load()) push(Command{Cmd::StopMetronome, 0, 0, 0, 0});
    metronomeAnchor_.store(-1);
}

void AudioEngine::applyCommand(const Command& c) {
    switch (c.type) {
        case Cmd::NoteOn:
            if (soundFont_) tsf_channel_note_on(soundFont_, c.channel, c.a, c.b / 127.f);
            else modal_.noteOn(c.channel, c.a, c.b);
            break;
        case Cmd::NoteOff:
            if (soundFont_) tsf_channel_note_off(soundFont_, c.channel, c.a);
            else modal_.noteOff(c.channel, c.a);
            break;
        case Cmd::Control:
            if (soundFont_) {
                tsf_channel_midi_control(soundFont_, c.channel, c.a, c.b);
            } else if (c.a == 64) {
                modal_.setSustain(c.channel, c.b >= 64);
            } else if (c.a == 120) {
                modal_.soundsOff();
            } else if (c.a == 123) {
                modal_.allNotesOff();
            }
            break;
        case Cmd::Program:
            if (soundFont_) {
                int index = tsf_get_presetindex(soundFont_, c.channel == 9 ? 128 : 0, c.a);
                if (index < 0) index = tsf_get_presetindex(soundFont_, 0, c.a);
                if (index < 0) index = 0;  // the bundled font is piano-only: keep the piano
                tsf_channel_set_presetindex(soundFont_, c.channel, index);
            }
            break;
        case Cmd::AllNotesOff:
            if (soundFont_) {
                for (int ch = 0; ch < 16; ++ch) {
                    tsf_channel_set_sustain(soundFont_, ch, 0);
                    tsf_channel_note_off_all(soundFont_, ch);
                }
            } else {
                modal_.allNotesOff();
            }
            break;
        case Cmd::SetMetronome: {
            const int slot = c.slot;
            const bool wasRunning = metronome_.isRunning();
            const int64_t anchor = metronome_.start(slots_[slot], framesRendered_, wasRunning && slots_[slot].countInBars == 0);
            slotBusy_[slot].store(false, std::memory_order_release);
            metronomeAnchor_.store(anchor, std::memory_order_release);
            metronomeGeneration_.fetch_add(1, std::memory_order_acq_rel);
            break;
        }
        case Cmd::StopMetronome:
            metronome_.stop();
            break;
    }
}

oboe::DataCallbackResult AudioEngine::onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) {
    Command c{};
    while (commands_.pop(c)) applyCommand(c);

    float* out = static_cast<float*>(audioData);
    const int32_t channels = stream->getChannelCount();
    if (channels == 2) {
        if (soundFont_) {
            tsf_render_float(soundFont_, out, numFrames, 0);
        } else {
            modal_.render(out, numFrames);
        }
        metronome_.render(out, numFrames, framesRendered_);
        for (int32_t i = 0; i < numFrames * 2; ++i) out[i] = softClip(out[i]);
    } else {
        // Conversion is allowed so this should not happen; output silence rather than garbage.
        std::memset(out, 0, sizeof(float) * numFrames * channels);
    }
    framesRendered_ += numFrames;
    activeVoices_.store(soundFont_ ? tsf_active_voice_count(soundFont_) : modal_.activeVoices(), std::memory_order_relaxed);
    return oboe::DataCallbackResult::Continue;
}

int32_t AudioEngine::drainBeats(int64_t* frames, int32_t* meta, int32_t max) {
    int32_t n = 0;
    BeatRecord rec{};
    while (n < max && metronome_.beats().pop(rec)) {
        frames[n] = rec.frame;
        // meta: bits 0-15 beat, bits 16-17 flags, bar in the upper 14 bits (signed)
        meta[n] = static_cast<int32_t>((static_cast<uint32_t>(rec.bar) << 18) | ((rec.flags & 3u) << 16) | (static_cast<uint32_t>(rec.beat) & 0xFFFFu));
        n++;
    }
    return n;
}

int64_t AudioEngine::frameToNanos(int64_t frame) {
    std::lock_guard<std::mutex> lock(lifecycleMutex_);
    if (!stream_ || !running_.load()) return -1;
    auto ts = stream_->getTimestamp(CLOCK_MONOTONIC);
    const int32_t sr = sampleRate_.load();
    if (!ts || sr <= 0) {
        // No hardware timestamp yet: estimate from what has been written and the current latency.
        auto latency = stream_->calculateLatencyMillis();
        struct timespec now{};
        clock_gettime(CLOCK_MONOTONIC, &now);
        const int64_t nowNs = static_cast<int64_t>(now.tv_sec) * 1000000000LL + now.tv_nsec;
        const int64_t written = stream_->getFramesWritten();
        const double latencyNs = latency ? latency.value() * 1e6 : 0.0;
        return nowNs + static_cast<int64_t>(latencyNs + (frame - written) * 1e9 / sr);
    }
    const oboe::FrameTimestamp t = ts.value();
    return t.timestamp + static_cast<int64_t>((frame - t.position) * 1e9 / sr);
}

double AudioEngine::latencyMillis() {
    std::lock_guard<std::mutex> lock(lifecycleMutex_);
    if (!stream_ || !running_.load()) return -1.0;
    auto latency = stream_->calculateLatencyMillis();
    if (latency) return latency.value();
    // Fall back to the buffer size when the device cannot report a timestamp.
    const int32_t sr = sampleRate_.load();
    return sr > 0 ? stream_->getBufferSizeInFrames() * 1000.0 / sr : -1.0;
}

int32_t AudioEngine::xRunCount() {
    std::lock_guard<std::mutex> lock(lifecycleMutex_);
    if (!stream_) return 0;
    auto x = stream_->getXRunCount();
    return x ? x.value() : 0;
}

}  // namespace keys
