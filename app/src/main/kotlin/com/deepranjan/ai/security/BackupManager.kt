package com.deepranjan.ai.security

import android.content.Context
import android.net.Uri
import com.deepranjan.ai.core.security.BackupCrypto
import com.deepranjan.ai.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What a backup file holds once opened with the user's password. */
class BackupContents(val database: ByteArray, val databasePassphrase: ByteArray)

/**
 * Backups that can safely leave the phone.
 *
 * On the device the database is encrypted with a passphrase that is itself locked to this phone's
 * Keystore, so the database file alone is useless anywhere else. A backup therefore contains the
 * database file exactly as it is on disk (still encrypted) together with its passphrase, and the
 * whole archive is encrypted with a password the user chooses (PBKDF2 + AES-256-GCM, see
 * BackupCrypto). No unencrypted copy of the data is written anywhere at any point.
 *
 * Restoring puts the database file back and locks its passphrase to the new phone's Keystore.
 * Meeting recordings are not included: they are large, and stay protected on the device.
 */
class BackupManager(private val context: Context) {

    suspend fun export(db: AppDatabase, passphrase: ByteArray, target: Uri, password: CharArray) = withContext(Dispatchers.IO) {
        require(passphrase.isNotEmpty()) { "The database key is not available" }
        val dbFile = context.getDatabasePath(AppDatabase.FILE_NAME)
        // Move everything from the write-ahead log into the main file, then copy it while holding a
        // transaction so nothing can change underneath.
        db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        var snapshot = ByteArray(0)
        db.runInTransaction { snapshot = dbFile.readBytes() }
        check(snapshot.size > 1024) { "The database file could not be read" }

        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { z ->
            z.putNextEntry(ZipEntry(ENTRY_FORMAT)); z.write(FORMAT.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry(ENTRY_DB)); z.write(snapshot); z.closeEntry()
            z.putNextEntry(ZipEntry(ENTRY_KEY)); z.write(passphrase); z.closeEntry()
        }
        context.contentResolver.openOutputStream(target)?.use { out ->
            BackupCrypto.encrypt(ByteArrayInputStream(zip.toByteArray()), out, password)
        } ?: throw IllegalStateException("Could not open the backup destination")
    }

    /**
     * Opens a backup. Nothing on the phone is touched.
     * @throws com.deepranjan.ai.core.security.WrongPasswordException on a wrong password or damaged file
     */
    fun open(source: InputStream, password: CharArray): BackupContents {
        val zipBytes = ByteArrayOutputStream()
        BackupCrypto.decrypt(source, zipBytes, password)
        var database: ByteArray? = null
        var key: ByteArray? = null
        var format: String? = null
        ZipInputStream(ByteArrayInputStream(zipBytes.toByteArray())).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                when (e.name) {
                    ENTRY_DB -> database = z.readBytes()
                    ENTRY_KEY -> key = z.readBytes()
                    ENTRY_FORMAT -> format = String(z.readBytes())
                }
            }
        }
        require(format == FORMAT) { "This backup was made by a different version and cannot be read" }
        val d = database; val k = key
        require(d != null && d.size > 1024 && k != null && k.size == 32) { "The backup is incomplete" }
        return BackupContents(d, k)
    }

    /**
     * Restores a backup over the current data. The app must be restarted afterwards.
     * The backup is opened and checked completely before anything on the phone is replaced.
     */
    suspend fun import(db: AppDatabase, source: Uri, password: CharArray) = withContext(Dispatchers.IO) {
        val contents = context.contentResolver.openInputStream(source)?.use { open(it, password) }
            ?: throw IllegalStateException("Could not open the backup file")
        db.close()
        val dbFile = context.getDatabasePath(AppDatabase.FILE_NAME)
        val tmp = File(dbFile.path + ".restore")
        tmp.writeBytes(contents.database)
        listOf(File(dbFile.path + "-wal"), File(dbFile.path + "-shm")).forEach { it.delete() }
        check(tmp.renameTo(dbFile)) { "Could not put the restored database in place" }
        DatabaseKey.replace(context, contents.databasePassphrase)
    }

    companion object {
        private const val FORMAT = "deepranjan-ai-backup 2"
        private const val ENTRY_FORMAT = "format.txt"
        private const val ENTRY_DB = "deepranjan.db"
        private const val ENTRY_KEY = "database.key"
    }
}
