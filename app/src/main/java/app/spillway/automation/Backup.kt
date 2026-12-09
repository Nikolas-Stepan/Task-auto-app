package app.spillway.automation

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import app.spillway.data.CaptureEntity
import app.spillway.data.SecretStore
import app.spillway.data.TaskRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted local backups. The file is AES-256-GCM with a key derived (PBKDF2, 210k rounds) from a recovery
 * code that lives only in the Keystore-protected [SecretStore] and on whatever paper the user writes it on.
 * Nothing is uploaded: files go to Download/Spillway Backups, where the user's own cloud sync may pick them up
 * (still encrypted). The newest [KEEP] files are kept.
 */
class Backups(private val context: Context, private val tasks: TaskRepository, private val secrets: SecretStore) {
    companion object {
        const val KEEP = 7
        const val FOLDER = "Spillway Backups"
        private const val CODE_REF = "backup.recovery-code"
        private val MAGIC = "SPWB1".toByteArray(Charsets.US_ASCII)
        private const val ROUNDS = 210_000
        private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no 0/O/1/I

        fun normalise(code: String) = code.uppercase().filter { it in ALPHABET }
    }

    @Serializable
    private data class Capture(
        val id: String, val transcript: String, val editedTranscript: String? = null, val extractor: String,
        val sttEngine: String? = null, val createdAt: Long, val notes: String? = null,
    )

    @Serializable
    private data class Payload(
        val version: Int = 1, val createdAt: String, val tasks: List<String>, val occurrences: List<String>,
        val events: List<String>, val captures: List<Capture>,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val prefs = context.getSharedPreferences("backups", Context.MODE_PRIVATE)

    /** The recovery code, created on first use. Shown in Settings so the user can write it down. */
    fun recoveryCode(): String = secrets.get(CODE_REF) ?: run {
        val r = SecureRandom()
        val raw = (1..20).map { ALPHABET[r.nextInt(ALPHABET.length)] }.joinToString("")
        val code = raw.chunked(4).joinToString("-")
        secrets.put(CODE_REF, code)
        code
    }

    val lastBackupAt: Instant? get() = prefs.getLong("last", 0L).takeIf { it > 0 }?.let(Instant::ofEpochMilli)

    /** Writes one backup and prunes old ones. Returns the file name. */
    suspend fun backupNow(): String = withContext(Dispatchers.IO) {
        val rows = tasks.exportRows()
        val payload = Payload(
            createdAt = Instant.now().toString(), tasks = rows.tasks, occurrences = rows.occurrences, events = rows.events,
            captures = rows.captures.map { Capture(it.id, it.transcript, it.editedTranscript, it.extractor, it.sttEngine, it.createdAt, it.notes) },
        )
        val bytes = encrypt(json.encodeToString(Payload.serializer(), payload).toByteArray(Charsets.UTF_8), recoveryCode())
        val name = "spillway-backup-${LocalDate.now(ZoneId.systemDefault())}.spwb"
        val resolver = context.contentResolver
        // Same-day re-runs replace the earlier file rather than stacking "(1)" copies.
        ownFiles().filter { it.second == name }.forEach { resolver.delete(it.first, null, null) }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Couldn't create the backup file")
        try {
            resolver.openOutputStream(uri)!!.use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (t: Throwable) {
            resolver.delete(uri, null, null); throw t
        }
        ownFiles().drop(KEEP).forEach { resolver.delete(it.first, null, null) }
        prefs.edit().putLong("last", System.currentTimeMillis()).apply()
        name
    }

    /** Restores a file the user picked. Wrong code or a damaged file throws with a plain message. */
    suspend fun restore(uri: Uri, code: String): Int = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Couldn't open that file")
        if (!bytes.copyOfRange(0, minOf(bytes.size, MAGIC.size)).contentEquals(MAGIC)) error("That isn't a Spillway backup file")
        val plain = runCatching { decrypt(bytes, code) }.getOrElse { error("That recovery code doesn't open this backup") }
        val p = json.decodeFromString(Payload.serializer(), plain.toString(Charsets.UTF_8))
        tasks.importRows(
            TaskRepository.BackupRows(
                p.tasks, p.occurrences, p.events,
                p.captures.map { CaptureEntity(it.id, it.transcript, it.editedTranscript, it.extractor, it.sttEngine, it.createdAt, it.notes) },
            ),
        )
    }

    /** This app's backup files, newest first. */
    private fun ownFiles(): List<Pair<Uri, String>> {
        val out = mutableListOf<Pair<Uri, String>>()
        context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf("%$FOLDER%", "spillway-backup-%"),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use { c ->
            while (c.moveToNext()) out += android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)) to c.getString(1)
        }
        return out
    }

    private fun key(code: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(normalise(code).toCharArray(), salt, ROUNDS, 256)
        val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(k, "AES")
    }

    private fun encrypt(plain: ByteArray, code: String): ByteArray {
        val r = SecureRandom()
        val salt = ByteArray(16).also(r::nextBytes)
        val iv = ByteArray(12).also(r::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(code, salt), GCMParameterSpec(128, iv)) }
        c.updateAAD(MAGIC)
        return ByteArrayOutputStream().apply { write(MAGIC); write(salt); write(iv); write(c.doFinal(plain)) }.toByteArray()
    }

    private fun decrypt(file: ByteArray, code: String): ByteArray {
        require(file.size > MAGIC.size + 28 && file.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) { "Not a Spillway backup" }
        var p = MAGIC.size
        val salt = file.copyOfRange(p, p + 16); p += 16
        val iv = file.copyOfRange(p, p + 12); p += 12
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(code, salt), GCMParameterSpec(128, iv)) }
        c.updateAAD(MAGIC)
        return c.doFinal(file, p, file.size - p)
    }
}
