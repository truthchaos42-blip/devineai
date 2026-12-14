package com.devineai.zerophitriage.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic HMAC signer abstraction for Zero-PHI audit hashing and tamper-evident row chaining.
 */
fun interface AuditHmacSigner {
  fun hmacSha256Hex(payload: String): String
}

/**
 * Hardware-backed Android Keystore (StrongBox / TEE) HMAC-SHA256 signer and SQLCipher DB key wrapper.
 *
 * Security invariants:
 * - Replaces plain unsalted SHA-256 with a non-exportable 256-bit `HMAC-SHA256` Keystore key so
 *   dictionary/rainbow attacks over short clinical notes and facility rosters are infeasible even if
 *   the encrypted SQLite file is exfiltrated.
 * - Wraps the 256-bit SQLCipher database key using a non-exportable `AES/GCM/NoPadding` Keystore
 *   master key stored under `noBackupFilesDir`.
 */
object KeystoreSecurityManager {

  private const val ANDROID_KEYSTORE = "AndroidKeyStore"
  private const val HMAC_KEY_ALIAS = "devineai_zerophi_audit_hmac_v2"
  private const val DB_WRAP_KEY_ALIAS = "devineai_zerophi_sqlcipher_wrap_v2"
  private const val WRAPPED_DB_KEY_FILENAME = "zerophi_db_key.wrapped"
  private const val GCM_IV_BYTES = 12
  private const val GCM_TAG_BITS = 128
  private const val DB_KEY_BYTES = 32

  private val lock = Any()

  fun createKeystoreHmacSigner(context: Context): AuditHmacSigner {
    val secretKey = getOrCreateHmacKey(context.applicationContext)
    return createSignerFromKey(secretKey)
  }

  /**
   * Deterministic in-memory HMAC-SHA256 signer for isolated JVM / Robolectric unit tests where the
   * hardware `"AndroidKeyStore"` JCA provider is unavailable.
   */
  fun createInMemoryHmacSigner(keyBytes: ByteArray): AuditHmacSigner {
    require(keyBytes.size >= 32) { "HMAC-SHA256 key must be at least 256 bits (32 bytes)." }
    val keySpec = SecretKeySpec(keyBytes.copyOf(), "HmacSHA256")
    return createSignerFromKey(keySpec)
  }

  private fun createSignerFromKey(secretKey: SecretKey): AuditHmacSigner = AuditHmacSigner { payload ->
    val macBytes = synchronized(secretKey) {
      val mac = Mac.getInstance("HmacSHA256")
      mac.init(secretKey)
      mac.doFinal(payload.toByteArray(Charsets.UTF_8))
    }
    toHex(macBytes)
  }

  /**
   * Retrieves or generates a hardware-wrapped 256-bit passphrase for SQLCipher database encryption.
   */
  fun getOrCreateSqlCipherKey(context: Context): ByteArray = synchronized(lock) {
    val appCtx = context.applicationContext
    val wrapKey = getOrCreateAesWrapKey(appCtx)
    val blobFile = File(appCtx.noBackupFilesDir, WRAPPED_DB_KEY_FILENAME)

    if (blobFile.isFile) {
      val blob = blobFile.readBytes()
      require(blob.size > GCM_IV_BYTES) { "Corrupted wrapped SQLCipher key blob." }
      val iv = blob.copyOfRange(0, GCM_IV_BYTES)
      val ciphertext = blob.copyOfRange(GCM_IV_BYTES, blob.size)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, wrapKey, GCMParameterSpec(GCM_TAG_BITS, iv))
      return cipher.doFinal(ciphertext)
    }

    val rawDbKey = ByteArray(DB_KEY_BYTES).also { SecureRandom().nextBytes(it) }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, wrapKey)
    val iv = cipher.iv
    val encrypted = cipher.doFinal(rawDbKey)

    val combined = ByteArray(iv.size + encrypted.size)
    System.arraycopy(iv, 0, combined, 0, iv.size)
    System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)

    val tmpFile = File(appCtx.noBackupFilesDir, "$WRAPPED_DB_KEY_FILENAME.tmp")
    tmpFile.writeBytes(combined)
    if (!tmpFile.renameTo(blobFile)) {
      blobFile.writeBytes(combined)
      tmpFile.delete()
    }
    return rawDbKey
  }

  private fun getOrCreateHmacKey(context: Context): SecretKey = synchronized(lock) {
    val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = ks.getEntry(HMAC_KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
    if (existing != null) return existing.secretKey

    val useStrongBox = supportsStrongBox(context)
    return try {
      generateKeystoreHmacKey(strongBox = useStrongBox)
    } catch (_: Exception) {
      generateKeystoreHmacKey(strongBox = false)
    }
  }

  private fun generateKeystoreHmacKey(strongBox: Boolean): SecretKey {
    val keyGenerator = KeyGenerator.getInstance(
      KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
      ANDROID_KEYSTORE
    )
    val specBuilder = KeyGenParameterSpec.Builder(
      HMAC_KEY_ALIAS,
      KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
    ).setKeySize(256)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && strongBox) {
      specBuilder.setIsStrongBoxBacked(true)
    }
    keyGenerator.init(specBuilder.build())
    return keyGenerator.generateKey()
  }

  private fun getOrCreateAesWrapKey(context: Context): SecretKey {
    val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = ks.getEntry(DB_WRAP_KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
    if (existing != null) return existing.secretKey

    val useStrongBox = supportsStrongBox(context)
    return try {
      generateKeystoreAesKey(strongBox = useStrongBox)
    } catch (_: Exception) {
      generateKeystoreAesKey(strongBox = false)
    }
  }

  private fun generateKeystoreAesKey(strongBox: Boolean): SecretKey {
    val keyGenerator = KeyGenerator.getInstance(
      KeyProperties.KEY_ALGORITHM_AES,
      ANDROID_KEYSTORE
    )
    val specBuilder = KeyGenParameterSpec.Builder(
      DB_WRAP_KEY_ALIAS,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && strongBox) {
      specBuilder.setIsStrongBoxBacked(true)
    }
    keyGenerator.init(specBuilder.build())
    return keyGenerator.generateKey()
  }

  private fun supportsStrongBox(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
      context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

  internal fun toHex(bytes: ByteArray): String {
    val hex = CharArray(bytes.size * 2)
    val alphabet = "0123456789abcdef"
    for (i in bytes.indices) {
      val v = bytes[i].toInt() and 0xFF
      hex[i * 2] = alphabet[v ushr 4]
      hex[i * 2 + 1] = alphabet[v and 0x0F]
    }
    return String(hex)
  }
}
