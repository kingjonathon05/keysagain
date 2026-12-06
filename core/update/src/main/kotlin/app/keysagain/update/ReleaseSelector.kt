package app.keysagain.update

/** Channel filtering and update / rollback selection. Pure functions over a parsed release list. */
object ReleaseSelector {

    /** Releases the user can see on [channel]: never drafts; pre-releases only on the beta channel. */
    fun visible(releases: List<Release>, channel: ReleaseChannel): List<Release> =
        releases.filter { !it.isDraft && (channel == ReleaseChannel.BETA || !it.isPreRelease) }
            .sortedByDescending { it.versionCode }

    /** Newest installable release on [channel], or null. */
    fun latest(releases: List<Release>, channel: ReleaseChannel): Release? =
        releases.asSequence()
            .filter { !it.isDraft && it.apk != null && (channel == ReleaseChannel.BETA || !it.isPreRelease) }
            .maxByOrNull { it.versionCode }

    /** The release to offer as an update, if it is newer than what is installed. */
    fun update(releases: List<Release>, channel: ReleaseChannel, installedVersionCode: Long): Release? =
        latest(releases, channel)?.takeIf { it.versionCode > installedVersionCode }

    /** Older installable releases on [channel], newest first (the rollback list). */
    fun older(releases: List<Release>, channel: ReleaseChannel, installedVersionCode: Long): List<Release> =
        visible(releases, channel).filter { it.apk != null && it.versionCode < installedVersionCode }

    /** The release the installed build came from, whatever the channel (for "what's in this version"). */
    fun installed(releases: List<Release>, installedVersionCode: Long): Release? =
        releases.firstOrNull { it.versionCode == installedVersionCode && !it.isDraft }
}
