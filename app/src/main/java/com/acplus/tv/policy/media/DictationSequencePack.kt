package com.acplus.tv.policy.media

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

private const val TAG = "DictationSong"

/**
 * One ordered key-sound pack: every letter plays the next clip and the cursor loops.
 *
 * The pack ships inside the APK. On the first load its assets are copied into app-private
 * storage once per bundle revision, so the player can open plain files without any storage
 * permission and every clip is still verified against the manifest before use.
 */
internal class DictationSequencePack(
    val id: String,
    val name: String,
    val segments: List<File>,
    val totalBytes: Long,
    val durationMs: Long,
    /** A single browser-friendly preview of the whole sequence, when the pack ships one. */
    val preview: File?,
)

internal sealed interface LocalPackResult {
    /** No prototype directory: the normal per-child sound configuration stays in charge. */
    data object Absent : LocalPackResult

    data class Ready(val pack: DictationSequencePack) : LocalPackResult

    /**
     * A prototype directory exists but is broken. The caller must not fall back to the
     * normal key sound: a broken local test pack is a visible failure, not a silent one.
     */
    data class Invalid(val reason: String) : LocalPackResult
}

internal object DictationSequencePackLoader {
    private const val ASSET_DIR = "dictation-song"
    private const val DIR = "dictation-song"
    private const val MANIFEST = "segments.json"

    @Volatile private var cachedKey: String? = null
    @Volatile private var cached: LocalPackResult? = null
    @Volatile private var bundledId: String? = null

    private fun assetManifest(context: Context): ByteArray =
        context.assets.open("$ASSET_DIR/$MANIFEST").use { it.readBytes() }

    /**
     * The pack id from the bundled manifest without copying or hashing any clip. The
     * dictation page reads the child's sound settings on the main thread; only this small
     * manifest read happens there.
     */
    fun peekId(context: Context): String? {
        bundledId?.let { return it }
        return try {
            val id = JSONObject(String(assetManifest(context), Charsets.UTF_8))
                .optString("id")
                .trim()
            if (id.isEmpty()) null else id.also { bundledId = it }
        } catch (t: Throwable) {
            Log.e(TAG, "could not read the bundled dictation pack id", t)
            null
        }
    }

    @Synchronized
    fun load(context: Context): LocalPackResult {
        val dir = try {
            ensureMaterialized(context)
        } catch (t: Throwable) {
            return invalid("bundled pack unavailable: ${t.message ?: t.javaClass.simpleName}")
        }
        val manifest = File(dir, MANIFEST)
        val key = "${manifest.absolutePath}:${manifest.length()}:${manifest.lastModified()}"
        cached?.let { if (cachedKey == key) return it }
        val result = parse(dir, manifest)
        cachedKey = key
        cached = result
        if (result is LocalPackResult.Ready) {
            Log.i(TAG, "bundled dictation pack ${result.pack.id}: ${result.pack.segments.size} clips")
        }
        return result
    }

    /**
     * Copies the bundled clips to app-private storage once per bundle revision. The marker
     * is the manifest digest: an app update that changes the pack republishes it, and an
     * interrupted copy leaves the old marker behind so the next load starts over.
     */
    private fun ensureMaterialized(context: Context): File {
        val hash = sha256(assetManifest(context))
        val dir = File(context.filesDir, DIR)
        val marker = File(context.filesDir, "$DIR.asset-hash")
        if (marker.isFile && marker.readText().trim() == hash && File(dir, MANIFEST).isFile) {
            return dir
        }
        val staging = File(context.filesDir, "$DIR.staging")
        staging.deleteRecursively()
        check(staging.mkdirs()) { "could not create the pack staging dir" }
        val names = context.assets.list(ASSET_DIR)?.filter { it.isNotBlank() }.orEmpty()
        check(names.isNotEmpty()) { "the bundled dictation pack is empty" }
        for (name in names) {
            context.assets.open("$ASSET_DIR/$name").use { input ->
                File(staging, name).outputStream().use { output -> input.copyTo(output) }
            }
        }
        check(File(staging, MANIFEST).isFile) { "the bundled dictation manifest is missing" }
        dir.deleteRecursively()
        check(staging.renameTo(dir)) { "could not publish the bundled dictation pack" }
        marker.writeText(hash)
        return dir
    }

    private fun parse(dir: File, manifest: File): LocalPackResult {
        return try {
            val root = JSONObject(manifest.readText())
            val id = root.optString("id").trim()
            val name = root.optString("name").trim()
            val advance = root.optString("advance", "sequence")
            val loop = root.optBoolean("loop", true)
            val array = root.optJSONArray("segments") ?: return invalid("missing segments")
            if (id.isEmpty() || !advance.equals("sequence", true) || !loop ||
                array.length() == 0
            ) {
                return invalid("bad header")
            }
            val files = ArrayList<File>(array.length())
            var totalBytes = 0L
            var totalDuration = 0L
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: return invalid("segment $index not an object")
                val file = item.optString("file").trim()
                if (file.isEmpty()) return invalid("segment $index has no file")
                val path = File(dir, file)
                if (!path.isFile) return invalid("segment $index missing: $file")
                val expected = item.optString("sha256").trim().lowercase()
                if (expected.isNotEmpty() && sha256(path) != expected) {
                    return invalid("segment $index sha256 mismatch")
                }
                totalBytes += path.length()
                totalDuration += item.optLong("durationMs", 0L).coerceAtLeast(0L)
                files += path
            }
            val previewName = root.optString("preview").trim()
            val preview = if (previewName.isEmpty()) {
                null
            } else {
                File(dir, previewName).takeIf { it.isFile && it.length() > 0L }
            }
            val declaredDuration = root.optLong("sourceDurationMs", 0L)
            LocalPackResult.Ready(
                DictationSequencePack(
                    id = id,
                    name = name.ifEmpty { id },
                    segments = files,
                    totalBytes = totalBytes,
                    durationMs = if (declaredDuration > 0) declaredDuration else totalDuration,
                    preview = preview,
                ),
            )
        } catch (t: Throwable) {
            Log.e(TAG, "could not read the bundled dictation pack", t)
            invalid(t.message ?: t.javaClass.simpleName)
        }
    }

    private fun invalid(reason: String): LocalPackResult {
        Log.e(TAG, "dictation pack rejected: $reason")
        return LocalPackResult.Invalid(reason)
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes)
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
