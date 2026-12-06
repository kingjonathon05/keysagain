#include "ModalPiano.h"

#include <algorithm>
#include <cmath>

namespace keys {

namespace {
constexpr float kPi = 3.14159265359f;
constexpr int kHighestDampedNote = 88;  // E6: real pianos have no dampers above roughly here
}

void ModalPiano::setSampleRate(int sampleRate) {
    sampleRate_ = sampleRate > 0 ? sampleRate : 48000;
}

void ModalPiano::startVoice(Voice& v, int channel, int note, int velocity) {
    const float sr = static_cast<float>(sampleRate_);
    const float vel = std::clamp(velocity / 127.f, 0.f, 1.f);
    const float f0 = 440.f * std::pow(2.f, (note - 69) / 12.f);
    // Stiff-string inharmonicity grows towards the treble.
    const float b = 0.00006f * std::pow(2.f, (note - 21) / 20.f);
    // Decay times: long in the bass, short in the treble.
    const float keyPos = std::clamp((note - 21) / 87.f, 0.f, 1.f);
    const float slowT60 = 14.f * std::pow(0.09f, keyPos) + 0.6f;
    const float fastT60 = slowT60 * 0.18f;
    // Brighter with harder playing.
    const float tilt = 1.9f - 1.0f * vel;

    v.active = true;
    v.held = true;
    v.sustained = false;
    v.channel = channel;
    v.note = note;
    v.startOrder = ++order_;
    v.damp = 1.f;
    v.age = 0;
    v.level = 0.18f * (0.15f + 0.85f * vel * vel);
    const float pan = 0.5f + 0.35f * (keyPos - 0.5f);
    v.panL = std::cos(pan * kPi * 0.5f);
    v.panR = std::sin(pan * kPi * 0.5f);
    v.thump = 0.35f * vel;
    v.thumpLp = 0.f;

    int count = 0;
    for (int k = 1; k <= kPartials; ++k) {
        const float fk = k * f0 * std::sqrt(1.f + b * k * k);
        if (fk > 0.45f * sr) break;
        const float w = 2.f * kPi * fk / sr;
        const int i = count++;
        v.re[i] = 0.f;
        v.im[i] = 1.f;  // start at sin(0) = 0 on the real axis
        v.cosw[i] = std::cos(w);
        v.sinw[i] = std::sin(w);
        // Hammer strike position (~1/8 of the string) notches partials near multiples of 8.
        const float strike = std::fabs(std::sin(kPi * k * 0.12f));
        const float amp = strike / std::pow(static_cast<float>(k), tilt);
        v.fastAmp[i] = amp * 0.55f;
        v.slowAmp[i] = amp * 0.45f;
        const float partialScale = 1.f + 0.35f * (k - 1);
        v.fastDecay[i] = std::pow(0.001f, 1.f / (fastT60 / partialScale * sr));
        v.slowDecay[i] = std::pow(0.001f, 1.f / (slowT60 / partialScale * sr));
    }
    v.partials = count;
}

void ModalPiano::noteOn(int channel, int note, int velocity) {
    if (note < 0 || note > 127) return;
    if (velocity <= 0) { noteOff(channel, note); return; }
    Voice* target = nullptr;
    // Re-strike the same key on the same voice (like a real string).
    for (Voice& v : voices_) {
        if (v.active && v.channel == channel && v.note == note) { target = &v; break; }
    }
    if (!target) {
        for (Voice& v : voices_) if (!v.active) { target = &v; break; }
    }
    if (!target) {
        // Steal: prefer released voices, then the oldest.
        Voice* best = &voices_[0];
        for (Voice& v : voices_) {
            const bool vReleased = !v.held;
            const bool bReleased = !best->held;
            if (vReleased != bReleased) { if (vReleased) best = &v; continue; }
            if (v.startOrder < best->startOrder) best = &v;
        }
        target = best;
    }
    startVoice(*target, channel, note, velocity);
}

void ModalPiano::release(Voice& v) {
    v.held = false;
    if (v.note > kHighestDampedNote) return;  // undamped strings ring on
    const float sr = static_cast<float>(sampleRate_);
    const float dampT60 = v.note < 48 ? 0.35f : 0.22f;
    v.damp = std::pow(0.001f, 1.f / (dampT60 * sr));
}

void ModalPiano::noteOff(int channel, int note) {
    const int ch = channel & 15;
    for (Voice& v : voices_) {
        if (!v.active || !v.held || v.channel != channel || v.note != note) continue;
        if (sustain_[ch]) { v.held = false; v.sustained = true; }
        else release(v);
    }
}

void ModalPiano::setSustain(int channel, bool down) {
    const int ch = channel & 15;
    sustain_[ch] = down;
    if (down) return;
    for (Voice& v : voices_) {
        if (v.active && v.sustained && v.channel == channel) { v.sustained = false; release(v); }
    }
}

void ModalPiano::allNotesOff() {
    for (bool& s : sustain_) s = false;
    for (Voice& v : voices_) if (v.active) { v.sustained = false; release(v); }
}

void ModalPiano::soundsOff() {
    for (bool& s : sustain_) s = false;
    for (Voice& v : voices_) v.active = false;
}

int ModalPiano::activeVoices() const {
    int n = 0;
    for (const Voice& v : voices_) n += v.active ? 1 : 0;
    return n;
}

void ModalPiano::render(float* stereo, int32_t numFrames) {
    std::fill(stereo, stereo + 2 * numFrames, 0.f);
    for (Voice& v : voices_) {
        if (!v.active) continue;
        for (int32_t n = 0; n < numFrames; ++n) {
            float s = 0.f;
            for (int i = 0; i < v.partials; ++i) {
                // Rotate the phasor; im carries sin().
                const float re = v.re[i] * v.cosw[i] - v.im[i] * v.sinw[i];
                const float im = v.re[i] * v.sinw[i] + v.im[i] * v.cosw[i];
                v.re[i] = re;
                v.im[i] = im;
                s += re * (v.fastAmp[i] + v.slowAmp[i]);
                v.fastAmp[i] *= v.fastDecay[i] * v.damp;
                v.slowAmp[i] *= v.slowDecay[i] * v.damp;
            }
            if (v.thump > 1e-4f) {
                noise_ = noise_ * 1664525u + 1013904223u;
                const float white = static_cast<float>(noise_ >> 9) * (1.f / 4194304.f) - 1.f;
                v.thumpLp += 0.08f * (white - v.thumpLp);
                s += v.thumpLp * v.thump;
                v.thump *= 0.9965f;
            }
            // 2 ms attack ramp.
            const int32_t attack = sampleRate_ / 500;
            if (v.age < attack) s *= static_cast<float>(v.age) / static_cast<float>(attack);
            v.age++;
            s *= v.level;
            stereo[2 * n] += s * v.panL;
            stereo[2 * n + 1] += s * v.panR;
        }
        // Renormalise phasors once per block to stop numeric drift.
        for (int i = 0; i < v.partials; ++i) {
            const float mag = std::sqrt(v.re[i] * v.re[i] + v.im[i] * v.im[i]);
            if (mag > 0.f) { v.re[i] /= mag; v.im[i] /= mag; }
        }
        float remaining = 0.f;
        for (int i = 0; i < v.partials; ++i) remaining += v.fastAmp[i] + v.slowAmp[i];
        if (remaining * v.level < 2e-5f && v.age > sampleRate_ / 50) v.active = false;
    }
}

}  // namespace keys
