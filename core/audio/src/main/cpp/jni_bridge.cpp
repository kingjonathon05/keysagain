// JNI surface for app.keysagain.audio.NativeAudio. Every call here is cheap and non-blocking except
// start/stop/loadSoundFont, which the Kotlin side runs off the main thread.
#include <jni.h>

#include <vector>

#include "AudioEngine.h"

using keys::AudioEngine;

#define JNI_FN(name) Java_app_keysagain_audio_NativeAudio_##name

extern "C" {

JNIEXPORT jboolean JNICALL JNI_FN(nativeLoadSoundFont)(JNIEnv* env, jclass, jbyteArray data) {
    const jsize size = env->GetArrayLength(data);
    jbyte* bytes = env->GetByteArrayElements(data, nullptr);
    if (!bytes) return JNI_FALSE;
    const bool ok = AudioEngine::instance().loadSoundFont(bytes, size);
    env->ReleaseByteArrayElements(data, bytes, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_FN(nativeStart)(JNIEnv*, jclass) {
    return AudioEngine::instance().start() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_FN(nativeStop)(JNIEnv*, jclass) { AudioEngine::instance().stop(); }

JNIEXPORT jboolean JNICALL JNI_FN(nativeIsRunning)(JNIEnv*, jclass) {
    return AudioEngine::instance().isRunning() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_FN(nativeNoteOn)(JNIEnv*, jclass, jint ch, jint note, jint vel) {
    AudioEngine::instance().noteOn(ch, note, vel);
}

JNIEXPORT void JNICALL JNI_FN(nativeNoteOff)(JNIEnv*, jclass, jint ch, jint note) {
    AudioEngine::instance().noteOff(ch, note);
}

JNIEXPORT void JNICALL JNI_FN(nativeControl)(JNIEnv*, jclass, jint ch, jint cc, jint value) {
    AudioEngine::instance().control(ch, cc, value);
}

JNIEXPORT void JNICALL JNI_FN(nativeProgram)(JNIEnv*, jclass, jint ch, jint program) {
    AudioEngine::instance().program(ch, program);
}

JNIEXPORT void JNICALL JNI_FN(nativeAllNotesOff)(JNIEnv*, jclass) { AudioEngine::instance().allNotesOff(); }

JNIEXPORT jboolean JNICALL JNI_FN(nativeSetMetronome)(JNIEnv* env, jclass, jdoubleArray pos, jintArray types,
                                                      jdoubleArray countInPos, jintArray countInTypes, jdouble bpm,
                                                      jint beatsPerBar, jint countInBars, jfloat volume) {
    const jsize n = env->GetArrayLength(pos);
    const jsize m = env->GetArrayLength(countInPos);
    std::vector<double> p(n), cp(m);
    std::vector<int32_t> t(n), ct(m);
    env->GetDoubleArrayRegion(pos, 0, n, p.data());
    env->GetIntArrayRegion(types, 0, n, reinterpret_cast<jint*>(t.data()));
    env->GetDoubleArrayRegion(countInPos, 0, m, cp.data());
    env->GetIntArrayRegion(countInTypes, 0, m, reinterpret_cast<jint*>(ct.data()));
    return AudioEngine::instance().setMetronome(p.data(), t.data(), n, cp.data(), ct.data(), m, bpm, beatsPerBar,
                                                countInBars, volume) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_FN(nativeStopMetronome)(JNIEnv*, jclass) { AudioEngine::instance().stopMetronome(); }

JNIEXPORT jlong JNICALL JNI_FN(nativeMetronomeAnchorFrame)(JNIEnv*, jclass) {
    return AudioEngine::instance().metronomeAnchorFrame();
}

JNIEXPORT jint JNICALL JNI_FN(nativeMetronomeGeneration)(JNIEnv*, jclass) {
    return AudioEngine::instance().metronomeGeneration();
}

JNIEXPORT jint JNICALL JNI_FN(nativeDrainBeats)(JNIEnv* env, jclass, jlongArray frames, jintArray meta) {
    constexpr int kMax = 64;
    int64_t f[kMax];
    int32_t m[kMax];
    const jsize cap = env->GetArrayLength(frames);
    const int32_t n = AudioEngine::instance().drainBeats(f, m, cap < kMax ? cap : kMax);
    if (n > 0) {
        env->SetLongArrayRegion(frames, 0, n, reinterpret_cast<const jlong*>(f));
        env->SetIntArrayRegion(meta, 0, n, reinterpret_cast<const jint*>(m));
    }
    return n;
}

JNIEXPORT jlong JNICALL JNI_FN(nativeFrameToNanos)(JNIEnv*, jclass, jlong frame) {
    return AudioEngine::instance().frameToNanos(frame);
}

JNIEXPORT jdouble JNICALL JNI_FN(nativeLatencyMillis)(JNIEnv*, jclass) {
    return AudioEngine::instance().latencyMillis();
}

JNIEXPORT jintArray JNICALL JNI_FN(nativeStreamInfo)(JNIEnv* env, jclass) {
    AudioEngine& e = AudioEngine::instance();
    const jint info[7] = {e.sampleRate(), e.framesPerBurst(), e.bufferSizeFrames(), e.isExclusive() ? 1 : 0,
                          e.usingSoundFont() ? 1 : 0, e.activeVoices(), e.xRunCount()};
    jintArray out = env->NewIntArray(7);
    if (out) env->SetIntArrayRegion(out, 0, 7, info);
    return out;
}

}  // extern "C"
