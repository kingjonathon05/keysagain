package app.keysagain.update.data

import app.keysagain.update.InstalledApp
import app.keysagain.update.Release
import app.keysagain.update.ReleaseChannel
import app.keysagain.update.ReleaseParser
import app.keysagain.update.ReleaseSelector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Why the last check didn't produce fresh data. Cached releases are still shown. */
sealed interface CheckProblem {
    data class Offline(val message: String) : CheckProblem
    data class RateLimited(val untilEpochMs: Long) : CheckProblem
    data class Http(val code: Int) : CheckProblem
    data object BadResponse : CheckProblem
}

enum class CheckResult { UPDATED, NOT_MODIFIED, SKIPPED, RATE_LIMITED, FAILED }

/** Everything the Updates screen and the home banner show. */
data class UpdateState(
    val installed: InstalledApp,
    val channel: ReleaseChannel = ReleaseChannel.STABLE,
    /** All parsed releases (both channels), newest first. */
    val releases: List<Release> = emptyList(),
    /** The release to install, when newer than [installed] on [channel]. */
    val update: Release? = null,
    /** Older installable releases on [channel], newest first. */
    val rollback: List<Release> = emptyList(),
    /** The release the installed build came from, if it is on GitHub. */
    val current: Release? = null,
    val lastSuccessEpochMs: Long = 0,
    val checking: Boolean = false,
    val problem: CheckProblem? = null,
    val dismissedVersionCode: Long = 0,
    /** False until the cached releases have been read from disk. */
    val loaded: Boolean = false,
) {
    /** Home-screen banner: an update exists and the user hasn't dismissed this one. */
    val showBanner: Boolean get() = update != null && update.versionCode > dismissedVersionCode
}

/**
 * Source of truth for "is there an update?". Holds the cached release list (so the screen works offline),
 * throttles automatic checks, and records rate limits. Platform-free: tested with fakes.
 */
class UpdateRepository(
    private val source: ReleaseSource,
    private val store: UpdateStore,
    val installed: InstalledApp,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Automatic (non-forced) checks run at most this often. */
    private val minIntervalMs: Long = 15 * 60_000L,
) {
    private val mutex = Mutex()
    private val releases = MutableStateFlow<List<Release>?>(null)
    private val status = MutableStateFlow(Status())
    /** True when the JSON the stored ETag describes is actually on disk and parsed. */
    private var haveBody = false

    private data class Status(val checking: Boolean = false, val problem: CheckProblem? = null)

    val state: StateFlow<UpdateState> = combine(store.prefs, releases, status) { prefs, list, st ->
        val all = list.orEmpty()
        UpdateState(
            installed = installed,
            channel = prefs.channel,
            releases = all,
            update = ReleaseSelector.update(all, prefs.channel, installed.versionCode),
            rollback = ReleaseSelector.older(all, prefs.channel, installed.versionCode),
            current = ReleaseSelector.installed(all, installed.versionCode),
            lastSuccessEpochMs = prefs.lastSuccessEpochMs,
            checking = st.checking,
            problem = st.problem ?: prefs.rateLimitedUntilEpochMs.takeIf { it > clock() }?.let { CheckProblem.RateLimited(it) },
            dismissedVersionCode = prefs.dismissedVersionCode,
            loaded = list != null,
        )
    }.stateIn(scope, SharingStarted.Eagerly, UpdateState(installed))

    init {
        scope.launch { mutex.withLock { ensureLoaded() } }
    }

    /**
     * Asks GitHub for the release list. Automatic checks ([force] = false) are skipped when the last check
     * succeeded under [minIntervalMs] ago. No check (forced or not) is sent while GitHub's rate limit is in force.
     */
    suspend fun check(force: Boolean = false): CheckResult = mutex.withLock {
        ensureLoaded()
        val now = clock()
        val prefs = store.prefs.first()
        if (now < prefs.rateLimitedUntilEpochMs) {
            status.value = Status(problem = CheckProblem.RateLimited(prefs.rateLimitedUntilEpochMs))
            return CheckResult.RATE_LIMITED
        }
        // Throttle only after a successful check; after a failure the next automatic check may retry straight away.
        val lastOk = prefs.lastSuccessEpochMs > 0 && prefs.lastSuccessEpochMs >= prefs.lastAttemptEpochMs
        if (!force && lastOk && now - prefs.lastAttemptEpochMs in 0 until minIntervalMs) return CheckResult.SKIPPED

        status.update { it.copy(checking = true) }
        // Only send the ETag when we still hold the body it describes; otherwise a 304 would leave us empty.
        val result = source.fetch(prefs.etag.takeIf { haveBody })
        return when (result) {
            is FetchResult.Fresh -> {
                val parsed = try {
                    ReleaseParser.parse(result.json)
                } catch (e: IllegalArgumentException) { // SerializationException is an IllegalArgumentException
                    null
                }
                if (parsed == null) {
                    store.update { it.copy(lastAttemptEpochMs = now) }
                    status.value = Status(problem = CheckProblem.BadResponse)
                    CheckResult.FAILED
                } else {
                    store.writeReleasesJson(result.json)
                    store.update { it.copy(etag = result.etag, lastSuccessEpochMs = now, lastAttemptEpochMs = now, rateLimitedUntilEpochMs = 0) }
                    releases.value = parsed
                    haveBody = true
                    status.value = Status()
                    CheckResult.UPDATED
                }
            }
            FetchResult.NotModified -> {
                store.update { it.copy(lastSuccessEpochMs = now, lastAttemptEpochMs = now, rateLimitedUntilEpochMs = 0) }
                status.value = Status()
                CheckResult.NOT_MODIFIED
            }
            is FetchResult.RateLimited -> {
                store.update { it.copy(lastAttemptEpochMs = now, rateLimitedUntilEpochMs = result.untilEpochMs) }
                status.value = Status(problem = CheckProblem.RateLimited(result.untilEpochMs))
                CheckResult.RATE_LIMITED
            }
            is FetchResult.Failed -> {
                store.update { it.copy(lastAttemptEpochMs = now) }
                status.value = Status(problem = result.httpCode?.let { CheckProblem.Http(it) } ?: CheckProblem.Offline(result.message))
                CheckResult.FAILED
            }
        }
    }

    suspend fun setChannel(channel: ReleaseChannel) = store.update { it.copy(channel = channel) }

    /** Hides the home banner until something newer than [versionCode] is published. */
    suspend fun dismiss(versionCode: Long) = store.update { it.copy(dismissedVersionCode = maxOf(it.dismissedVersionCode, versionCode)) }

    /** Returns true exactly once per new update, so the daily worker notifies only once. */
    suspend fun claimNotification(versionCode: Long): Boolean {
        var claimed = false
        store.update {
            if (versionCode > it.notifiedVersionCode && versionCode > it.dismissedVersionCode) {
                claimed = true
                it.copy(notifiedVersionCode = versionCode)
            } else it
        }
        return claimed
    }

    private suspend fun ensureLoaded() {
        if (releases.value != null) return
        val parsed = store.readReleasesJson()?.let { json ->
            try {
                ReleaseParser.parse(json)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        haveBody = parsed != null
        releases.value = parsed ?: emptyList()
        if (!haveBody) store.update { if (it.etag != null) it.copy(etag = null) else it }
    }
}
