package com.example.features.drive

import com.example.data.local.AppDatabase
import com.example.data.remote.GoogleDriveFileDto

/** Which files in the shared "Yosan-Backup" Drive folder belong to which Yosan profile. */
internal object DriveBackupFiles {

    /** The single current-backup file older versions used for every profile. */
    const val LEGACY_MANIFEST = "detailsaboutbackup.json"

    /** Snapshots are named <name part of the email>HH:mm;dd:MM(.json). */
    private val SNAPSHOT_TIME = Regex("""\d{2}:\d{2};\d{2}:\d{2}(\.json)?""")

    /** Snapshot names of the first versions; like [LEGACY_MANIFEST], they don't say whose they are. */
    private val LEGACY_SNAPSHOT = Regex("""backup-v\d+\.json""")

    fun manifestName(userEmail: String?): String {
        val userKey = AppDatabase.sanitizeUserKey(userEmail)
        return if (userKey == "guest") LEGACY_MANIFEST else "detailsaboutbackup_$userKey.json"
    }

    fun snapshotPrefix(userEmail: String?): String =
        (userEmail?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: "user")
            .substringBefore("@").replace(Regex("[^a-zA-Z0-9_-]"), "").ifBlank { "user" }

    fun isOwnSnapshot(fileName: String, userEmail: String?): Boolean {
        val prefix = snapshotPrefix(userEmail)
        return fileName.startsWith(prefix, ignoreCase = true) && SNAPSHOT_TIME.matches(fileName.substring(prefix.length))
    }

    private fun isUnowned(fileName: String) = fileName == LEGACY_MANIFEST || LEGACY_SNAPSHOT.matches(fileName)

    /**
     * The backups of [userEmail], current one first, then newest first. Files from the first versions
     * carry no owner, so they are offered only while this profile has no current backup of its own.
     */
    fun ownBackups(files: List<GoogleDriveFileDto>, userEmail: String?): List<GoogleDriveFileDto> {
        val manifest = manifestName(userEmail)
        val hasOwnManifest = files.any { it.name == manifest }
        return files.distinctBy { it.id }
            .filter { it.name == manifest || isOwnSnapshot(it.name, userEmail) || (!hasOwnManifest && isUnowned(it.name)) }
            .sortedWith(
                compareByDescending<GoogleDriveFileDto> { it.name == manifest }
                    .thenByDescending { it.modifiedTime ?: it.createdTime ?: "" }
            )
    }

    /**
     * Snapshots of this profile that can go. Live sync makes one after almost every edit, so keeping only
     * the newest few would leave nothing older than today: the last one of each recent day is kept too.
     */
    fun snapshotsToPrune(
        files: List<GoogleDriveFileDto>,
        userEmail: String?,
        keepNewest: Int = 10,
        keepDays: Int = 30
    ): List<GoogleDriveFileDto> {
        fun time(file: GoogleDriveFileDto) = file.modifiedTime ?: file.createdTime ?: ""
        val own = files.filter { isOwnSnapshot(it.name, userEmail) }.sortedByDescending(::time)
        val lastOfDay = own.distinctBy { time(it).take(10) }.take(keepDays)
        val kept = (own.take(keepNewest) + lastOfDay).mapTo(HashSet()) { it.id }
        return own.filter { it.id !in kept }
    }
}
