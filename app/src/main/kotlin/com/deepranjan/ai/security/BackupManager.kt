package com.deepranjan.ai.security

import android.content.Context
import android.net.Uri
import com.deepranjan.ai.core.security.BackupCrypto
import com.deepranjan.ai.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Backups that can safely leave the phone. The database on the device is encrypted with a key
 * that cannot be exported, so a backup re-encrypts a plain copy of the data with a password the
 * user chooses (PBKDF2 + AES-256-GCM, see BackupCrypto). The plain copy only ever exists in the
 * app's private cache for the moment it takes to encrypt it.
 *
 * Meeting recordings are not included: they are large, and stay protected on the device.
 */
class BackupManager(private val context: Context) {

    suspend fun export(db: AppDatabase, passphrase: ByteArray, target: Uri, password: CharArray) = withContext(Dispatchers.IO) {
        val plain = File(context.cacheDir, "export-plain.db")
        try {
            plain.delete()
            // Flush the write-ahead log, then let SQLCipher write an unencrypted copy.
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
            val src = SQLiteDatabase.openDatabase(context.getDatabasePath(AppDatabase.FILE_NAME).path, passphrase, null, SQLiteDatabase.OPEN_READWRITE, null, null)
            try {
                src.rawExecSQL("ATTACH DATABASE '${plain.path.replace("'", "''")}' AS plaintext KEY ''")
                src.rawExecSQL("SELECT sqlcipher_export('plaintext')")
                src.rawExecSQL("DETACH DATABASE plaintext")
            } finally {
                src.close()
            }
            val zip = ByteArrayOutputStream()
            ZipOutputStream(zip).use { z ->
                z.putNextEntry(ZipEntry("deepranjan.db")); FileInputStream(plain).use { it.copyTo(z) }; z.closeEntry()
                z.putNextEntry(ZipEntry("format.txt")); z.write("deepranjan-ai-backup 1".toByteArray()); z.closeEntry()
            }
            context.contentResolver.openOutputStream(target)?.use { out ->
                BackupCrypto.encrypt(ByteArrayInputStream(zip.toByteArray()), out, password)
            } ?: throw IllegalStateException("Could not open the backup destination")
        } finally {
            overwriteAndDelete(plain)
        }
    }

    /**
     * Restores a backup over the current data. The app must be restarted afterwards.
     * @throws com.deepranjan.ai.core.security.WrongPasswordException on a wrong password or damaged file
     */
    suspend fun import(db: AppDatabase, passphrase: ByteArray, source: Uri, password: CharArray) = withContext(Dispatchers.IO) {
        val plain = File(context.cacheDir, "import-plain.db")
        try {
            val zipBytes = ByteArrayOutputStream()
            context.contentResolver.openInputStream(source)?.use { BackupCrypto.decrypt(it, zipBytes, password) }
                ?: throw IllegalStateException("Could not open the backup file")
            var found = false
            ZipInputStream(ByteArrayInputStream(zipBytes.toByteArray())).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.name == "deepranjan.db") { FileOutputStream(plain).use { z.copyTo(it) }; found = true }
                }
            }
            require(found) { "The backup does not contain a database" }
            db.close()
            val dbFile = context.getDatabasePath(AppDatabase.FILE_NAME)
            listOf(dbFile, File(dbFile.path + "-wal"), File(dbFile.path + "-shm")).forEach { it.delete() }
            // Re-encrypt the restored data with this device's own key: open a new encrypted database
            // the same way the app does, and copy the plain one into it.
            val enc = SQLiteDatabase.openOrCreateDatabase(dbFile.path, passphrase, null, null, null)
            try {
                enc.rawExecSQL("ATTACH DATABASE '${plain.path.replace("'", "''")}' AS plaintext KEY ''")
                enc.rawExecSQL("SELECT sqlcipher_export('main', 'plaintext')")
                val version = enc.rawQuery("PRAGMA plaintext.user_version", arrayOf<String>()).use { c -> if (c.moveToFirst()) c.getInt(0) else 1 }
                enc.rawExecSQL("PRAGMA user_version = $version")
                enc.rawExecSQL("DETACH DATABASE plaintext")
            } finally {
                enc.close()
            }
        } finally {
            overwriteAndDelete(plain)
        }
    }

    private fun overwriteAndDelete(f: File) {
        if (!f.exists()) return
        runCatching {
            val len = f.length()
            FileOutputStream(f).use { o -> val zeros = ByteArray(1 shl 16); var left = len; while (left > 0) { val n = minOf(left, zeros.size.toLong()).toInt(); o.write(zeros, 0, n); left -= n } }
        }
        f.delete()
        File(f.path + "-journal").delete()
    }
}
