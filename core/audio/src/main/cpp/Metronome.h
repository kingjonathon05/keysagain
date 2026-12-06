#pragma once

#include <cstdint>

#include "SpscQueue.h"

namespace keys {

enum ClickType : uint8_t {
    kClickAccent = 0,
    kClickBeat = 1,
    kClickSubdivision = 2,
    kClickCountInAccent = 3,
    kClickCountIn = 4,
};

/** One bar of clicks. Positions are in quarter-note beats from the start of the bar, ascending. */
struct ClickPattern {
    static constexpr int kMaxClicks = 128;
    int count = 0;
    double beatPos[kMaxClicks] = {};
    uint8_t type[kMaxClicks] = {};
};

struct MetronomeConfig {
    double bpm = 120.0;
    int beatsPerBar = 4;
    int countInBars = 0;
    float volume = 0.8f;
    ClickPattern main;
    ClickPattern countIn;
};

/** A beat (not a subdivision) that was scheduled, for the UI and for latency calibration. */
struct BeatRecord {
    int64_t frame;   // absolute output frame index of the click onset
    int32_t bar;     // bar number; count-in bars are negative (-countInBars .. -1), the first real bar is 0
    int16_t beat;    // beat within the bar, 0-based
    int16_t flags;   // bit 0: count-in, bit 1: accented
};

/**
 * Sample-accurate metronome. Click onsets are computed from a fractional anchor frame, so there is no drift
 * however long it runs, and each click starts on its exact sample inside the buffer. Only touched from the
 * audio thread (except [beats], which is the consumer-facing queue).
 */
class Metronome {
public:
    void setSampleRate(int sampleRate);

    /**
     * Starts (or retunes) the metronome. When [keepPhase] is set and it is already running with the same
     * bar length in beats, the beat phase continues smoothly at the new tempo instead of restarting.
     * Returns the anchor frame of bar 0 of the count-in (or of the first bar when there is no count-in).
     */
    int64_t start(const MetronomeConfig& config, int64_t nowFrame, bool keepPhase);
    void stop();
    bool isRunning() const { return running_; }

    /** Mixes clicks into an interleaved stereo buffer whose first frame has absolute index [firstFrame]. */
    void render(float* stereo, int32_t numFrames, int64_t firstFrame);

    SpscQueue<BeatRecord, 256>& beats() { return beats_; }

private:
    struct ClickVoice {
        bool active = false;
        float phase = 0.f;
        float phaseInc = 0.f;
        float amp = 0.f;
        float decay = 0.f;
        int32_t age = 0;
    };

    const ClickPattern& patternForBar(int64_t bar) const;
    int64_t clickFrame(int64_t bar, int idx) const;
    void seekTo(int64_t frame);
    void advanceCursor();
    void trigger(uint8_t type);

    MetronomeConfig config_;
    bool running_ = false;
    int sampleRate_ = 48000;
    double framesPerBeat_ = 24000.0;
    double framesPerBar_ = 96000.0;
    double anchor_ = 0.0;  // fractional frame of bar 0
    int64_t bar_ = 0;      // cursor: next click to fire
    int idx_ = 0;
    int64_t nextFrame_ = 0;
    uint32_t noiseSeed_ = 0x12345678u;

    static constexpr int kVoices = 6;
    ClickVoice voices_[kVoices];
    SpscQueue<BeatRecord, 256> beats_;
};

}  // namespace keys
