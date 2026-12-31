package com.example.aadhaarscanner

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

data class AadhaarRecord(
    val id: Long,
    val name: String,
    val aadhaar: String,
    val dob: String,
    val gender: String,
    val address: String,
    val createdAt: Long,
    val portraitPath: String
) {
    val maskedAadhaar: String
        get() = if (aadhaar.length == 12) "•••• •••• " + aadhaar.takeLast(4) else "Not captured"
}

/**
 * App-private SQLite store. Identity fields and photo bytes are AES-GCM encrypted
 * with a key held by Android Keystore. Only a masked Aadhaar value is indexed.
 */
class SecureRecordStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "aadhaar_vault.db", null, 1) {

    private val appContext = context.applicationContext
    private val alias = "AadhaarVisionVaultKey"

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE records (
                _id INTEGER PRIMARY KEY AUTOINCREMENT,
                masked_aadhaar TEXT NOT NULL,
                encrypted_payload BLOB NOT NULL,
                portrait_path TEXT NOT NULL,
                front_path TEXT,
                back_path TEXT,
                created_at INTEGER NOT NULL
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX records_created_idx ON records(created_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // This first version intentionally has no destructive automatic migration.
    }

    fun save(
        name: String,
        aadhaar: String,
        dob: String,
        gender: String,
        address: String,
        portrait: Bitmap?,
        frontCard: Bitmap?,
        backCard: Bitmap?
    ): Long {
        val safeId = aadhaar.filter { it in '0'..'9' }
        require(safeId.length == 12) { "Enter a valid 12-digit Aadhaar number before saving." }
        val payload = JSONObject().apply {
            put("name", name)
            put("aadhaar", safeId)
            put("dob", dob)
            put("gender", gender)
            put("address", address)
        }.toString().toByteArray(StandardCharsets.UTF_8)

        val createdFiles = mutableListOf<File>()
        fun savePhoto(bitmap: Bitmap?, label: String): String {
            if (bitmap == null) return ""
            val file = File(File(appContext.filesDir, "aadhaar-vault"), label + "-" + UUID.randomUUID() + ".enc")
            file.parentFile?.mkdirs()
            val jpeg = java.io.ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 88, output)
                output.toByteArray()
            }
            file.writeBytes(encrypt(jpeg))
            createdFiles.add(file)
            return file.relativeTo(appContext.filesDir).path
        }

        val portraitPath = savePhoto(portrait ?: frontCard ?: backCard, "portrait")
        require(portraitPath.isNotBlank()) { "Capture the front or back card photo before saving." }
        val frontPath = savePhoto(frontCard, "front")
        val backPath = savePhoto(backCard, "back")

        return try {
            val values = ContentValues().apply {
                put("masked_aadhaar", "XXXX-XXXX-" + safeId.takeLast(4))
                put("encrypted_payload", encrypt(payload))
                put("portrait_path", portraitPath)
                put("front_path", frontPath)
                put("back_path", backPath)
                put("created_at", System.currentTimeMillis())
            }
            writableDatabase.insertOrThrow("records", null, values)
        } catch (error: Exception) {
            createdFiles.forEach { it.delete() }
            throw error
        }
    }

    fun records(): List<AadhaarRecord> {
        val result = mutableListOf<AadhaarRecord>()
        readableDatabase.query(
            "records",
            arrayOf("_id", "encrypted_payload", "portrait_path", "created_at"),
            null, null, null, null, "created_at DESC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val payload = JSONObject(String(decrypt(cursor.getBlob(1)), StandardCharsets.UTF_8))
                result.add(
                    AadhaarRecord(
                        id = cursor.getLong(0),
                        name = payload.optString("name"),
                        aadhaar = payload.optString("aadhaar"),
                        dob = payload.optString("dob"),
                        gender = payload.optString("gender"),
                        address = payload.optString("address"),
                        createdAt = cursor.getLong(3),
                        portraitPath = cursor.getString(2)
                    )
                )
            }
        }
        return result
    }

    fun loadPhoto(relativePath: String): Bitmap? {
        if (relativePath.isBlank()) return null
        return try {
            val file = File(appContext.filesDir, relativePath)
            if (!file.exists()) null else {
                val clear = decrypt(file.readBytes())
                BitmapFactory.decodeByteArray(clear, 0, clear.size)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(clear: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(clear)
        return ByteBuffer.allocate(4 + iv.size + encrypted.size)
            .putInt(iv.size).put(iv).put(encrypted).array()
    }

    private fun decrypt(blob: ByteArray): ByteArray {
        require(blob.size > 16) { "Encrypted record is damaged." }
        val buffer = ByteBuffer.wrap(blob)
        val ivLength = buffer.int
        require(ivLength in 12..16 && ivLength < buffer.remaining()) { "Invalid encrypted record." }
        val iv = ByteArray(ivLength).also { buffer.get(it) }
        val encrypted = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), javax.crypto.spec.GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted)
    }
}
