package com.aiformvault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.UUID
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Everything at rest is AES-256-GCM with a hardware-backed Android Keystore key: page images use it
 * directly, the vault metadata lives in a Room database whose SQLite engine is wrapped in SQLCipher
 * with a randomly generated key that is in turn sealed by the same Keystore key (issue #12). Before the
 * migration shipped the metadata was one encrypted JSON file (`vault.bin`); that path is retired now.
 * ponytail: one encrypted row set per vault, encrypted on the wire by SQLCipher; fine for thousands of documents.
 */
object Store {
    private const val ALIAS = "vault"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }.generateKey()
    }

    private fun seal(plain: ByteArray, k: SecretKey = key()): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k) }
        return c.iv + c.doFinal(plain)
    }

    private fun open(sealed: ByteArray, k: SecretKey = key()): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, sealed, 0, 12)) }
        return c.doFinal(sealed, 12, sealed.size - 12)
    }

    /** Write via temp file + rename so a crash mid-write can't corrupt the vault. */
    private fun atomicWrite(f: File, bytes: ByteArray) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(bytes)
        check(tmp.renameTo(f)) { "Couldn't commit encrypted file" }
    }

    private fun vaultFile(ctx: Context) = File(ctx.filesDir, "vault.bin")
    private fun imgDir(ctx: Context) = File(ctx.filesDir, "img")
    private fun imgFile(ctx: Context, docId: String, page: Int) = File(imgDir(ctx), "${docId}_$page.bin")

    // ---------- SQLCipher database (issue #12) ----------

    private fun db(ctx: Context): VaultDb {
        // The SQLCipher core native library is bundled in the AAR; it must be loaded per process.
        System.loadLibrary("sqlcipher")
        return VaultDb.open(ctx, dbPassphrase(ctx))
    }

    /** The database passphrase is a random 256-bit key sealed by the hardware-backed Android Keystore key. */
    private fun dbPassphrase(ctx: Context): ByteArray {
        val f = File(ctx.filesDir, "db.key")
        val raw = if (f.exists()) f.readBytes() else null
        val plain = raw?.let { open(it) }
        if (plain != null) return plain
        val key = key()
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val sealed = seal(bytes, key)
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(sealed)
        tmp.renameTo(f)
        return open(sealed, key)
    }

    /** Read: the SQLCipher database is the source of truth; only a genuinely new DB may fall back to legacy data. */
    fun load(ctx: Context): VaultData {
        return try {
            readFromDb(ctx)
        } catch (dbError: Exception) {
            val legacy = vaultFile(ctx)
            if (!legacy.exists()) throw IllegalStateException("Couldn't open the encrypted vault", dbError)
            runCatching { readLegacy(ctx) }.getOrElse { throw IllegalStateException("Couldn't open the encrypted vault or legacy backup", dbError) }
        }
    }

    private fun readFromDb(ctx: Context): VaultData {
        val db = db(ctx)
        val dao = db.dao()
        // First launch after the upgrade: migrate before loading the in-memory snapshot.
        if (dao.documents().isEmpty()) migrateLegacy(ctx, db)
        return VaultRows(
            documents = dao.documents(),
            facts = dao.facts(),
            people = dao.people(),
            manual = dao.manualFacts(),
            fieldsFilled = dao.fieldsFilled().firstOrNull()?.v?.toIntOrNull() ?: 0,
        ).toVault()
    }

    /**
     * One-time migration from the old JSON file: import into the encrypted database, verify the
     * counts, and only then retire the fallback copy. A corrupt file simply never migrates, so the
     * only good copy is never at risk.
     */
    private fun migrateLegacy(ctx: Context, db: VaultDb) {
        val legacy = vaultFile(ctx)
        if (!legacy.exists()) return
        val data = try { fromJson(JSONObject(String(open(legacy.readBytes())))) } catch (e: Exception) { return }
        db.dao().replaceAll(data.toRows())
        val back = VaultRows(
            documents = db.dao().documents(),
            facts = db.dao().facts(),
            people = db.dao().people(),
            manual = db.dao().manualFacts(),
            fieldsFilled = db.dao().fieldsFilled().firstOrNull()?.v?.toIntOrNull() ?: 0,
        )
        val ok = back.documents.size == data.documents.size && back.facts.size == data.documents.sumOf { it.facts.size }
        if (!ok) return
        legacy.renameTo(File(ctx.filesDir, "vault.bin.migrated"))
    }

    private fun readLegacy(ctx: Context): VaultData =
        vaultFile(ctx).takeIf { it.exists() }?.let { fromJson(JSONObject(String(open(it.readBytes())))) } ?: VaultData()

    fun save(ctx: Context, data: VaultData) {
        // Replaces the whole row set inside one SQLCipher transaction (see VaultDao.replaceAll).
        db(ctx).dao().replaceAll(data.toRows())
    }

    fun saveRestored(ctx: Context, data: VaultData, added: List<Document>) {
        try {
            save(ctx, data)
        } catch (e: Exception) {
            added.forEach { deleteImages(ctx, it.id) }
            throw e
        }
    }

    class ImageReplacement internal constructor(private val docId: String, private val previous: File) {
        fun commit(): Boolean = previous.deleteRecursively()
        fun rollback(ctx: Context) {
            deleteImages(ctx, docId)
            previous.listFiles().orEmpty().forEach { old ->
                check(old.renameTo(File(imgDir(ctx), "${docId}_${old.name.removePrefix("$docId-")}")))
            }
            previous.deleteRecursively()
        }
    }

    fun saveImages(ctx: Context, docId: String, pages: List<Uri>) {
        stageImageReplacement(ctx, docId, pages).commit()
    }

    fun stageImageReplacement(ctx: Context, docId: String, pages: List<Uri>): ImageReplacement {
        require(pages.isNotEmpty()) { "No document pages to save" }
        val dir = imgDir(ctx)
        val staging = File(dir, ".$docId-${UUID.randomUUID()}.staging").apply { check(mkdirs()) }
        val previous = File(dir, ".$docId-${UUID.randomUUID()}.previous").apply { check(mkdirs()) }
        var installed = 0
        val moved = mutableListOf<Pair<File, File>>()
        try {
            val k = key()
            pages.forEachIndexed { i, uri ->
                val bmp = decodeScaled(ctx, uri, 2000) ?: error("Couldn't read page ${i + 1}")
                val out = ByteArrayOutputStream()
                check(bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)) { "Couldn't encode page ${i + 1}" }
                atomicWrite(File(staging, "$i.bin"), seal(out.toByteArray(), k))
            }
            val oldFiles = dir.listFiles { f -> f.name.startsWith("${docId}_") }.orEmpty()
            oldFiles.forEach { old ->
                val backup = File(previous, "${docId}-${old.name.removePrefix("${docId}_")}")
                check(old.renameTo(backup))
                moved += old to backup
            }
            pages.indices.forEach { i ->
                check(File(staging, "$i.bin").renameTo(imgFile(ctx, docId, i))) { "Couldn't save page ${i + 1}" }
                installed++
            }
            return ImageReplacement(docId, previous)
        } catch (e: Exception) {
            repeat(installed) { imgFile(ctx, docId, it).delete() }
            moved.forEach { (original, backup) -> check(backup.renameTo(original)) { "Couldn't restore the previous page files" } }
            throw e
        } finally {
            staging.deleteRecursively()
            if (!previous.listFiles().orEmpty().isNotEmpty()) previous.deleteRecursively()
        }
    }

    fun image(ctx: Context, docId: String, page: Int, maxPx: Int = 2000): Bitmap? {
        val f = imgFile(ctx, docId, page).takeIf { it.exists() } ?: return null
        val bytes = open(f.readBytes())
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        opts.inSampleSize = sampleSize(opts.outWidth, opts.outHeight, maxPx)
        opts.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    /** Decrypted JPEG bytes, for sharing a page out of the app on the user's request. */
    fun imageBytes(ctx: Context, docId: String, page: Int): ByteArray? = imgFile(ctx, docId, page).takeIf { it.exists() }?.let { open(it.readBytes()) }

    fun deleteImages(ctx: Context, docId: String) {
        imgDir(ctx).listFiles { f -> f.name.startsWith("${docId}_") }?.forEach { it.delete() }
    }

    /** Drops page files past [keep]. Used when a document is updated with fewer pages than before. */
    fun pruneImages(ctx: Context, docId: String, keep: Int): Boolean {
        val oldFiles = imgDir(ctx).listFiles { f -> f.name.startsWith("${docId}_") }.orEmpty().filter { f ->
            val page = f.name.removePrefix("${docId}_").removeSuffix(".bin").toIntOrNull()
            page == null || page >= keep
        }
        return oldFiles.all { !it.exists() || it.delete() }
    }

    /** "Forgot PIN" last resort: there's no account to recover through, so the vault goes. */
    fun wipe(ctx: Context) {
        ctx.filesDir.deleteRecursively()
        ctx.cacheDir.deleteRecursively()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
    }

    fun decodeScaled(ctx: Context, uri: Uri, maxPx: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        opts.inSampleSize = sampleSize(opts.outWidth, opts.outHeight, maxPx)
        opts.inJustDecodeBounds = false
        val decoded = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val orientation = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(270f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
            }
        }
        if (matrix.isIdentity) return decoded
        return runCatching { Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true) }
            .getOrElse { decoded }
    }

    private fun sampleSize(w: Int, h: Int, maxPx: Int): Int {
        var s = 1
        while (maxOf(w, h) / (s * 2) >= maxPx) s *= 2
        return s
    }

    // ---------- Backup: passphrase-encrypted .aivault (PBKDF2 + AES-256-GCM over a zip) ----------

    private val MAGIC = "AIVAULT1".toByteArray()

    private fun readBounded(input: InputStream, limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            require(total <= limit) { "Backup exceeds the supported size limit" }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun passKey(pass: CharArray, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(pass, salt, 210_000, 256)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    // ponytail: builds the backup in memory, fine up to a few hundred MB of scans; stream it if vaults get bigger.
    fun exportBackup(ctx: Context, data: VaultData, pass: CharArray, out: Uri) {
        try {
            val zip = ByteArrayOutputStream()
            ZipOutputStream(zip).use { z ->
                z.putNextEntry(ZipEntry("vault.json")); z.write(toJson(data).toString().toByteArray()); z.closeEntry()
                for (d in data.documents) for (p in 0 until d.pages) {
                    val bytes = imageBytes(ctx, d.id, p) ?: error("Missing page ${p + 1} of ${d.title}")
                    z.putNextEntry(ZipEntry("img/${d.id}_$p.jpg")); z.write(bytes); z.closeEntry()
                }
            }
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val sealed = seal(zip.toByteArray(), passKey(pass, salt))
            ctx.contentResolver.openOutputStream(out)?.use { it.write(MAGIC + salt + sealed) } ?: error("Couldn't write the backup file")
        } finally {
            pass.fill('\u0000')
        }
    }

    /** Merges a backup into the current vault: adds documents and people it doesn't already have. Returns the merged vault. */
    fun importBackup(ctx: Context, current: VaultData, pass: CharArray, file: Uri): VaultData {
        try {
            return importBackupContents(ctx, current, pass, file)
        } finally {
            pass.fill('\u0000')
        }
    }

    private fun importBackupContents(ctx: Context, current: VaultData, pass: CharArray, file: Uri): VaultData {
        val all = ctx.contentResolver.openInputStream(file)?.use { readBounded(it, 512L * 1024 * 1024) } ?: error("Couldn't read the backup file")
        require(all.size > 40 && all.copyOfRange(0, 8).contentEquals(MAGIC)) { "That isn't an AI Form & Vault backup" }
        val zipBytes = runCatching { open(all.copyOfRange(24, all.size), passKey(pass, all.copyOfRange(8, 24))) }
            .getOrElse { throw IllegalArgumentException("Wrong passphrase") }
        var restored: VaultData? = null
        val images = mutableMapOf<String, ByteArray>()
        var total = 0L
        var entries = 0
        ZipInputStream(zipBytes.inputStream()).use { z ->
            generateSequence { z.nextEntry }.forEach { e ->
                require(++entries <= 20_000) { "Backup contains too many entries" }
                val imageName = Regex("""img/([0-9a-fA-F-]{36})_(\d+)\.jpg""").matchEntire(e.name)
                require(e.name == "vault.json" || imageName != null) { "Backup contains an unsupported entry" }
                require(e.name != "vault.json" || restored == null) { "Backup contains duplicate metadata" }
                val limit = if (e.name == "vault.json") 16L * 1024 * 1024 else 32L * 1024 * 1024
                val bytes = readBounded(z, limit)
                total += bytes.size
                require(total <= 512L * 1024 * 1024) { "Backup exceeds the supported size limit" }
                if (e.name == "vault.json") restored = fromJson(JSONObject(String(bytes)))
                else images[e.name.removePrefix("img/").removeSuffix(".jpg")] = bytes
            }
        }
        val vault = requireNotNull(restored) { "Backup metadata is missing" }
        require(vault.documents.all { it.id.matches(Regex("""[0-9a-fA-F-]{36}""")) && it.pages >= 0 }) { "Backup contains an invalid document" }
        val newDocs = vault.documents.filter { r -> current.documents.none { it.id == r.id } }
        require(newDocs.all { d -> (0 until d.pages).all { p -> "${d.id}_$p" in images } }) { "Backup is missing one or more document pages" }
        val staged = File(imgDir(ctx), ".restore-${UUID.randomUUID()}.staging").apply { check(mkdirs()) }
        val installed = mutableListOf<File>()
        try {
            val k = key()
            for (d in newDocs) for (p in 0 until d.pages) atomicWrite(File(staged, "${d.id}_$p.bin"), seal(images.getValue("${d.id}_$p"), k))
            // Keep one "Me": a restored self merges into the current one.
            val selfMap = if (current.self != null && vault.self != null) mapOf(vault.self!!.id to current.self!!.id) else emptyMap()
            val newPeople = vault.people.filter { r -> r.id !in selfMap && current.people.none { it.id == r.id } }
            val merged = current.copy(
                documents = current.documents + newDocs.map { it.copy(ownerId = selfMap[it.ownerId] ?: it.ownerId) },
                people = current.people + newPeople,
                manual = current.manual + vault.manual.filter { r -> current.manual.none { it.key == r.key && it.value == r.value } },
                fieldsFilled = maxOf(current.fieldsFilled, vault.fieldsFilled),
            )
            newDocs.forEach { d -> for (p in 0 until d.pages) {
                val target = imgFile(ctx, d.id, p)
                check(File(staged, "${d.id}_$p.bin").renameTo(target)) { "Couldn't restore page ${p + 1} of ${d.title}" }
                installed += target
            } }
            return merged
        } catch (e: Exception) {
            installed.forEach { it.delete() }
            throw e
        } finally {
            staged.deleteRecursively()
        }
    }

    // ---------- JSON ----------

    private fun toJson(d: VaultData) = JSONObject()
        .put("documents", JSONArray(d.documents.map { doc ->
            JSONObject().put("id", doc.id).put("type", doc.type.name).put("category", doc.category.name).put("title", doc.title)
                .put("owner", doc.ownerId).put("pages", doc.pages).put("note", doc.note).put("createdAt", doc.createdAt)
                .put("facts", JSONArray(doc.facts.map { JSONObject().put("k", it.key.name).put("v", it.value) }))
        }))
        .put("people", JSONArray(d.people.map {
            JSONObject().put("id", it.id).put("name", it.name).put("relation", it.relation.name).put("confirmed", it.confirmed).put("evidence", it.evidence)
        }))
        .put("manual", JSONArray(d.manual.map { JSONObject().put("k", it.key.name).put("v", it.value).put("t", it.savedAt) }))
        .put("fieldsFilled", d.fieldsFilled)

    private fun <T> JSONArray.map(f: (JSONObject) -> T) = List(length()) { f(getJSONObject(it)) }

    private fun fromJson(o: JSONObject) = VaultData(
        documents = o.getJSONArray("documents").map { j ->
            Document(
                id = j.getString("id"), type = DocType.valueOf(j.getString("type")), category = Category.valueOf(j.getString("category")),
                title = j.getString("title"), ownerId = j.getString("owner"),
                facts = j.getJSONArray("facts").map { Fact(FactKey.valueOf(it.getString("k")), it.getString("v")) },
                pages = j.getInt("pages"), note = j.optString("note"), createdAt = j.getLong("createdAt"),
            )
        },
        people = o.getJSONArray("people").map {
            Person(it.getString("id"), it.getString("name"), Relation.valueOf(it.getString("relation")), it.getBoolean("confirmed"), it.optString("evidence"))
        },
        manual = o.getJSONArray("manual").map { ManualFact(FactKey.valueOf(it.getString("k")), it.getString("v"), it.getLong("t")) },
        fieldsFilled = o.optInt("fieldsFilled"),
    )
}
