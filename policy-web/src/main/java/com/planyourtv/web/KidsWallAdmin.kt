package com.planyourtv.web

import android.content.Context
import android.util.Log
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.security.SecureRandom

/**
 * The independent children-wallpaper web service.
 *
 * The TV's kids-mode control center shows one QR code; scanning it opens this page on a phone.
 * The page edits one child's wallpaper rotation, quiz-intro backdrop, sound switch and
 * background music in full, uploading media straight into the TV's local library. It is
 * deliberately separate from the parent center: no parent PIN, no editor lease, and no reading
 * of the parent center's `/api/parent/…` namespace. The only authentication is the phone page
 * token that already guards every address on this server plus the per-scan session id below.
 *
 * A session binds to one [KidsWallSubject] at creation time and keeps that binding until it
 * expires. If the TV switches user or mode while a phone is open, the page keeps editing the
 * child it was opened for; a second scan creates a second session. Sessions slide on use and
 * expire after [SESSION_TTL_MS]; at most [MAX_SESSIONS] are kept, oldest least-recently-used
 * evicted first.
 *
 * The whole HTTP surface lives here, shared by every shell; [KidsWallHost] supplies the media
 * library and the writes. File bytes stream through this object so an upload never becomes a
 * JSON/base64 body.
 */
object KidsWallAdmin {
    private const val TAG = "KidsWallAdmin"
    private const val ROOT = "/kidswall"
    private const val MAX_JSON_BYTES = 32 * 1024
    private const val SESSION_ID_LENGTH = 16
    private const val SESSION_TTL_MS = 30 * 60 * 1000L
    private const val MAX_SESSIONS = 8
    private const val ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
    private const val HEADER = "x-kidswall"
    private const val MEDIA_UPLOAD = "api/upload/media"
    private const val AUDIO_UPLOAD = "api/upload/audio"
    private const val NEW_SESSION = "new"
    private const val NEW_SESSION_LIMIT = 12
    private const val NEW_SESSION_WINDOW_MS = 60_000L
    private const val UNKNOWN_CLIENT = "unknown"

    /** Result of opening the page from the TV: the link to encode, or why there is none. */
    sealed class CreateResult {
        /**
         * [reused] is true when the shell's renewal call got the live session of the same
         * child back instead of a newly minted one; a scan from the TV always mints a new one.
         */
        data class Ok(
            val sessionId: String,
            val expiresInMs: Long,
            val reused: Boolean = false,
        ) : CreateResult()

        data object Unsupported : CreateResult()
        data object NoSubject : CreateResult()
    }

    private class Session(
        val id: String,
        val subject: KidsWallSubject,
        var lastSeenMs: Long,
    )

    private val sessions = LinkedHashMap<String, Session>()
    private val random = SecureRandom()

    @Volatile
    private var installedHost: KidsWallHost? = null

    /** Tests replace this to make sliding expiry deterministic. */
    internal var clock: () -> Long = System::currentTimeMillis

    fun install(host: KidsWallHost) {
        installedHost = host
    }

    fun uninstall() {
        installedHost = null
        synchronized(sessions) { sessions.clear() }
        synchronized(newRequests) { newRequests.clear() }
    }

    /**
     * Binds a new page session to the TV's current child. Called from the TV when it shows the
     * QR code; the session id is part of the URL, so the phone never learns the storage key
     * and cannot ask for another child.
     */
    fun createSession(): CreateResult {
        val host = installedHost ?: return CreateResult.Unsupported
        if (!host.supported()) return CreateResult.Unsupported
        val subject = host.currentSubject() ?: return CreateResult.NoSubject
        if (subject.storageKey.isBlank()) return CreateResult.NoSubject
        val session = synchronized(sessions) { createSessionLocked(subject) }
        return CreateResult.Ok(session.id, SESSION_TTL_MS)
    }

    /** Mints a session for [subject]; the caller holds the [sessions] monitor. */
    private fun createSessionLocked(subject: KidsWallSubject): Session {
        val now = clock()
        pruneLocked(now)
        while (sessions.size >= MAX_SESSIONS) {
            val oldest = sessions.entries
                .minByOrNull { it.value.lastSeenMs }
                ?.key
                ?: break
            sessions.remove(oldest)
            Log.i(TAG, "evicted least-recently-used kids wallpaper session")
        }
        val id = newIdLocked()
        return Session(id, subject, now).also { sessions[id] = it }
    }

    /**
     * Renews the page session of the TV's current child for the parent shell, which may come
     * back long after the scan whose address it saved. A live session for the same child is
     * reused and its sliding expiry refreshed, so a phone that was already open keeps working;
     * otherwise a new session is minted exactly as a scan from the TV would.
     *
     * The child is whichever one the TV has now, never an id sent by the phone: the renewal
     * cannot ask for another child's session. There is deliberately no PIN here, because the
     * token holder already has every right the page grants, and no endpoint to read a session
     * besides this one.
     */
    private fun newSession(host: KidsWallHost, request: IHTTPSession): Response {
        if (!requirePostHeader(request)) {
            return jsonError(Response.Status.FORBIDDEN, "REQUEST_HEADER")
        }
        if (!allowNewSession(request.remoteIpAddress)) {
            Log.i(TAG, "session renewal rate limited")
            return jsonError(Response.Status.TOO_MANY_REQUESTS, "RATE_LIMITED")
        }
        val subject = host.currentSubject()
        if (subject == null || subject.storageKey.isBlank()) {
            return jsonError(Response.Status.CONFLICT, "NO_SUBJECT")
        }
        val result = synchronized(sessions) {
            val now = clock()
            pruneLocked(now)
            val live = sessions.values
                .filter { it.subject.storageKey == subject.storageKey }
                .maxByOrNull { it.lastSeenMs }
            if (live != null) {
                live.lastSeenMs = now
                CreateResult.Ok(live.id, SESSION_TTL_MS, reused = true)
            } else {
                val created = createSessionLocked(subject)
                CreateResult.Ok(created.id, SESSION_TTL_MS)
            }
        }
        return json(
            Response.Status.OK,
            JSONObject()
                .put("ok", true)
                .put("sessionId", result.sessionId)
                .put("expiresInMs", result.expiresInMs)
                .put("reused", result.reused),
        )
    }

    /** Recent renewal times per client address; a bounded sliding window of one minute. */
    private val newRequests = HashMap<String, ArrayDeque<Long>>()

    private fun allowNewSession(client: String): Boolean = synchronized(newRequests) {
        val now = clock()
        val hits = newRequests.getOrPut(client.ifBlank { UNKNOWN_CLIENT }) { ArrayDeque() }
        while (hits.isNotEmpty() && now - hits.first() >= NEW_SESSION_WINDOW_MS) {
            hits.removeFirst()
        }
        if (hits.size >= NEW_SESSION_LIMIT) return@synchronized false
        hits.addLast(now)
        true
    }

    fun handle(context: Context, session: IHTTPSession, path: String): Response? {
        if (!path.startsWith("$ROOT/")) return null
        val rest = path.removePrefix("$ROOT/")
        val uploadMedia = rest.endsWith("/$MEDIA_UPLOAD") || rest == MEDIA_UPLOAD
        val uploadAudio = rest.endsWith("/$AUDIO_UPLOAD") || rest == AUDIO_UPLOAD
        return try {
            // NanoHTTPD keeps one session per keep-alive connection: a POST body nobody reads
            // corrupts the next request, so cache the JSON body before a route can return
            // early. The two upload routes read their own raw stream and must stay uncached.
            if (session.method == Method.POST && !uploadMedia && !uploadAudio) {
                requestJson.set(readJsonBody(session))
                requestJsonCached.set(true)
            }
            if (!sameOrigin(session)) return error(Response.Status.FORBIDDEN, "ORIGIN")
            val host = installedHost
            if (host == null || !host.supported()) {
                return error(Response.Status.NOT_FOUND, "NOT_FOUND")
            }
            // The page assets carry no TV data; serving them for any live address keeps a
            // cached tab working and lets an expired page render its own explanation.
            if (session.method == Method.GET && (rest == "app.js" || rest == "app.css")) {
                val name = if (rest == "app.js") "web/kidswall.js" else "web/kidswall.css"
                val type = if (rest == "app.js") "application/javascript; charset=utf-8"
                else "text/css; charset=utf-8"
                return asset(context, name, type)
            }
            // The parent shell renews an entry it saved from an earlier scan without the TV
            // showing a new QR code. The page token plus this header is the same trust the
            // page itself carries; the per-client limit below keeps a leaked address from
            // minting page sessions indefinitely. `new` must be answered before the session
            // id parsing, which would reject it as a malformed id.
            if (rest == NEW_SESSION) {
                if (session.method != Method.POST) {
                    return error(Response.Status.NOT_FOUND, "NOT_FOUND")
                }
                return newSession(host, session)
            }
            val slash = rest.indexOf('/')
            val sessionId = if (slash < 0) rest else rest.substring(0, slash)
            val tail = if (slash < 0) "" else rest.substring(slash + 1)
            if (!isSessionId(sessionId)) return error(Response.Status.NOT_FOUND, "NOT_FOUND")

            if (session.method == Method.GET && tail.isEmpty()) {
                // `/kidswall/<sid>` has no trailing slash, so a relative `../app.js` would
                // resolve one directory up. Redirect to the slash form; the relative Location
                // keeps the phone page token that the request URL already carries.
                if (!rest.endsWith("/")) return redirect("$sessionId/")
                return page(context)
            }
            val kid = touch(sessionId) ?: return jsonError(Response.Status.GONE, "SESSION_EXPIRED")
            return when {
                session.method == Method.GET && tail == "api/session" -> sessionJson(kid)
                session.method == Method.GET && tail == "api/snapshot" -> snapshot(context, host, kid)
                session.method == Method.GET && tail == "api/poster" ->
                    poster(context, host, kid, session)
                session.method == Method.GET && tail == "api/media" ->
                    stream(context, host, kid, session, audio = false)
                session.method == Method.GET && tail == "api/audio" ->
                    stream(context, host, kid, session, audio = true)
                // The reused audio player builds the parent-center route relative to this
                // page when it trades its placeholder ticket; serve the same local stream
                // under this session instead of leaving that path outside the router.
                session.method == Method.GET && tail == "api/parent/media/audio/file" ->
                    stream(context, host, kid, session, audio = true)
                // The reused wallpaper page draws its default thumbnail with a bare relative
                // <img> source; serve the same bundled JPEG under this session's folder.
                session.method == Method.GET && tail == "parent-kids-default.jpg" ->
                    bytes(
                        Response.Status.OK,
                        "image/jpeg",
                        context.assets.open("web/parent-kids-default.jpg")
                            .use { it.readBytes() },
                    )
                // The dictation card's bundled theme and whole-song preview use the same
                // bare relative sources as the default thumbnail.
                session.method == Method.GET && tail == "dictation-theme.png" ->
                    bytes(
                        Response.Status.OK,
                        "image/png",
                        context.assets.open("web/dictation-theme.png")
                            .use { it.readBytes() },
                    )
                session.method == Method.GET && tail == "dictation-preview.mp3" ->
                    bytes(
                        Response.Status.OK,
                        "audio/mpeg",
                        context.assets.open("dictation-song/preview.mp3")
                            .use { it.readBytes() },
                    )
                session.method == Method.POST && tail == "api/action" ->
                    action(context, host, kid, session)
                session.method == Method.POST && tail == MEDIA_UPLOAD ->
                    uploadMedia(context, host, kid, session)
                session.method == Method.POST && tail == AUDIO_UPLOAD ->
                    uploadAudio(context, host, kid, session)
                else -> error(Response.Status.NOT_FOUND, "NOT_FOUND")
            }
        } catch (error: Throwable) {
            Log.w(TAG, "kids wallpaper request failed: ${error.javaClass.simpleName}")
            this.error(Response.Status.INTERNAL_ERROR, "INTERNAL")
        } finally {
            requestJson.remove()
            requestJsonCached.remove()
        }
    }

    // ------------------------------------------------------------------ session state

    private fun pruneLocked(now: Long) {
        val iterator = sessions.values.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().lastSeenMs > SESSION_TTL_MS) iterator.remove()
        }
    }

    private fun touch(id: String): Session? = synchronized(sessions) {
        val now = clock()
        val session = sessions[id] ?: return@synchronized null
        if (now - session.lastSeenMs > SESSION_TTL_MS) {
            sessions.remove(id)
            return@synchronized null
        }
        session.lastSeenMs = now
        session
    }

    /** A completed long upload counts as activity and restarts the session's sliding window. */
    private fun keepAlive(session: Session) = synchronized(sessions) {
        session.lastSeenMs = clock()
        sessions[session.id] = session
    }

    private fun newIdLocked(): String {
        while (true) {
            val builder = StringBuilder(SESSION_ID_LENGTH)
            repeat(SESSION_ID_LENGTH) {
                builder.append(ALPHABET[random.nextInt(ALPHABET.length)])
            }
            val id = builder.toString()
            if (!sessions.containsKey(id)) return id
        }
    }

    private fun isSessionId(value: String): Boolean =
        value.length == SESSION_ID_LENGTH && value.all { it in ALPHABET }

    private fun remainingMs(session: Session): Long =
        (SESSION_TTL_MS - (clock() - session.lastSeenMs)).coerceAtLeast(0L)

    // ------------------------------------------------------------------ read routes

    private fun sessionJson(session: Session): Response = json(
        Response.Status.OK,
        JSONObject()
            .put("ok", true)
            .put("session", sessionPayload(session)),
    )

    private fun sessionPayload(session: Session): JSONObject = JSONObject()
        .put("name", session.subject.name)
        .put("cloud", session.subject.cloud)
        .put("expiresInMs", remainingMs(session))
        // The reused parent-center page draws phone wallpapers in portrait; that page reads
        // the shell kind from the snapshot it renders, so hand it over with the session.
        .put("deviceKind", WebHostHolder.installedOrNull()?.deviceKind().orEmpty())

    private fun snapshot(context: Context, host: KidsWallHost, session: Session): Response = json(
        Response.Status.OK,
        JSONObject()
            .put("ok", true)
            .put("session", sessionPayload(session))
            // Opening the page refreshes the official catalogue; the shell throttles the
            // network call, and an offline TV simply answers from its cache.
            .put("snapshot", snapshotJson(context, host, session, refreshCatalog = true)),
    )

    private fun snapshotJson(
        context: Context,
        host: KidsWallHost,
        session: Session,
        refreshCatalog: Boolean,
    ): JSONObject {
        val snapshot = host.snapshot(context, session.subject, refreshCatalog)
        rewritePosterUrls(snapshot)
        return snapshot
    }

    /**
     * Local covers are advertised by the library as the parent center's absolute route. On this
     * page the same cover is one relative segment away, so a redirecting proxy or a changed
     * host cannot break it: `api/poster?id=…` resolves under `<token>/kidswall/<sid>/`.
     */
    private fun rewritePosterUrls(snapshot: JSONObject) {
        val items = snapshot.optJSONArray("items") ?: return
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            val poster = item.optString("posterUrl", "")
            if (!poster.startsWith("/api/parent/media/poster")) continue
            val query = poster.substringAfter('?', "")
            item.put("posterUrl", "api/poster" + if (query.isEmpty()) "" else "?$query")
        }
    }

    private fun poster(
        context: Context,
        host: KidsWallHost,
        session: Session,
        request: IHTTPSession,
    ): Response {
        val id = request.parameters["id"]?.firstOrNull().orEmpty()
        val poster = host.poster(context, session.subject, id)
            ?: return jsonError(Response.Status.NOT_FOUND, "MEDIA_NOT_FOUND")
        return bytes(Response.Status.OK, "image/jpeg", poster)
    }

    /**
     * Streams one local film or track with Range support. Only complete published files reach
     * this route; an official item that has not been downloaded has no local file and the page
     * previews it from the catalogue URL instead.
     */
    private fun stream(
        context: Context,
        host: KidsWallHost,
        session: Session,
        request: IHTTPSession,
        audio: Boolean,
    ): Response {
        val id = request.parameters["id"]?.firstOrNull().orEmpty()
        val playback = if (audio) {
            host.audioPlayback(context, session.subject, id)
        } else {
            host.playback(context, session.subject, id)
        } ?: return jsonError(
            Response.Status.NOT_FOUND,
            if (audio) "AUDIO_NOT_FOUND" else "MEDIA_NOT_FOUND",
        )
        return streamLocalFile(request, playback.file, playback.mime)
    }

    private fun streamLocalFile(
        request: IHTTPSession,
        file: java.io.File,
        mime: String,
    ): Response {
        val total = file.length()
        if (total <= 0L) return jsonError(Response.Status.NOT_FOUND, "MEDIA_NOT_FOUND")
        return when (val range = parseByteRange(request.headers["range"], total)) {
            ByteRange.Unsatisfiable -> bytes(
                Response.Status.RANGE_NOT_SATISFIABLE,
                mime,
                ByteArray(0),
            ).apply { addHeader("Content-Range", "bytes */$total") }
            is ByteRange.Partial -> {
                val input = FileInputStream(file).apply { channel.position(range.start) }
                NanoHTTPD.newFixedLengthResponse(
                    Response.Status.PARTIAL_CONTENT,
                    mime,
                    BoundedInputStream(input, range.length),
                    range.length,
                ).apply {
                    addHeader("Content-Range", "bytes ${range.start}-${range.endInclusive}/$total")
                    addHeader("Accept-Ranges", "bytes")
                }.let(::decorate)
            }
            ByteRange.Whole -> NanoHTTPD.newFixedLengthResponse(
                Response.Status.OK,
                mime,
                FileInputStream(file),
                total,
            ).apply {
                addHeader("Accept-Ranges", "bytes")
            }.let(::decorate)
        }
    }

    // ------------------------------------------------------------------ write routes

    private fun action(
        context: Context,
        host: KidsWallHost,
        session: Session,
        request: IHTTPSession,
    ): Response {
        if (!requirePostHeader(request)) {
            return jsonError(Response.Status.FORBIDDEN, "REQUEST_HEADER")
        }
        if (request.headers["content-type"]?.startsWith("application/json") != true) {
            return jsonError(Response.Status.UNSUPPORTED_MEDIA_TYPE, "CONTENT_TYPE")
        }
        val body = cachedJsonBody(request)
            ?: return jsonError(Response.Status.BAD_REQUEST, "INVALID_JSON")
        val action = KidsWallAction.fromWire(body.optString("action", "").trim())
            ?: return jsonError(Response.Status.BAD_REQUEST, "UNKNOWN_ACTION")
        val outcome = host.action(context, session.subject, action, body)
        val response = JSONObject()
        if (!outcome.ok) {
            response
                .put("ok", false)
                .put("error", outcome.code)
                .put("messageKey", outcome.messageKey)
            if (outcome.retryAfterSeconds > 0) {
                response.put("retryAfterSeconds", outcome.retryAfterSeconds)
            }
            runCatching {
                response.put("snapshot", snapshotJson(context, host, session, refreshCatalog = false))
            }
            return json(outcomeStatus(outcome.code), response)
        }
        response
            .put("ok", true)
            .put("code", outcome.code)
            .put("messageKey", outcome.messageKey)
        // A snapshot failure must not turn a successful write into a 500; the page simply
        // polls without an inline refresh and reports the save that did happen.
        runCatching {
            response.put("snapshot", snapshotJson(context, host, session, refreshCatalog = false))
        }.onFailure {
            Log.w(TAG, "action snapshot failed: ${it.javaClass.simpleName}")
        }
        return json(Response.Status.OK, response)
    }

    private fun uploadMedia(
        context: Context,
        host: KidsWallHost,
        session: Session,
        request: IHTTPSession,
    ): Response {
        if (!requirePostHeader(request)) {
            return jsonError(Response.Status.FORBIDDEN, "REQUEST_HEADER")
        }
        val declared = request.headers["content-length"]?.toLongOrNull()
            ?: return jsonError(Response.Status.LENGTH_REQUIRED, "LENGTH_REQUIRED")
        if (declared <= 0L) return jsonError(Response.Status.BAD_REQUEST, "MEDIA_INVALID")
        // Checked before any bytes are read: an oversized body never reaches the TV's storage.
        if (declared > host.mediaMaxRequestBytes()) {
            return jsonError(Response.Status.PAYLOAD_TOO_LARGE, "MEDIA_TOO_LARGE")
        }
        val name = request.parameters["name"]?.firstOrNull().orEmpty()
        val result = host.receiveMedia(context, request.inputStream, declared, name)
        // A multi-gigabyte film can outlast the sliding session window; the completed upload
        // itself is activity, so the page's next snapshot request must not find it expired.
        keepAlive(session)
        return when (result) {
            is RawMediaReceive.Ok -> {
                Log.i(TAG, "local media stored: ${result.kindWire}, $declared bytes")
                val body = JSONObject()
                    .put("ok", true)
                    .put("uploadedId", result.id)
                    .put("snapshot", snapshotJson(context, host, session, refreshCatalog = false))
                result.kindWire?.let { body.put("kind", it) }
                json(Response.Status.OK, body)
            }
            is RawMediaReceive.Rejected -> {
                Log.i(TAG, "local media rejected: ${result.code}")
                mediaError(result.code)
            }
        }
    }

    private fun uploadAudio(
        context: Context,
        host: KidsWallHost,
        session: Session,
        request: IHTTPSession,
    ): Response {
        if (!requirePostHeader(request)) {
            return jsonError(Response.Status.FORBIDDEN, "REQUEST_HEADER")
        }
        val declared = request.headers["content-length"]?.toLongOrNull()
            ?: return jsonError(Response.Status.LENGTH_REQUIRED, "LENGTH_REQUIRED")
        if (declared <= 0L) return jsonError(Response.Status.BAD_REQUEST, "AUDIO_INVALID")
        if (declared > host.audioMaxBytes()) {
            return jsonError(Response.Status.PAYLOAD_TOO_LARGE, "AUDIO_TOO_LARGE")
        }
        val name = request.parameters["name"]?.firstOrNull().orEmpty()
        return when (val result = host.receiveAudio(context, request.inputStream, declared, name)) {
            is RawMediaReceive.Ok -> {
                Log.i(TAG, "audio stored: $declared bytes")
                json(
                    Response.Status.OK,
                    JSONObject()
                        .put("ok", true)
                        .put("uploadedId", result.id)
                        .put("snapshot", snapshotJson(context, host, session, refreshCatalog = false)),
                )
            }
            is RawMediaReceive.Rejected -> {
                Log.i(TAG, "audio rejected: ${result.code}")
                audioError(result.code)
            }
        }
    }

    private fun mediaError(code: String): Response {
        val status = when (code) {
            "INTRO_VIDEO_TOO_LARGE", "INTRO_IMAGE_TOO_LARGE" -> Response.Status.PAYLOAD_TOO_LARGE
            "INTRO_VIDEO_NO_SPACE" -> Response.Status.SERVICE_UNAVAILABLE
            "INTRO_VIDEO_BAD_FORMAT", "INTRO_VIDEO_BAD_CODEC", "INTRO_VIDEO_HEVC",
            "INTRO_VIDEO_UNSUPPORTED_CODEC", "INTRO_VIDEO_BAD_RATIO", "INTRO_VIDEO_BAD_FPS",
            "INTRO_VIDEO_BAD_RESOLUTION", "INTRO_IMAGE_BAD_FORMAT", "INTRO_IMAGE_BAD_RATIO" ->
                Response.Status.UNSUPPORTED_MEDIA_TYPE
            else -> Response.Status.BAD_REQUEST
        }
        return jsonError(status, code)
    }

    private fun audioError(code: String): Response {
        val status = when (code) {
            "AUDIO_TOO_LARGE" -> Response.Status.PAYLOAD_TOO_LARGE
            "AUDIO_NO_SPACE" -> Response.Status.SERVICE_UNAVAILABLE
            "AUDIO_BAD_FORMAT", "AUDIO_UNSUPPORTED_CODEC", "AUDIO_BAD_DURATION" ->
                Response.Status.UNSUPPORTED_MEDIA_TYPE
            else -> Response.Status.BAD_REQUEST
        }
        return jsonError(status, code)
    }

    // ------------------------------------------------------------------ plumbing

    /**
     * NanoHTTPD keeps one [IHTTPSession] for the whole keep-alive connection, so every JSON
     * POST body is cached at the start of [handle]; a route that rejects the request early
     * must not leave the bytes to be parsed as the next request line.
     */
    private val requestJson = ThreadLocal<JSONObject?>()
    private val requestJsonCached = ThreadLocal<Boolean>()

    private fun cachedJsonBody(request: IHTTPSession): JSONObject? =
        if (requestJsonCached.get() == true) requestJson.get() else readJsonBody(request)

    private fun readJsonBody(request: IHTTPSession): JSONObject? {
        val declared = request.headers["content-length"]?.toLongOrNull() ?: return null
        if (declared <= 0L || declared > MAX_JSON_BYTES) return null
        return runCatching {
            val bytes = ByteArray(declared.toInt())
            var offset = 0
            while (offset < bytes.size) {
                val read = request.inputStream.read(bytes, offset, bytes.size - offset)
                if (read < 0) break
                offset += read
            }
            if (offset == 0) null else JSONObject(String(bytes, 0, offset, Charsets.UTF_8))
        }.getOrNull()
    }

    private fun requirePostHeader(request: IHTTPSession): Boolean =
        request.method == Method.POST && request.headers[HEADER] == "1"

    private fun sameOrigin(request: IHTTPSession): Boolean {
        val host = request.headers["host"] ?: return false
        val base = "http://$host"
        val origin = request.headers["origin"]
        val referer = request.headers["referer"]
        if (origin != null && origin != base) return false
        if (referer != null && !referer.startsWith("$base/")) return false
        return true
    }

    private fun page(context: Context): Response =
        NanoHTTPD.newFixedLengthResponse(
            Response.Status.OK,
            "text/html; charset=utf-8",
            context.assets.open("web/kidswall.html").bufferedReader().use { it.readText() },
        ).let(::decorate)

    private fun redirect(location: String): Response =
        // Found (302), not redirect (301): a browser must not cache the slash-form
        // redirect forever, because the session id in the path changes every scan.
        NanoHTTPD.newFixedLengthResponse(Response.Status.FOUND, "text/plain", "").apply {
            addHeader("Location", location)
        }.let(::decorate)

    private fun asset(context: Context, name: String, type: String): Response {
        val body = context.assets.open(name).bufferedReader().use { it.readText() }
        return decorate(NanoHTTPD.newFixedLengthResponse(Response.Status.OK, type, body))
    }

    private fun json(status: Response.Status, body: JSONObject): Response = decorate(
        NanoHTTPD.newFixedLengthResponse(
            status,
            "application/json; charset=utf-8",
            body.toString(),
        ),
    )

    private fun jsonError(status: Response.Status, code: String): Response = json(
        status,
        JSONObject()
            .put("ok", false)
            .put("error", code)
            .put("messageKey", code),
    )

    private fun error(status: Response.Status, code: String): Response = jsonError(status, code)

    private fun bytes(status: Response.Status, type: String, body: ByteArray): Response =
        decorate(
            NanoHTTPD.newFixedLengthResponse(
                status,
                type,
                ByteArrayInputStream(body),
                body.size.toLong(),
            ),
        )

    private fun decorate(response: Response): Response {
        response.addHeader("Cache-Control", "no-store")
        response.addHeader("X-Content-Type-Options", "nosniff")
        response.addHeader("Referrer-Policy", "no-referrer")
        response.addHeader(
            "Content-Security-Policy",
            "default-src 'self'; img-src 'self' data: blob:" +
                installedHost?.mediaImageOrigin().orEmpty() + "; " +
                "media-src 'self' blob:" + installedHost?.mediaImageOrigin().orEmpty() + "; " +
                "script-src 'self'; style-src 'self'; connect-src 'self'; " +
                "base-uri 'none'; frame-ancestors 'none'",
        )
        return response
    }

    private fun outcomeStatus(code: String): Response.Status = when (code) {
        "MEDIA_BUSY", "MEDIA_NOT_READY", "MEDIA_IN_USE", "MEDIA_SOUND_UNAVAILABLE",
        "MEDIA_SUBJECT_UNAVAILABLE", "AUDIO_SUBJECT_UNAVAILABLE",
        "DICTATION_SUBJECT_UNAVAILABLE" ->
            Response.Status.CONFLICT
        "MEDIA_NOT_FOUND", "AUDIO_NOT_FOUND" -> Response.Status.NOT_FOUND
        "MEDIA_NO_SPACE", "AUDIO_NO_SPACE", "CATALOG_UNAVAILABLE", "AUDIO_CATALOG_UNAVAILABLE" ->
            Response.Status.SERVICE_UNAVAILABLE
        "MEDIA_BAD_FORMAT", "AUDIO_BAD_FORMAT" -> Response.Status.UNSUPPORTED_MEDIA_TYPE
        "MEDIA_TOO_LARGE", "AUDIO_TOO_LARGE" -> Response.Status.PAYLOAD_TOO_LARGE
        "TIMEOUT" -> Response.Status.INTERNAL_ERROR
        else -> Response.Status.BAD_REQUEST
    }
}
