package app.keysagain.learn.common

/**
 * Platform services a practice screen uses that live outside :feature:learn (bound in :app from :core:midi
 * and :core:audio). Injected as Optional so JVM tests and builds without them still work.
 */
interface PracticeHooks {
    /** A practice screen opened: open the audio stream now so the first note isn't delayed. */
    fun warmUp()

    /** Keeps MIDI, the mic and audio alive with the screen off (foreground service) until closed. */
    fun keepAlive(reason: String): AutoCloseable

    object None : PracticeHooks {
        override fun warmUp() = Unit
        override fun keepAlive(reason: String) = AutoCloseable { }
    }
}
