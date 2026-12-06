#include "Metronome.h"

#include <cmath>

namespace keys {

namespace {
constexpr float kTwoPi = 6.28318530718f;
constexpr double kLeadSeconds = 0.06;  // first click lands this far ahead so it is never truncated

struct ClickVoicing { float freq; float amp; float decaySeconds; };

ClickVoicing voicingFor(uint8_t type) {
    switch (type) {
        case kClickAccent: return {1760.f, 1.00f, 0.030f};
        case kClickBeat: return {1320.f, 0.70f, 0.025f};
        case kClickSubdivision: return {990.f, 0.40f, 0.018f};
        case kClickCountInAccent: return {2093.f, 0.90f, 0.030f};
        case kClickCountIn:
        default: return {1568.f, 0.65f, 0.025f};
    }
}
}  // namespace

void Metronome::setSampleRate(int sampleRate) {
    sampleRate_ = sampleRate > 0 ? sampleRate : 48000;
}

const ClickPattern& Metronome::patternForBar(int64_t bar) const {
    return bar < config_.countInBars ? config_.countIn : config_.main;
}

int64_t Metronome::clickFrame(int64_t bar, int idx) const {
    const ClickPattern& p = patternForBar(bar);
    return static_cast<int64_t>(std::llround(anchor_ + static_cast<double>(bar) * framesPerBar_ + p.beatPos[idx] * framesPerBeat_));
}

void Metronome::advanceCursor() {
    // Moves to the next click, skipping empty bars (bounded: an empty main pattern just yields no clicks).
    idx_++;
    for (int guard = 0; guard < 4; ++guard) {
        const ClickPattern& p = patternForBar(bar_);
        if (idx_ < p.count) {
            nextFrame_ = clickFrame(bar_, idx_);
            return;
        }
        bar_++;
        idx_ = 0;
    }
    // No clicks in any pattern: park the cursor far in the future.
    nextFrame_ = INT64_MAX;
}

void Metronome::seekTo(int64_t frame) {
    if (framesPerBar_ <= 0.0) { nextFrame_ = INT64_MAX; return; }
    double rel = (static_cast<double>(frame) - anchor_) / framesPerBar_;
    bar_ = rel < 0 ? 0 : static_cast<int64_t>(std::floor(rel));
    idx_ = -1;
    advanceCursor();
    for (int guard = 0; guard < ClickPattern::kMaxClicks * 2 && nextFrame_ < frame; ++guard) advanceCursor();
}

int64_t Metronome::start(const MetronomeConfig& config, int64_t nowFrame, bool keepPhase) {
    const bool canKeepPhase = keepPhase && running_ && config.beatsPerBar == config_.beatsPerBar;
    const double oldFramesPerBeat = framesPerBeat_;
    const double oldAnchor = anchor_;
    const int oldCountIn = config_.countInBars;

    config_ = config;
    const double bpm = config_.bpm > 1.0 ? config_.bpm : 1.0;
    framesPerBeat_ = sampleRate_ * 60.0 / bpm;
    framesPerBar_ = framesPerBeat_ * (config_.beatsPerBar > 0 ? config_.beatsPerBar : 4);

    if (canKeepPhase) {
        // Keep the musical position: same beat count since the anchor, new tempo from here on.
        const double beatsSoFar = (static_cast<double>(nowFrame) - oldAnchor) / oldFramesPerBeat;
        config_.countInBars = oldCountIn;
        anchor_ = static_cast<double>(nowFrame) - beatsSoFar * framesPerBeat_;
    } else {
        anchor_ = static_cast<double>(nowFrame) + kLeadSeconds * sampleRate_;
    }
    running_ = true;
    seekTo(nowFrame);
    return static_cast<int64_t>(std::llround(anchor_));
}

void Metronome::stop() {
    running_ = false;
}

void Metronome::trigger(uint8_t type) {
    // Reuse a free voice, else the oldest one.
    int slot = 0;
    int32_t oldest = -1;
    for (int i = 0; i < kVoices; ++i) {
        if (!voices_[i].active) { slot = i; oldest = -2; break; }
        if (voices_[i].age > oldest) { oldest = voices_[i].age; slot = i; }
    }
    const ClickVoicing v = voicingFor(type);
    ClickVoice& voice = voices_[slot];
    voice.active = true;
    voice.phase = 0.f;
    voice.phaseInc = kTwoPi * v.freq / static_cast<float>(sampleRate_);
    voice.amp = v.amp * config_.volume;
    voice.decay = std::exp(-1.f / (v.decaySeconds * static_cast<float>(sampleRate_)));
    voice.age = 0;
}

void Metronome::render(float* stereo, int32_t numFrames, int64_t firstFrame) {
    const int32_t attackFrames = sampleRate_ / 1000 + 1;  // 1 ms attack avoids a DC click
    const int32_t transientFrames = sampleRate_ / 1000;
    for (int32_t i = 0; i < numFrames; ++i) {
        const int64_t frame = firstFrame + i;
        while (running_ && nextFrame_ <= frame) {
            // Clicks scheduled in the past by more than one buffer are skipped, not played late.
            if (frame - nextFrame_ <= numFrames) {
                const ClickPattern& p = patternForBar(bar_);
                const uint8_t type = p.type[idx_];
                trigger(type);
                if (type != kClickSubdivision) {
                    const bool countIn = bar_ < config_.countInBars;
                    BeatRecord rec{};
                    rec.frame = nextFrame_;
                    rec.bar = static_cast<int32_t>(bar_ - config_.countInBars);
                    rec.beat = static_cast<int16_t>(std::floor(p.beatPos[idx_] + 1e-6));
                    rec.flags = static_cast<int16_t>((countIn ? 1 : 0) | ((type == kClickAccent || type == kClickCountInAccent) ? 2 : 0));
                    beats_.push(rec);
                }
            }
            advanceCursor();
        }

        float sample = 0.f;
        for (ClickVoice& v : voices_) {
            if (!v.active) continue;
            float env = v.amp;
            if (v.age < attackFrames) env *= static_cast<float>(v.age) / static_cast<float>(attackFrames);
            float s = std::sin(v.phase) * env;
            if (v.age < transientFrames) {
                noiseSeed_ = noiseSeed_ * 1664525u + 1013904223u;
                s += (static_cast<float>(noiseSeed_ >> 9) * (1.f / 4194304.f) - 1.f) * 0.25f * v.amp;
            }
            sample += s;
            v.phase += v.phaseInc;
            if (v.phase > kTwoPi) v.phase -= kTwoPi;
            v.amp *= v.decay;
            v.age++;
            if (v.amp < 1e-4f) v.active = false;
        }
        stereo[2 * i] += sample;
        stereo[2 * i + 1] += sample;
    }
}

}  // namespace keys
