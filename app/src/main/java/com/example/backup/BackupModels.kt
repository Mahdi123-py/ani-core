package com.example.backup

import java.io.File

/**
 * Strongly-typed exceptions for backup creation, validation, and restoration.
 * Every exception carries a clear, user-facing message that never leaks secrets.
 */
sealed class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidPasswordException(message: String) : BackupException(message)
    class WrongPasswordException(
        message: String = "Incorrect password or the backup file has been modified."
    ) : BackupException(message)

    class InvalidBackupFormatException(
        message: String = "This file is not a valid Ani-Core encrypted backup (.acbackup)."
    ) : BackupException(message)

    class UnsupportedBackupVersionException(val foundVersion: Int) : BackupException(
        "This backup uses an unsupported format version (v$foundVersion). Please update Ani-Core to restore it."
    )

    class CorruptedBackupException(
        message: String = "The backup file is corrupted, truncated, or unreadable."
    ) : BackupException(message)

    class InsufficientStorageException(
        message: String = "Not enough free storage space to save the backup file."
    ) : BackupException(message)

    class StorageAccessException(
        message: String = "Direct access to /storage/emulated/0/ani-backups/ is restricted. Please choose a location using the system file picker."
    ) : BackupException(message)

    class RestoreFailedRolledBackException(
        message: String = "Restoration failed. Your existing Ani-Core data was safely restored.",
        cause: Throwable? = null
    ) : BackupException(message, cause)
}

/**
 * Human-readable metadata summary of a validated decrypted backup.
 * Strictly excludes all secret values (API keys are reported only as a count).
 */
data class BackupSummary(
    val formatVersion: Int,
    val appVersion: String,
    val appVersionCode: Int,
    val createdAtEpochMs: Long,
    val listsCount: Int,
    val listItemsCount: Int,
    val continueWatchingCount: Int,
    val watchProgressCount: Int,
    val trackedCalendarCount: Int,
    val aiProvidersCount: Int,
    val apiKeysCount: Int,
    val preferenceFilesCount: Int
)

/**
 * Decrypted backup container held strictly in memory until confirmed and applied.
 * Never written to disk unencrypted and never logged.
 */
data class BackupPayload(
    val summary: BackupSummary,
    val sharedPreferences: Map<String, Map<String, TypedPrefValue>>,
    val secureApiKeys: Map<String, String>,
    val trackedCalendarEntities: List<TrackedCalendarBackupRecord>
)

/**
 * Type-preserving representation of SharedPreferences values for lossless round-trip backup.
 */
sealed class TypedPrefValue {
    data class BoolVal(val value: Boolean) : TypedPrefValue()
    data class IntVal(val value: Int) : TypedPrefValue()
    data class LongVal(val value: Long) : TypedPrefValue()
    data class FloatVal(val value: Float) : TypedPrefValue()
    data class StringVal(val value: String) : TypedPrefValue()
    data class StringSetVal(val value: Set<String>) : TypedPrefValue()
}

data class TrackedCalendarBackupRecord(
    val animeId: String,
    val title: String,
    val nativeTitle: String,
    val englishTitle: String,
    val aliasesJson: String,
    val coverUrl: String,
    val source: String,
    val year: String,
    val numericId: String,
    val addedAtUtcMillis: Long
)

data class BackupFileEntry(
    val file: File,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

data class BackupSaveResult(
    val displayPath: String,
    val fileName: String,
    val sizeBytes: Long,
    val summary: BackupSummary,
    val savedViaSaf: Boolean = false
)

enum class BackupStorageStatus {
    DIRECT_AVAILABLE,
    DIRECT_RESTRICTED
}

data class BackupDirectoryInfo(
    val preferredPath: String,
    val status: BackupStorageStatus,
    val detail: String
)
