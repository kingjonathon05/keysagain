#pragma once

#include <cstdint>

namespace keys {

/**
 * Fallback piano used when the SoundFont cannot be loaded: a modal (additive) model with stiff-string
 * inharmonicity, two-stage decay (prompt + aftersound), velocity-dependent brightness, a hammer thump, damper
 * release and sustain pedal. Fixed voice pool, no allocation after construction; audio thread only.
 */
class ModalPiano {
public:
    void setSampleRate(int sampleRate);
    void noteOn(int channel, int note, int velocity);
    void noteOff(int channel, int note);
    void setSustain(int channel, bool down);
    void allNotesOff();
    void soundsOff();
    /** Writes (does not mix) interleaved stereo. */
    void render(float* stereo, int32_t numFrames);
    int activeVoices() const;

private:
    static constexpr int kVoices = 40;
    static constexpr int kPartials = 14;

    struct Voice {
        bool active = false;
        bool held = false;       // key down
        bool sustained = false;  // released while the pedal is down
        int channel = 0;
        int note = 0;
        uint32_t startOrder = 0;
        int partials = 0;
        float re[kPartials];     // oscillator state (rotating phasor)
        float im[kPartials];
        float cosw[kPartials];
        float sinw[kPartials];
        float fastAmp[kPartials];
        float slowAmp[kPartials];
        float fastDecay[kPartials];
        float slowDecay[kPartials];
        float damp = 1.f;        // per-sample multiplier once released (1 = no damping)
        float level = 1.f;
        float panL = 0.7f, panR = 0.7f;
        int32_t age = 0;
        float thump = 0.f;       // hammer noise envelope
        float thumpLp = 0.f;
    };

    void startVoice(Voice& v, int channel, int note, int velocity);
    void release(Voice& v);

    Voice voices_[kVoices];
    bool sustain_[16] = {};
    int sampleRate_ = 48000;
    uint32_t order_ = 0;
    uint32_t noise_ = 0x9E3779B9u;
};

}  // namespace keys
