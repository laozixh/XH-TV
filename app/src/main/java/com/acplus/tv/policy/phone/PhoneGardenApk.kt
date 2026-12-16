package com.acplus.tv.policy.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.acplus.tv.BuildConfig
import com.planyourtv.policy.PolicyRuntime
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * PHONE-SEAM: downloads the Youxiaobei Orchard (gardening check-in) APK after this phone is
 * bound to a family. The TV flavors never call this object.
 *
 * The file is only downloaded. Installing it is always the parent's tap and goes through the
 * system package installer; nothing here installs silently. The endpoint is the public
 * `/garden-apk/latest` metadata call: the backend derives the deployment mode from its own
 * storage directory, and `publicDownloadUrl` is the static CDN URL documented for in-app
 * self-upgrade (plain UA, Range supported).
 */
internal object PhoneGardenApk {
    const val GARDEN_PACKAGE = "com.uxb.garden"
    private const val HTTP_RANGE_NOT_SATISFIABLE = 416

    /** Hard-coded child-mode exemption consumed by [com.planyourtv.runtime.LocalPolicyRuntime]. */
    val EXEMPT_PACKAGES: Set<String> = setOf(GARDEN_PACKAGE)

    private const val TAG = "PhoneGardenApk"
    private const val PREFS = "phone_garden_apk"
    private const val KEY_VERSION = "version_code"
    private const val KEY_MD5 = "md5"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val REDIRECT_LIMIT = 5
    private const val PROGRESS_INTERVAL_MS = 250L
    private const val DEBOUNCE_MS = 60_000L
    private val MD5_PATTERN = Regex("^[0-9a-fA-F]{32}$")

    sealed class State {
        object Idle : State()
        object Checking : State()
        data class Downloading(val versionCode: Int, val bytes: Long, val total: Long) : State()
        data class Downloaded(val versionCode: Int, val versionName: String) : State()
        data class Installed(val versionCode: Long, val versionName: String) : State()
        data class Failed(val failure: Failure) : State()
    }

    enum class Failure {
        NOT_PUBLISHED,
        INVALID_METADATA,
        DOWNLOAD,
        VERIFY,
        STORAGE,
    }

    private data class Latest(
        val versionCode: Int,
        val versionName: String,
        val url: String,
        val fileSize: Long,
        val md5: String,
    )

    private data class Archive(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
    )

    private data class DownloadedFile(
        val file: File,
        val versionCode: Int,
        val versionName: String,
    )

    private sealed class LatestResult {
        data class Found(val latest: Latest) : LatestResult()
        object NotPublished : LatestResult()
        object Invalid : LatestResult()
        data class Error(val detail: String) : LatestResult()
    }

    private class GardenException(val failure: Failure, message: String) : IOException(message)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val inFlight = AtomicBoolean(false)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var lastAttemptAt = 0L

    /** Binding succeeded. A first download runs immediately; repeats are debounced. */
    fun onBound(context: Context) {
        ensure(context.applicationContext, force = true)
    }

    /** Guard/mode start. Only a bound phone asks the backend; an unbound one shows local state. */
    fun onStart(context: Context) {
        val app = context.applicationContext
        refresh(app)
        if (PolicyRuntime.state.value.bound) {
            ensure(app, force = false)
        }
    }

    fun retry(context: Context) {
        ensure(context.applicationContext, force = true)
    }

    /** Re-reads installed/downloaded state, e.g. after returning from the system installer. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        scope.launch { refreshNow(app) }
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    /** Returns false when the system settings page could not be opened (already logged). */
    fun openInstallSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "cannot open unknown-app-sources settings", t)
            false
        }
    }

    /** Hands the downloaded APK to the system installer. Never installs by itself. */
    fun install(context: Context) {
        scope.launch {
            val app = context.applicationContext
            val downloaded = try {
                downloadedFile(app)
            } catch (t: Throwable) {
                Log.e(TAG, "cannot read downloaded garden apk", t)
                _state.value = State.Failed(Failure.STORAGE)
                return@launch
            }
            if (downloaded == null) {
                Log.w(TAG, "install requested without a downloaded garden apk")
                refreshNow(app)
                return@launch
            }
            if (!canInstall(app)) {
                openInstallSettings(app)
                return@launch
            }
            val uri = try {
                FileProvider.getUriForFile(app, "${app.packageName}.files", downloaded.file)
            } catch (t: Throwable) {
                Log.e(TAG, "FileProvider rejected ${downloaded.file.name}", t)
                _state.value = State.Failed(Failure.STORAGE)
                return@launch
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                app.startActivity(intent)
            } catch (t: Throwable) {
                Log.e(TAG, "cannot launch the system installer", t)
            }
        }
    }

    private fun ensure(context: Context, force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastAttemptAt < DEBOUNCE_MS) return
        if (!inFlight.compareAndSet(false, true)) return
        lastAttemptAt = now
        scope.launch {
            try {
                mutex.withLock { runCheck(context) }
            } catch (t: Throwable) {
                Log.e(TAG, "garden check failed", t)
                _state.value = State.Failed(Failure.DOWNLOAD)
            } finally {
                inFlight.set(false)
            }
        }
    }

    private fun runCheck(context: Context) {
        if (_state.value !is State.Downloading) {
            _state.value = State.Checking
        }
        val installed = try {
            installedInfo(context)
        } catch (t: Throwable) {
            Log.e(TAG, "installed package lookup failed", t)
            _state.value = State.Failed(Failure.STORAGE)
            return
        }
        when (val result = fetchLatest()) {
            is LatestResult.NotPublished -> {
                Log.w(TAG, "garden apk not published for this deployment")
                _state.value = if (installed != null) {
                    State.Installed(installed.first, installed.second)
                } else {
                    State.Failed(Failure.NOT_PUBLISHED)
                }
            }
            is LatestResult.Invalid -> {
                Log.e(TAG, "garden apk metadata is incomplete or invalid")
                _state.value = if (installed != null) {
                    State.Installed(installed.first, installed.second)
                } else {
                    State.Failed(Failure.INVALID_METADATA)
                }
            }
            is LatestResult.Error -> {
                Log.e(TAG, "garden apk metadata request failed: ${result.detail}")
                _state.value = if (installed != null) {
                    State.Installed(installed.first, installed.second)
                } else {
                    State.Failed(Failure.DOWNLOAD)
                }
            }
            is LatestResult.Found -> {
                val latest = result.latest
                if (installed != null && latest.versionCode.toLong() <= installed.first) {
                    _state.value = State.Installed(installed.first, installed.second)
                    return
                }
                val dir = gardenDir(context)
                val apk = File(dir, apkName(latest.versionCode))
                if (apk.isFile && apk.length() == latest.fileSize &&
                    md5(apk).equals(latest.md5, ignoreCase = true) &&
                    archiveMatches(context, apk, latest.versionCode)
                ) {
                    cleanupDownloads(dir, keep = apk)
                    _state.value = State.Downloaded(latest.versionCode, latest.versionName)
                    return
                }
                if (apk.exists()) apk.delete()
                try {
                    download(context, latest)
                } catch (e: GardenException) {
                    Log.e(TAG, "garden download failed (${e.failure}): ${e.message}", e)
                    _state.value = State.Failed(e.failure)
                } catch (t: IOException) {
                    Log.e(TAG, "garden download failed", t)
                    _state.value = State.Failed(Failure.DOWNLOAD)
                }
            }
        }
    }

    private fun refreshNow(context: Context) {
        if (_state.value is State.Downloading) return
        val installed = try {
            installedInfo(context)
        } catch (t: Throwable) {
            Log.e(TAG, "installed package lookup failed", t)
            _state.value = State.Failed(Failure.STORAGE)
            return
        }
        val downloaded = try {
            downloadedFile(context)
        } catch (t: Throwable) {
            Log.e(TAG, "downloaded apk lookup failed", t)
            _state.value = State.Failed(Failure.STORAGE)
            return
        }
        when {
            downloaded != null && (installed == null || downloaded.versionCode.toLong() > installed.first) ->
                _state.value = State.Downloaded(downloaded.versionCode, downloaded.versionName)
            installed != null ->
                _state.value = State.Installed(installed.first, installed.second)
            _state.value is State.Installed || _state.value is State.Downloaded ->
                _state.value = State.Idle
        }
    }

    private fun fetchLatest(): LatestResult {
        val connection = openConnection(latestUrl(), rangeFrom = 0L)
        try {
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return LatestResult.NotPublished
            if (code !in 200..299) return LatestResult.Error("HTTP $code")
            val body = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            val root = try {
                JSONObject(body)
            } catch (e: Exception) {
                return LatestResult.Error("invalid JSON: ${e.message}")
            }
            if (root.optInt("code", -1) != 200) {
                return LatestResult.Error("api code ${root.optInt("code", -1)}")
            }
            val data = root.optJSONObject("data") ?: return LatestResult.Invalid
            val versionCode = data.optInt("versionCode", 0)
            val versionName = data.optString("version")
            val url = data.optString("publicDownloadUrl")
            val fileSize = data.optLong("fileSize", 0L)
            val md5 = data.optString("fileMd5")
            val valid = versionCode > 0 &&
                versionName.isNotBlank() &&
                (url.startsWith("https://") || url.startsWith("http://")) &&
                fileSize > 0L &&
                MD5_PATTERN.matches(md5)
            if (!valid) {
                return LatestResult.Invalid
            }
            return LatestResult.Found(
                Latest(
                    versionCode = versionCode,
                    versionName = versionName,
                    url = url,
                    fileSize = fileSize,
                    md5 = md5.lowercase(),
                ),
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun download(context: Context, latest: Latest) {
        val dir = gardenDir(context)
        val apk = File(dir, apkName(latest.versionCode))
        val part = File(dir, partName(latest.versionCode))
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val resumeMatches = prefs.getInt(KEY_VERSION, -1) == latest.versionCode &&
            prefs.getString(KEY_MD5, null) == latest.md5
        if (!resumeMatches) {
            if (part.exists() && !part.delete()) {
                throw GardenException(Failure.STORAGE, "cannot delete stale partial file")
            }
            prefs.edit().putInt(KEY_VERSION, latest.versionCode).putString(KEY_MD5, latest.md5).commit()
        }
        if (part.isFile && part.length() > latest.fileSize) {
            if (!part.delete()) throw GardenException(Failure.STORAGE, "cannot reset oversized partial file")
        }
        _state.value = State.Downloading(latest.versionCode, part.length(), latest.fileSize)
        while (part.length() < latest.fileSize) {
            val before = part.length()
            val restart = fetchIntoPart(latest, part, before)
            if (restart) continue
            if (part.length() <= before) {
                throw GardenException(Failure.DOWNLOAD, "download made no progress at $before bytes")
            }
        }
        if (part.length() != latest.fileSize) {
            part.delete()
            throw GardenException(Failure.VERIFY, "size ${part.length()} != ${latest.fileSize}")
        }
        if (!md5(part).equals(latest.md5, ignoreCase = true)) {
            part.delete()
            throw GardenException(Failure.VERIFY, "md5 mismatch")
        }
        if (!archiveMatches(context, part, latest.versionCode)) {
            part.delete()
            throw GardenException(Failure.VERIFY, "downloaded archive is not $GARDEN_PACKAGE v${latest.versionCode}")
        }
        if (apk.exists() && !apk.delete()) {
            throw GardenException(Failure.STORAGE, "cannot replace old apk")
        }
        if (!part.renameTo(apk)) {
            throw GardenException(Failure.STORAGE, "cannot rename partial file")
        }
        cleanupDownloads(dir, keep = apk)
        _state.value = State.Downloaded(latest.versionCode, latest.versionName)
    }

    /** Returns true when the server asked us to restart from byte 0 (HTTP 416). */
    private fun fetchIntoPart(latest: Latest, part: File, offset: Long): Boolean {
        val connection = openConnection(latest.url, rangeFrom = offset)
        try {
            val code = connection.responseCode
            if (code == HTTP_RANGE_NOT_SATISFIABLE) {
                if (!part.delete()) throw GardenException(Failure.STORAGE, "cannot reset range-rejected file")
                return true
            }
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw GardenException(Failure.DOWNLOAD, "HTTP $code")
            }
            val append = if (code == HttpURLConnection.HTTP_PARTIAL) {
                val contentRange = connection.getHeaderField("Content-Range")
                if (contentRange != null && !contentRange.startsWith("bytes $offset-")) {
                    throw GardenException(Failure.DOWNLOAD, "unexpected Content-Range $contentRange")
                }
                true
            } else {
                if (offset > 0L) Log.i(TAG, "server ignored Range; restarting from 0")
                false
            }
            connection.inputStream.use { input ->
                FileOutputStream(part, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var written = if (append) offset else 0L
                    var lastProgressAt = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (written > latest.fileSize) {
                            throw GardenException(Failure.VERIFY, "download exceeded expected size")
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastProgressAt >= PROGRESS_INTERVAL_MS) {
                            lastProgressAt = now
                            _state.value = State.Downloading(latest.versionCode, written, latest.fileSize)
                        }
                    }
                }
            }
            _state.value = State.Downloading(latest.versionCode, part.length(), latest.fileSize)
            return false
        } finally {
            connection.disconnect()
        }
    }

    /** GET with manual redirects so a 307/308 keeps the Range header. */
    private fun openConnection(urlString: String, rangeFrom: Long): HttpURLConnection {
        var url = URL(urlString)
        repeat(REDIRECT_LIMIT + 1) { hop ->
            val connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("User-Agent", "PlanYourTVPhone/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept-Encoding", "identity")
                if (rangeFrom > 0L) setRequestProperty("Range", "bytes=$rangeFrom-")
            }
            val code = connection.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) throw IOException("redirect without Location")
                if (hop == REDIRECT_LIMIT) throw IOException("too many redirects")
                url = URL(url, location)
                return@repeat
            }
            return connection
        }
        throw IOException("too many redirects")
    }

    private fun installedInfo(context: Context): Pair<Long, String>? {
        val manager = context.packageManager
        val info = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.getPackageInfo(GARDEN_PACKAGE, android.content.pm.PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                manager.getPackageInfo(GARDEN_PACKAGE, 0)
            }
        } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
            return null
        }
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        return code to (info.versionName?.takeIf { it.isNotBlank() } ?: code.toString())
    }

    @Suppress("DEPRECATION")
    private fun archiveInfo(context: Context, file: File): Archive? {
        val info = context.packageManager.getPackageArchiveInfo(file.path, 0) ?: return null
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
        return Archive(
            packageName = info.packageName.orEmpty(),
            versionCode = code,
            versionName = info.versionName.orEmpty(),
        )
    }

    private fun archiveMatches(context: Context, file: File, versionCode: Int): Boolean {
        val archive = try {
            archiveInfo(context, file)
        } catch (t: Throwable) {
            Log.e(TAG, "cannot read package archive ${file.name}", t)
            return false
        } ?: return false
        return archive.packageName == GARDEN_PACKAGE && archive.versionCode == versionCode.toLong()
    }

    private fun downloadedFile(context: Context): DownloadedFile? {
        val dir = gardenDir(context)
        val files = dir.listFiles { file ->
            file.isFile && file.name.startsWith("garden-") && file.name.endsWith(".apk")
        } ?: return null
        var best: DownloadedFile? = null
        for (file in files) {
            val versionCode = file.name.removePrefix("garden-").removeSuffix(".apk").toIntOrNull()
                ?: continue
            val archive = archiveInfo(context, file)
            if (archive == null || archive.packageName != GARDEN_PACKAGE ||
                archive.versionCode != versionCode.toLong()
            ) {
                Log.e(TAG, "deleting invalid downloaded apk ${file.name}")
                file.delete()
                continue
            }
            if (best == null || versionCode > best.versionCode) {
                best = DownloadedFile(
                    file,
                    versionCode,
                    archive.versionName.ifBlank { versionCode.toString() },
                )
            }
        }
        return best
    }

    private fun cleanupDownloads(dir: File, keep: File) {
        dir.listFiles()?.forEach { file ->
            if (file != keep && !file.delete()) {
                Log.w(TAG, "cannot delete stale garden file ${file.name}")
            }
        }
    }

    private fun gardenDir(context: Context): File {
        val dir = File(context.filesDir, "garden-apk")
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw GardenException(Failure.STORAGE, "cannot create ${dir.path}")
        }
        return dir
    }

    private fun apkName(versionCode: Int): String = "garden-$versionCode.apk"

    private fun partName(versionCode: Int): String = "garden-$versionCode.part"

    private fun latestUrl(): String {
        val raw = BuildConfig.TV_API_BASE.trimEnd('/')
        val base = if (raw.endsWith("/api/v1")) raw else "$raw/api/v1"
        return "$base/garden-apk/latest?platform=android"
    }

    private fun md5(file: File): String {
        val digest = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}