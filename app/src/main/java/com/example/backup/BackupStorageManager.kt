package com.example.backup

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Handles backup file naming, directory creation, atomic ciphertext writes, listing,
 * and Android Storage Access Framework (SAF) fallback streams.
 *
 * Preferred direct directory: `/storage/emulated/0/ani-backups/`.
 * Never requests broad storage permissions; gracefully falls back to SAF when scoped storage
 * prevents direct creation or reading on Android 11–16.
 */
object BackupStorageManager {
    const val PREFERRED_FOLDER_NAME = "ani-backups"
    const val PREFERRED_ABSOLUTE_PATH = "/storage/emulated/0/ani-backups"
    const val BACKUP_EXTENSION = ".acbackup"
    const val BACKUP_MIME_TYPE = "application/octet-stream"
    private const val MAX_BACKUP_FILE_BYTES = 50L * 1024L * 1024L // 50 MiB sanity limit (no videos included)
    private const val STORAGE_SAFETY_MARGIN_BYTES = 1024L * 1024L // 1 MiB headroom

    /**
     * Builds a dynamic date-based filename such as `AniCore_Backup_2026-12-29.acbackup`.
     * When checking against an existing directory, appends `_HHmmss` to avoid overwriting earlier backups.
     */
    fun generateBackupFileName(
        timestampMs: Long = System.currentTimeMillis(),
        targetDir: File? = null
    ): String {
        val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timestampMs))
        val baseName = "AniCore_Backup_${dateStr}$BACKUP_EXTENSION"
        if (targetDir == null || !File(targetDir, baseName).exists()) {
            return baseName
        }
        val timeStr = SimpleDateFormat("HHmmss", Locale.US).format(Date(timestampMs))
        var candidate = "AniCore_Backup_${dateStr}_${timeStr}$BACKUP_EXTENSION"
        var suffix = 2
        while (File(targetDir, candidate).exists()) {
            candidate = "AniCore_Backup_${dateStr}_${timeStr}_${suffix}$BACKUP_EXTENSION"
            suffix++
        }
        return candidate
    }

    fun getPreferredBackupDirectory(): File {
        return try {
            val external = Environment.getExternalStorageDirectory()
            if (external != null) {
                File(external, PREFERRED_FOLDER_NAME)
            } else {
                File(PREFERRED_ABSOLUTE_PATH)
            }
        } catch (_: Exception) {
            File(PREFERRED_ABSOLUTE_PATH)
        }
    }

    /**
     * Attempts to ensure `/storage/emulated/0/ani-backups/` exists and is writable.
     * Reports whether direct storage is available or whether SAF fallback should be offered.
     */
    fun inspectPreferredDirectory(preferredDir: File = getPreferredBackupDirectory()): BackupDirectoryInfo {
        return try {
            if (!preferredDir.exists()) {
                preferredDir.mkdirs()
            }
            if (!preferredDir.exists() || !preferredDir.isDirectory) {
                return BackupDirectoryInfo(
                    preferredPath = preferredDir.absolutePath,
                    status = BackupStorageStatus.DIRECT_RESTRICTED,
                    detail = "Android prevented direct creation of ${preferredDir.absolutePath}. Use the system file picker to save or restore your backup."
                )
            }
            if (!preferredDir.canWrite()) {
                return BackupDirectoryInfo(
                    preferredPath = preferredDir.absolutePath,
                    status = BackupStorageStatus.DIRECT_RESTRICTED,
                    detail = "Direct write access to ${preferredDir.absolutePath} is restricted. Use the system file picker to choose a save folder."
                )
            }
            BackupDirectoryInfo(
                preferredPath = preferredDir.absolutePath,
                status = BackupStorageStatus.DIRECT_AVAILABLE,
                detail = "Backups save to ${preferredDir.absolutePath}"
            )
        } catch (_: SecurityException) {
            BackupDirectoryInfo(
                preferredPath = preferredDir.absolutePath,
                status = BackupStorageStatus.DIRECT_RESTRICTED,
                detail = "Storage access is restricted by Android. Use the system file picker instead."
            )
        } catch (_: Exception) {
            BackupDirectoryInfo(
                preferredPath = preferredDir.absolutePath,
                status = BackupStorageStatus.DIRECT_RESTRICTED,
                detail = "Direct folder access is unavailable. Use the system file picker instead."
            )
        }
    }

    /**
     * Lists readable `.acbackup` files inside [directory], newest first.
     */
    fun listBackups(directory: File = getPreferredBackupDirectory()): List<BackupFileEntry> {
        return try {
            if (!directory.exists() || !directory.isDirectory || !directory.canRead()) {
                return emptyList()
            }
            directory.listFiles()
                .orEmpty()
                .filter { it.isFile && it.name.endsWith(BACKUP_EXTENSION, ignoreCase = true) }
                .sortedByDescending { it.lastModified() }
                .map {
                    BackupFileEntry(
                        file = it,
                        name = it.name,
                        sizeBytes = it.length(),
                        lastModifiedMs = it.lastModified()
                    )
                }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Writes already-encrypted [encryptedBytes] atomically to [directory] using a temporary
     * ciphertext file (never plaintext), verifying available free space first.
     */
    fun writeEncryptedBackupAtomic(
        encryptedBytes: ByteArray,
        directory: File = getPreferredBackupDirectory(),
        timestampMs: Long = System.currentTimeMillis()
    ): File {
        try {
            if (!directory.exists() && !directory.mkdirs()) {
                throw BackupException.StorageAccessException(
                    "Could not create ${directory.absolutePath}. Use the system file picker to choose where to save your backup."
                )
            }
        } catch (e: BackupException) {
            throw e
        } catch (_: SecurityException) {
            throw BackupException.StorageAccessException()
        }

        val requiredBytes = encryptedBytes.size.toLong() + STORAGE_SAFETY_MARGIN_BYTES
        val freeBytes = queryAvailableBytes(directory)
        if (freeBytes != null && freeBytes < requiredBytes) {
            throw BackupException.InsufficientStorageException()
        }

        val targetName = generateBackupFileName(timestampMs = timestampMs, targetDir = directory)
        val targetFile = File(directory, targetName)
        val tempFile = File(directory, ".$targetName.tmp")

        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(encryptedBytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            if (!targetFile.exists() || targetFile.length() != encryptedBytes.size.toLong()) {
                throw BackupException.CorruptedBackupException("Saved backup file verification failed.")
            }
            return targetFile
        } catch (e: BackupException) {
            runCatching { tempFile.delete() }
            throw e
        } catch (e: SecurityException) {
            runCatching { tempFile.delete() }
            throw BackupException.StorageAccessException()
        } catch (e: IOException) {
            runCatching { tempFile.delete() }
            val msg = e.message.orEmpty()
            if (msg.contains("ENOSPC", ignoreCase = true) || msg.contains("No space", ignoreCase = true)) {
                throw BackupException.InsufficientStorageException()
            }
            throw BackupException.StorageAccessException(
                "Could not write to ${directory.absolutePath}. Try saving with the system file picker."
            )
        }
    }

    /**
     * Writes already-encrypted [encryptedBytes] to a SAF destination [uri].
     */
    fun writeEncryptedBackupToUri(
        context: Context,
        uri: Uri,
        encryptedBytes: ByteArray
    ) {
        try {
            val out = context.contentResolver.openOutputStream(uri, "wt")
                ?: throw BackupException.StorageAccessException(
                    "Unable to open the selected file destination for writing."
                )
            out.use { stream ->
                stream.write(encryptedBytes)
                stream.flush()
            }
        } catch (e: BackupException) {
            throw e
        } catch (_: SecurityException) {
            throw BackupException.StorageAccessException(
                "Permission denied for the selected file destination."
            )
        } catch (e: IOException) {
            val msg = e.message.orEmpty()
            if (msg.contains("ENOSPC", ignoreCase = true) || msg.contains("No space", ignoreCase = true)) {
                throw BackupException.InsufficientStorageException()
            }
            throw BackupException.StorageAccessException("Failed to write backup to selected location.")
        }
    }

    /**
     * Reads an `.acbackup` file from disk with a strict size cap to prevent OOM on wrong files.
     */
    fun readBackupFile(file: File): ByteArray {
        if (!file.exists() || !file.isFile) {
            throw BackupException.CorruptedBackupException("The selected backup file no longer exists.")
        }
        val size = file.length()
        if (size <= 0L) {
            throw BackupException.CorruptedBackupException("The selected backup file is empty.")
        }
        if (size > MAX_BACKUP_FILE_BYTES) {
            throw BackupException.InvalidBackupFormatException(
                "This file is too large to be an Ani-Core settings backup (max 50 MB)."
            )
        }
        return try {
            file.readBytes()
        } catch (_: SecurityException) {
            throw BackupException.StorageAccessException("Permission denied while reading the backup file.")
        } catch (_: IOException) {
            throw BackupException.CorruptedBackupException("Unable to read the selected backup file.")
        }
    }

    /**
     * Reads an `.acbackup` file from a SAF content [uri] with a strict size cap.
     */
    fun readBackupFromUri(context: Context, uri: Uri): ByteArray {
        return try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw BackupException.CorruptedBackupException("Unable to open the selected backup file.")
            input.use { stream ->
                val baos = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_BACKUP_FILE_BYTES) {
                        throw BackupException.InvalidBackupFormatException(
                            "This file is too large to be an Ani-Core settings backup (max 50 MB)."
                        )
                    }
                    baos.write(buffer, 0, read)
                }
                val bytes = baos.toByteArray()
                if (bytes.isEmpty()) {
                    throw BackupException.CorruptedBackupException("The selected backup file is empty.")
                }
                bytes
            }
        } catch (e: BackupException) {
            throw e
        } catch (_: SecurityException) {
            throw BackupException.StorageAccessException("Permission denied while reading the selected backup.")
        } catch (_: IOException) {
            throw BackupException.CorruptedBackupException("Unable to read the selected backup file.")
        }
    }

    private fun queryAvailableBytes(dir: File): Long? {
        return try {
            val stat = StatFs(dir.absolutePath)
            if (stat.totalBytes > 0L) {
                stat.availableBytes
            } else {
                dir.usableSpace.takeIf { it > 0L }
            }
        } catch (_: Exception) {
            runCatching { dir.usableSpace.takeIf { it > 0L } }.getOrNull()
        }
    }
}
