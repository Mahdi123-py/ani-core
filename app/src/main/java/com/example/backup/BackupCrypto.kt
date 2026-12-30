package com.example.backup

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.ByteArrayInputStream
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated encryption engine for Ani-Core `.acbackup` files.
 *
 * Binary container layout (all multi-byte integers are big-endian):
 * - `[0..3]`   Magic ASCII bytes: `"ACBK"`
 * - `[4..5]`   Format version (uint16): `1`
 * - `[6]`      KDF algorithm ID (uint8): `1` = Argon2id
 * - `[7]`      Cipher algorithm ID (uint8): `1` = AES-256-GCM (128-bit auth tag)
 * - `[8..11]`  Argon2id memory cost in KiB (int32)
 * - `[12..15]` Argon2id iterations (int32)
 * - `[16..19]` Argon2id parallelism (int32)
 * - `[20]`     Salt length in bytes (uint8)
 * - `[21]`     Nonce length in bytes (uint8)
 * - `[22..]`   Random CSPRNG salt + random CSPRNG 12-byte GCM nonce
 * - `[header..end]` AES-256-GCM ciphertext + 16-byte authentication tag
 *
 * The entire header (`0 until headerLen`) is supplied as GCM Additional Authenticated Data (AAD),
 * so modifying any header byte, version, KDF parameter, salt, or nonce invalidates the auth tag.
 */
object BackupCrypto {

    val MAGIC_BYTES = byteArrayOf('A'.code.toByte(), 'C'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
    const val CURRENT_FORMAT_VERSION = 1
    const val KDF_ARGON2ID: Byte = 1
    const val CIPHER_AES_256_GCM: Byte = 1

    const val DEFAULT_SALT_LENGTH = 32
    const val GCM_NONCE_LENGTH = 12
    const val GCM_TAG_BITS = 128
    const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
    const val KEY_LENGTH_BYTES = 32

    // Strong default Argon2id parameters aligned with modern mobile/OWASP guidance
    const val DEFAULT_ARGON2_MEMORY_KIB = 65536 // 64 MiB
    const val DEFAULT_ARGON2_ITERATIONS = 3
    const val DEFAULT_ARGON2_PARALLELISM = 2

    // Safe validation bounds to defend against crafted headers causing memory/CPU exhaustion
    private const val MIN_ARGON2_MEMORY_KIB = 8192
    private const val MAX_ARGON2_MEMORY_KIB = 262144
    private const val MIN_ARGON2_ITERATIONS = 1
    private const val MAX_ARGON2_ITERATIONS = 16
    private const val MIN_ARGON2_PARALLELISM = 1
    private const val MAX_ARGON2_PARALLELISM = 8
    private const val MIN_SALT_LENGTH = 16
    private const val MAX_SALT_LENGTH = 64

    const val MIN_PASSWORD_LENGTH = 8
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"

    private val secureRandom = SecureRandom()

    data class Argon2Config(
        val memoryKiB: Int = DEFAULT_ARGON2_MEMORY_KIB,
        val iterations: Int = DEFAULT_ARGON2_ITERATIONS,
        val parallelism: Int = DEFAULT_ARGON2_PARALLELISM
    )

    data class ParsedHeader(
        val formatVersion: Int,
        val kdfId: Byte,
        val cipherId: Byte,
        val memoryKiB: Int,
        val iterations: Int,
        val parallelism: Int,
        val salt: ByteArray,
        val nonce: ByteArray,
        val headerBytes: ByteArray,
        val ciphertextOffset: Int
    )

    fun validateNewPassword(password: CharArray, confirmPassword: CharArray) {
        if (password.isEmpty()) {
            throw BackupException.InvalidPasswordException("Please enter a backup password.")
        }
        if (password.size < MIN_PASSWORD_LENGTH) {
            throw BackupException.InvalidPasswordException(
                "Password must be at least $MIN_PASSWORD_LENGTH characters long."
            )
        }
        if (!password.contentEquals(confirmPassword)) {
            throw BackupException.InvalidPasswordException("Passwords do not match.")
        }
    }

    /**
     * Encrypts [plaintext] into the versioned `.acbackup` binary format using Argon2id + AES-256-GCM.
     * Callers are responsible for clearing [plaintext] and [password] after calling if desired.
     */
    fun encrypt(
        plaintext: ByteArray,
        password: CharArray,
        config: Argon2Config = Argon2Config()
    ): ByteArray {
        if (password.isEmpty()) {
            throw BackupException.InvalidPasswordException("Password cannot be empty.")
        }
        require(config.memoryKiB in MIN_ARGON2_MEMORY_KIB..MAX_ARGON2_MEMORY_KIB) {
            "Argon2 memory out of safe bounds"
        }
        require(config.iterations in MIN_ARGON2_ITERATIONS..MAX_ARGON2_ITERATIONS) {
            "Argon2 iterations out of safe bounds"
        }
        require(config.parallelism in MIN_ARGON2_PARALLELISM..MAX_ARGON2_PARALLELISM) {
            "Argon2 parallelism out of safe bounds"
        }

        val salt = ByteArray(DEFAULT_SALT_LENGTH).also { secureRandom.nextBytes(it) }
        val nonce = ByteArray(GCM_NONCE_LENGTH).also { secureRandom.nextBytes(it) }

        val headerBytes = buildHeader(
            formatVersion = CURRENT_FORMAT_VERSION,
            kdfId = KDF_ARGON2ID,
            cipherId = CIPHER_AES_256_GCM,
            memoryKiB = config.memoryKiB,
            iterations = config.iterations,
            parallelism = config.parallelism,
            salt = salt,
            nonce = nonce
        )

        val derivedKey = deriveKeyArgon2id(
            password = password,
            salt = salt,
            memoryKiB = config.memoryKiB,
            iterations = config.iterations,
            parallelism = config.parallelism
        )

        return try {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            val keySpec = SecretKeySpec(derivedKey, "AES")
            val gcmSpec = GCMParameterSpec(GCM_TAG_BITS, nonce)
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, gcmSpec)
            cipher.updateAAD(headerBytes)
            val ciphertextWithTag = cipher.doFinal(plaintext)

            ByteArray(headerBytes.size + ciphertextWithTag.size).also { out ->
                System.arraycopy(headerBytes, 0, out, 0, headerBytes.size)
                System.arraycopy(ciphertextWithTag, 0, out, headerBytes.size, ciphertextWithTag.size)
            }
        } finally {
            derivedKey.fill(0)
        }
    }

    /**
     * Parses, validates, and decrypts an `.acbackup` container strictly in memory.
     * Verifies magic bytes, format version, algorithm IDs, parameter bounds, and GCM auth tag.
     */
    fun decrypt(containerBytes: ByteArray, password: CharArray): ByteArray {
        if (password.isEmpty()) {
            throw BackupException.InvalidPasswordException("Please enter the backup password.")
        }

        val header = parseHeader(containerBytes)
        val ciphertextLength = containerBytes.size - header.ciphertextOffset
        if (ciphertextLength < GCM_TAG_BYTES) {
            throw BackupException.CorruptedBackupException(
                "The backup file is incomplete or truncated."
            )
        }

        val derivedKey = deriveKeyArgon2id(
            password = password,
            salt = header.salt,
            memoryKiB = header.memoryKiB,
            iterations = header.iterations,
            parallelism = header.parallelism
        )

        return try {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            val keySpec = SecretKeySpec(derivedKey, "AES")
            val gcmSpec = GCMParameterSpec(GCM_TAG_BITS, header.nonce)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, gcmSpec)
            cipher.updateAAD(header.headerBytes)
            cipher.doFinal(containerBytes, header.ciphertextOffset, ciphertextLength)
        } catch (e: AEADBadTagException) {
            throw BackupException.WrongPasswordException()
        } catch (e: BackupException) {
            throw e
        } catch (e: Exception) {
            throw BackupException.CorruptedBackupException(
                "Unable to decrypt backup file. It may be corrupted or modified."
            )
        } finally {
            derivedKey.fill(0)
        }
    }

    fun parseHeader(containerBytes: ByteArray): ParsedHeader {
        val minHeaderSize = MAGIC_BYTES.size + 2 + 1 + 1 + 4 + 4 + 4 + 1 + 1 + MIN_SALT_LENGTH + GCM_NONCE_LENGTH
        if (containerBytes.size < MAGIC_BYTES.size) {
            throw BackupException.InvalidBackupFormatException()
        }
        for (i in MAGIC_BYTES.indices) {
            if (containerBytes[i] != MAGIC_BYTES[i]) {
                throw BackupException.InvalidBackupFormatException()
            }
        }
        if (containerBytes.size < minHeaderSize) {
            throw BackupException.CorruptedBackupException(
                "The backup file header is incomplete or corrupted."
            )
        }

        return try {
            val dis = DataInputStream(ByteArrayInputStream(containerBytes))
            dis.skipBytes(MAGIC_BYTES.size)
            val formatVersion = dis.readUnsignedShort()
            if (formatVersion != CURRENT_FORMAT_VERSION) {
                throw BackupException.UnsupportedBackupVersionException(formatVersion)
            }
            val kdfId = dis.readByte()
            val cipherId = dis.readByte()
            if (kdfId != KDF_ARGON2ID || cipherId != CIPHER_AES_256_GCM) {
                throw BackupException.CorruptedBackupException(
                    "Unsupported encryption algorithm specified in backup header."
                )
            }
            val memoryKiB = dis.readInt()
            val iterations = dis.readInt()
            val parallelism = dis.readInt()
            if (memoryKiB !in MIN_ARGON2_MEMORY_KIB..MAX_ARGON2_MEMORY_KIB ||
                iterations !in MIN_ARGON2_ITERATIONS..MAX_ARGON2_ITERATIONS ||
                parallelism !in MIN_ARGON2_PARALLELISM..MAX_ARGON2_PARALLELISM
            ) {
                throw BackupException.CorruptedBackupException(
                    "Invalid key-derivation parameters in backup header."
                )
            }
            val saltLen = dis.readUnsignedByte()
            val nonceLen = dis.readUnsignedByte()
            if (saltLen !in MIN_SALT_LENGTH..MAX_SALT_LENGTH || nonceLen != GCM_NONCE_LENGTH) {
                throw BackupException.CorruptedBackupException(
                    "Invalid salt or nonce length in backup header."
                )
            }

            val totalHeaderLen = MAGIC_BYTES.size + 2 + 1 + 1 + 4 + 4 + 4 + 1 + 1 + saltLen + nonceLen
            if (containerBytes.size < totalHeaderLen) {
                throw BackupException.CorruptedBackupException(
                    "The backup file ended unexpectedly before completing the header."
                )
            }

            val salt = ByteArray(saltLen)
            val nonce = ByteArray(nonceLen)
            dis.readFully(salt)
            dis.readFully(nonce)

            val headerBytes = containerBytes.copyOfRange(0, totalHeaderLen)
            ParsedHeader(
                formatVersion = formatVersion,
                kdfId = kdfId,
                cipherId = cipherId,
                memoryKiB = memoryKiB,
                iterations = iterations,
                parallelism = parallelism,
                salt = salt,
                nonce = nonce,
                headerBytes = headerBytes,
                ciphertextOffset = totalHeaderLen
            )
        } catch (e: BackupException) {
            throw e
        } catch (e: EOFException) {
            throw BackupException.CorruptedBackupException()
        } catch (e: Exception) {
            throw BackupException.CorruptedBackupException()
        }
    }

    private fun buildHeader(
        formatVersion: Int,
        kdfId: Byte,
        cipherId: Byte,
        memoryKiB: Int,
        iterations: Int,
        parallelism: Int,
        salt: ByteArray,
        nonce: ByteArray
    ): ByteArray {
        val baos = ByteArrayOutputStream(64)
        DataOutputStream(baos).use { dos ->
            dos.write(MAGIC_BYTES)
            dos.writeShort(formatVersion)
            dos.writeByte(kdfId.toInt())
            dos.writeByte(cipherId.toInt())
            dos.writeInt(memoryKiB)
            dos.writeInt(iterations)
            dos.writeInt(parallelism)
            dos.writeByte(salt.size)
            dos.writeByte(nonce.size)
            dos.write(salt)
            dos.write(nonce)
            dos.flush()
        }
        return baos.toByteArray()
    }

    private fun deriveKeyArgon2id(
        password: CharArray,
        salt: ByteArray,
        memoryKiB: Int,
        iterations: Int,
        parallelism: Int
    ): ByteArray {
        val passwordBytes = encodeUtf8AndClearable(password)
        val outKey = ByteArray(KEY_LENGTH_BYTES)
        return try {
            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withSalt(salt)
                .withMemoryAsKB(memoryKiB)
                .withIterations(iterations)
                .withParallelism(parallelism)
                .build()
            val generator = Argon2BytesGenerator()
            generator.init(params)
            generator.generateBytes(passwordBytes, outKey, 0, outKey.size)
            outKey
        } catch (e: Exception) {
            outKey.fill(0)
            throw BackupException.CorruptedBackupException("Key derivation failed.")
        } finally {
            passwordBytes.fill(0)
        }
    }

    private fun encodeUtf8AndClearable(chars: CharArray): ByteArray {
        val buffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars))
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        if (buffer.hasArray()) {
            buffer.array().fill(0)
        }
        return bytes
    }
}
