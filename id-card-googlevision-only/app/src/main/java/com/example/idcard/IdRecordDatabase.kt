package com.example.idcard

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class IdRecord(
    val id: Long,
    val fullName: String,
    val aadhaarNumber: String,
    val dateOfBirth: String,
    val gender: String,
    val address: String,
    val frontPhotoPath: String,
    val backPhotoPath: String,
    val createdAt: Long
)

class IdRecordDatabase(context: Context) :
    SQLiteOpenHelper(context, "zig_aadhaar_records.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE id_records (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                full_name TEXT NOT NULL,
                aadhaar_enc TEXT NOT NULL,
                date_of_birth TEXT NOT NULL DEFAULT '',
                gender TEXT NOT NULL DEFAULT '',
                address TEXT NOT NULL DEFAULT '',
                front_photo_path TEXT NOT NULL,
                back_photo_path TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_id_records_created ON id_records(created_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Versioned migrations are added here; never silently discard identity records.
    }

    fun insertRecord(
        name: String, aadhaar: String, dob: String, gender: String,
        address: String, frontPhoto: String, backPhoto: String
    ): Long {
        require(aadhaar.matches(Regex("[0-9]{12}"))) { "Aadhaar must contain exactly 12 digits." }
        require(frontPhoto.isNotBlank()) { "Capture the front of the card before saving." }
        val values = ContentValues().apply {
            put("full_name", name.trim())
            put("aadhaar_enc", LocalVault.encrypt(aadhaar))
            put("date_of_birth", dob.trim())
            put("gender", gender.trim())
            put("address", address.trim())
            put("front_photo_path", frontPhoto)
            put("back_photo_path", backPhoto)
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insertOrThrow("id_records", null, values)
    }

    fun allRecords(): List<IdRecord> {
        val result = ArrayList<IdRecord>()
        readableDatabase.query(
            "id_records",
            arrayOf("id", "full_name", "aadhaar_enc", "date_of_birth", "gender",
                "address", "front_photo_path", "back_photo_path", "created_at"),
            null, null, null, null, "created_at DESC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val encrypted = cursor.getString(2)
                val aadhaar = runCatching { LocalVault.decrypt(encrypted) }.getOrDefault("")
                result.add(
                    IdRecord(
                        id = cursor.getLong(0),
                        fullName = cursor.getString(1).orEmpty(),
                        aadhaarNumber = aadhaar,
                        dateOfBirth = cursor.getString(3).orEmpty(),
                        gender = cursor.getString(4).orEmpty(),
                        address = cursor.getString(5).orEmpty(),
                        frontPhotoPath = cursor.getString(6).orEmpty(),
                        backPhotoPath = cursor.getString(7).orEmpty(),
                        createdAt = cursor.getLong(8)
                    )
                )
            }
        }
        return result
    }
}
