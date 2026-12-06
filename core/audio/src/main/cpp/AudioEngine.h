#pragma once

#include <oboe/Oboe.h>

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>

#include "Metronome.h"
#include "ModalPiano.h"
#include "SpscQueue.h"

struct tsf;

namespace keys {

/**
 * Low-latency output engine: one Oboe stream (LowLatency, Exclusive where available, float stereo, buffer
 * at 2x burst) rendering the SoundFont piano (TinySoundFont) or the modal fallback, plus the metronome.
 * Every control call is a non-blocking push onto a lock-free queue that the audio callback drains, so the
 * audio thread never takes a lock or allocates.
 */
class AudioEngine : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    static AudioEngine& instance();

    /** Must be called while stopped. Takes a copy of the data. */
    bool loadSoundFont(const void* data, int32_t size);
    bool start();
    void stop();
    bool isRunning() const { return running_.load(std::memory_order_acquire); }

    void noteOn(int channel, int note, int velocity);
    void noteOff(int channel, int note);
    void control(int channel, int controller, int value);
    void program(int channel, int program);
    void allNotesOff();

    bool setMetronome(const double* beatPos, const int32_t* types, int32_t count,
                      const double* countInPos, const int32_t* countInTypes, int32_t countInCount,
                      double bpm, int32_t beatsPerBar, int32_t countInBars, float volume);
    void stopMetronome();
    /** Absolute frame of bar 0 of the latest metronome start, or -1. Bumps [metronomeGeneration] when it changes. */
    int64_t metronomeAnchorFrame() const { return metronomeAnchor_.load(std::memory_order_acquire); }
    int32_t metronomeGeneration() const { return metronomeGeneration_.load(std::memory_order_acquire); }

    int32_t drainBeats(int64_t* frames, int32_t* meta, int32_t max);
    /** Presentation time (CLOCK_MONOTONIC ns, same clock as System.nanoTime) of an output frame, or -1. */
    int64_t frameToNanos(int64_t frame);
    double latencyMillis();

    int32_t sampleRate() const { return sampleRate_.load(); }
    int32_t framesPerBurst() const { return framesPerBurst_.load(); }
    int32_t bufferSizeFrames() const { return bufferSize_.load(); }
    bool isExclusive() const { return exclusive_.load(); }
    bool usingSoundFont() const { return soundFont_ != nullptr; }
    int32_t activeVoices() const { return activeVoices_.load(std::memory_order_relaxed); }
    int32_t xRunCount();

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    enum class Cmd : uint8_t { NoteOn, NoteOff, Control, Program, AllNotesOff, SetMetronome, StopMetronome };
    struct Command {
        Cmd type;
        uint8_t channel;
        uint8_t a;
        uint8_t b;
        int32_t slot;
    };
    static constexpr int kConfigSlots = 4;

    AudioEngine() = default;
    bool openStreamLocked();
    void closeStreamLocked();
    bool push(const Command& c);
    void applyCommand(const Command& c);
    void restartAfterDisconnect();

    std::mutex lifecycleMutex_;
    std::mutex producerMutex_;
    std::shared_ptr<oboe::AudioStream> stream_;
    SpscQueue<Command, 2048> commands_;

    tsf* soundFont_ = nullptr;
    ModalPiano modal_;
    Metronome metronome_;

    MetronomeConfig slots_[kConfigSlots];
    std::atomic<bool> slotBusy_[kConfigSlots] = {};
    MetronomeConfig desiredMetronome_;    // producer side copy, re-applied after a restart
    bool metronomeWanted_ = false;

    std::atomic<bool> running_{false};
    bool wantRunning_ = false;
    int64_t framesRendered_ = 0;          // audio thread only
    std::atomic<int64_t> metronomeAnchor_{-1};
    std::atomic<int32_t> metronomeGeneration_{0};
    std::atomic<int32_t> activeVoices_{0};
    std::atomic<int32_t> sampleRate_{48000};
    std::atomic<int32_t> framesPerBurst_{0};
    std::atomic<int32_t> bufferSize_{0};
    std::atomic<bool> exclusive_{false};
    bool sustain_[16] = {};
};

}  // namespace keys
