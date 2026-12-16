package com.planyourtv.web

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Pins the independent kids-wallpaper service's session lifecycle and request shape: a session
 * binds to one child at creation, slides for thirty minutes on use, and the oldest of at most
 * eight sessions is evicted. Every write must carry the page header, a JSON body and a
 * same-origin request; an unknown action or an expired session fails explicitly instead of
 * falling back to another subject or a default write.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class KidsWallAdminTest {
    private val minute = 60_000L
    private val host = FakeHost()
    private lateinit var context: Context
    private var now = 1_800_000_000_000L

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        now = 1_800_000_000_000L
        KidsWallAdmin.clock = { now }
        KidsWallAdmin.uninstall()
        KidsWallAdmin.install(host)
    }

    @After
    fun tearDown() {
        KidsWallAdmin.uninstall()
        KidsWallAdmin.clock = System::currentTimeMillis
    }

    @Test
    fun aSessionBindsToTheChildAndExpiresAfterThirtyIdleMinutes() {
        val created = KidsWallAdmin.createSession() as KidsWallAdmin.CreateResult.Ok
        assertEquals(16, created.sessionId.length)
        assertTrue(created.sessionId.matches(Regex("[abcdefghjkmnpqrstuvwxyz23456789]{16}")))
        assertEquals(30 * minute, created.expiresInMs)

        // The subject is frozen at creation: a TV user switch must not retarget an open page.
        host.subject = KidsWallSubject("usr_b", "Bob", false)
        val body = json(get(created.sessionId, "api/session"))
        assertEquals(200, status(get(created.sessionId, "api/session")))
        assertEquals("Alex", body.getJSONObject("session").getString("name"))
        assertEquals(false, body.getJSONObject("session").getBoolean("cloud"))

        // Exactly thirty idle minutes is still alive (and slides); one more millisecond is not.
        now += 30 * minute
        assertEquals(200, status(get(created.sessionId, "api/session")))
        now += 30 * minute + 1
        val expired = get(created.sessionId, "api/session")
        assertEquals(410, status(expired))
        assertEquals("SESSION_EXPIRED", json(expired).getString("error"))
    }

    @Test
    fun usingASessionSlidesItsExpiry() {
        val session = (KidsWallAdmin.createSession() as KidsWallAdmin.CreateResult.Ok).sessionId
        now += 20 * minute
        assertEquals(200, status(get(session, "api/session")))
        // Twenty-nine minutes after the last request, not after creation.
        now += 29 * minute
        assertEquals(200, status(get(session, "api/session")))
        now += 30 * minute + 1
        assertEquals(410, status(get(session, "api/session")))
    }

    @Test
    fun theNinthScanEvictsTheLeastRecentlyUsedSession() {
        val sessions = ArrayList<String>()
        repeat(8) {
            sessions += (KidsWallAdmin.createSession() as KidsWallAdmin.CreateResult.Ok).sessionId
            now += minute
        }
        // Touch the first session so the second becomes the least recently used.
        assertEquals(200, status(get(sessions[0], "api/session")))
        val ninth = (KidsWallAdmin.createSession() as KidsWallAdmin.CreateResult.Ok).sessionId

        assertEquals(410, status(get(sessions[1], "api/session")))
        assertEquals(200, status(get(sessions[0], "api/session")))
        assertEquals(200, status(get(ninth, "api/session")))
    }

    @Test
    fun openingThePageNeedsACurrentChild() {
        host.subject = null
        assertEquals(KidsWallAdmin.CreateResult.NoSubject, KidsWallAdmin.createSession())
        host.subject = KidsWallSubject("usr_a", "Alex", false)
        host.supported = false
        assertEquals(KidsWallAdmin.CreateResult.Unsupported, KidsWallAdmin.createSession())
        host.supported = true
        KidsWallAdmin.uninstall()
        assertEquals(KidsWallAdmin.CreateResult.Unsupported, KidsWallAdmin.createSession())
    }

    @Test
    fun theRenewalMintsASessionBoundToTheCurrentChild() {
        val response = renew()

        assertEquals(200, status(response))
        val body = json(response)
        assertTrue(body.getBoolean("ok"))
        assertEquals(false, body.getBoolean("reused"))
        assertEquals(30 * minute, body.getLong("expiresInMs"))
        val sessionId = body.getString("sessionId")
        assertEquals(16, sessionId.length)
        val session = json(get(sessionId, "api/session")).getJSONObject("session")
        assertEquals("Alex", session.getString("name"))
        assertEquals(false, session.getBoolean("cloud"))
    }

    @Test
    fun theRenewalReusesAndSlidesTheLiveSessionOfTheSameChild() {
        val original = (KidsWallAdmin.createSession() as KidsWallAdmin.CreateResult.Ok).sessionId
        now += 20 * minute

        val response = renew()
        assertEquals(200, status(response))
        val body = json(response)
        assertEquals(original, body.getString("sessionId"))
        assertTrue(body.getBoolean("reused"))
        assertEquals(30 * minute, body.getLong("expiresInMs"))
        // The renewal counts as use: the page is alive 29 minutes after it, not after the scan.
        now += 29 * minute
        assertEquals(200, status(get(original, "api/session")))
    }

    @Test
    fun theRenewalMintsANewSessionAfterTheChildChanges() {
        val alex = (KidsWallAdmin.createSession() as KidsWallAdmin.CreateResult.Ok).sessionId
        host.subject = KidsWallSubject("usr_b", "Bob", false)

        val body = json(renew())
        val bob = body.getString("sessionId")

        assertNotEquals(alex, bob)
        assertEquals(false, body.getBoolean("reused"))
        assertEquals(
            "Bob",
            json(get(bob, "api/session")).getJSONObject("session").getString("name"),
        )
        // The page the first child already has open keeps working and keeps its child.
        assertEquals(
            "Alex",
            json(get(alex, "api/session")).getJSONObject("session").getString("name"),
        )
    }

    @Test
    fun theRenewalReplacesAnExpiredSessionInsteadOfHandingItBack() {
        val stale = (KidsWallAdmin.createSession() as KidsWallAdmin.CreateResult.Ok).sessionId
        now += 31 * minute

        val body = json(renew())
        val fresh = body.getString("sessionId")

        assertNotEquals(stale, fresh)
        assertEquals(false, body.getBoolean("reused"))
        assertEquals(200, status(get(fresh, "api/session")))
        assertEquals(410, status(get(stale, "api/session")))
    }

    @Test
    fun theRenewalRequiresThePageHeaderAndPost() {
        val missing = postNewSession()
        assertEquals(403, status(missing))
        assertEquals("REQUEST_HEADER", json(missing).getString("error"))
        assertEquals(
            403,
            status(
                postNewSession(
                    extraHeaders = mapOf("x-kidswall" to "1", "origin" to "http://evil"),
                ),
            ),
        )

        val get = KidsWallAdmin.handle(
            context,
            FakeSession(Method.GET, "/kidswall/new", baseHeaders),
            "/kidswall/new",
        )
        assertEquals(404, status(get))
    }

    @Test
    fun theRenewalNeedsACurrentChild() {
        host.subject = null
        val noSubject = renew()
        assertEquals(409, status(noSubject))
        assertEquals("NO_SUBJECT", json(noSubject).getString("error"))

        host.subject = KidsWallSubject("usr_a", "Alex", false)
        host.supported = false
        assertEquals(404, status(renew()))
    }

    @Test
    fun theRenewalIsLimitedPerClientAndRecoversAfterTheWindow() {
        repeat(12) { assertEquals(200, status(renew())) }

        val limited = renew()
        assertEquals(429, status(limited))
        assertEquals("RATE_LIMITED", json(limited).getString("error"))
        // Another phone on the network is not affected by this client's burst.
        assertEquals(200, status(renew(client = "198.51.100.20")))

        now += minute + 1
        assertEquals(200, status(renew()))
    }

    @Test
    fun thePageRedirectsToItsSlashFormWithARelativeTarget() {
        val session = (KidsWallAdmin.createSession() as KidsWallAdmin.CreateResult.Ok).sessionId
        val response = KidsWallAdmin.handle(
            context,
            FakeSession(Method.GET, "/kidswall/$session", baseHeaders),
            "/kidswall/$session",
        )
        assertEquals(302, response!!.status.requestStatus)
        assertEquals("$session/", response.getHeader("location"))
    }

    @Test
    fun aWriteRequiresThePageHeaderJsonSameOriginAndAKnownAction() {
        val session = (KidsWallAdmin.createSession() as KidsWallAdmin.CreateResult.Ok).sessionId

        assertEquals(403, status(postAction(session, body = ACTION, headerValue = null)))
        assertEquals(
            415,
            status(
                postAction(
                    session,
                    body = ACTION,
                    extraHeaders = mapOf("content-type" to "text/plain"),
                ),
            ),
        )
        assertEquals(
            403,
            status(postAction(session, body = ACTION, extraHeaders = mapOf("origin" to "http://evil"))),
        )
        assertEquals(
            400,
            status(postAction(session, body = """{"action":"NOT_A_REAL_ACTION"}""")),
        )
        assertNull(host.lastAction)

        val accepted = postAction(session, body = ACTION)
        assertEquals(200, status(accepted))
        assertEquals(KidsWallAction.SAVE_WALLPAPER, host.lastAction)
        assertEquals("usr_a", host.lastSubject?.storageKey)
        // The response body is a one-shot stream: read it once for both assertions.
        val acceptedBody = json(accepted)
        assertTrue(acceptedBody.getBoolean("ok"))
        assertEquals("OK", acceptedBody.getString("code"))
        assertEquals("MEDIA_WALLPAPER_SAVED", acceptedBody.getString("messageKey"))
        assertTrue(acceptedBody.has("snapshot"))
    }

    @Test
    fun theSnapshotRewritesLocalPosterRoutesForThisPage() {
        host.snapshot = JSONObject()
            .put(
                "items",
                JSONArray().put(
                    JSONObject()
                        .put("id", "0123456789abcdef0123456789abcdef")
                        .put("posterUrl", "/api/parent/media/poster?id=0123456789abcdef0123456789abcdef"),
                ),
            )
        val session = (KidsWallAdmin.createSession() as KidsWallAdmin.CreateResult.Ok).sessionId
        val response = get(session, "api/snapshot")
        assertEquals(200, status(response))
        val poster = json(response)
            .getJSONObject("snapshot")
            .getJSONArray("items")
            .getJSONObject(0)
            .getString("posterUrl")
        assertEquals("api/poster?id=0123456789abcdef0123456789abcdef", poster)

        // Without a rewritten catalogue cover, an absolute remote URL is left untouched.
        host.snapshot = JSONObject().put(
            "items",
            JSONArray().put(JSONObject().put("id", "x").put("posterUrl", "https://media.example/x.jpg")),
        )
        val untouched = json(get(session, "api/snapshot"))
            .getJSONObject("snapshot")
            .getJSONArray("items")
            .getJSONObject(0)
            .getString("posterUrl")
        assertEquals("https://media.example/x.jpg", untouched)
    }

    @Test
    fun uploadsCheckTheDeclaredLengthBeforeReadingTheBody() {
        val session = (KidsWallAdmin.createSession() as KidsWallAdmin.CreateResult.Ok).sessionId
        val missing = KidsWallAdmin.handle(
            context,
            FakeSession(
                Method.POST,
                "/kidswall/$session/api/upload/media",
                baseHeaders + mapOf("x-kidswall" to "1"),
            ),
            "/kidswall/$session/api/upload/media",
        )
        assertEquals(411, missing!!.status.requestStatus)
        assertEquals("LENGTH_REQUIRED", json(missing).getString("error"))

        val tooLarge = KidsWallAdmin.handle(
            context,
            FakeSession(
                Method.POST,
                "/kidswall/$session/api/upload/audio",
                baseHeaders + mapOf("x-kidswall" to "1", "content-length" to "1000000"),
            ),
            "/kidswall/$session/api/upload/audio",
        )
        assertEquals(413, tooLarge!!.status.requestStatus)
        assertEquals("AUDIO_TOO_LARGE", json(tooLarge).getString("error"))
        assertEquals(0, host.receivedAudioBytes)
    }

    // ------------------------------------------------------------------ harness

    private val ACTION = """{"action":"SAVE_WALLPAPER","ids":[],"sound":false}"""

    private fun get(session: String, tail: String, headers: Map<String, String> = baseHeaders): Response? =
        KidsWallAdmin.handle(
            context,
            FakeSession(Method.GET, "/kidswall/$session/$tail", headers),
            "/kidswall/$session/$tail",
        )

    private fun renew(client: String = "198.51.100.15"): Response? =
        postNewSession(extraHeaders = mapOf("x-kidswall" to "1"), client = client)

    private fun postNewSession(
        headers: Map<String, String> = baseHeaders,
        extraHeaders: Map<String, String> = emptyMap(),
        client: String = "198.51.100.15",
    ): Response? {
        val path = "/kidswall/new"
        return KidsWallAdmin.handle(
            context,
            FakeSession(Method.POST, path, headers + extraHeaders, remoteIp = client),
            path,
        )
    }

    private fun postAction(
        session: String,
        body: String,
        headers: Map<String, String> = baseHeaders,
        extraHeaders: Map<String, String> = emptyMap(),
        headerValue: String? = "1",
    ): Response? {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val path = "/kidswall/$session/api/action"
        val requestHeaders = headers.toMutableMap()
        if (headerValue != null) requestHeaders["x-kidswall"] = headerValue
        requestHeaders["content-type"] = "application/json"
        requestHeaders["content-length"] = bytes.size.toString()
        requestHeaders["origin"] = "http://$HOST"
        requestHeaders.putAll(extraHeaders)
        return KidsWallAdmin.handle(
            context,
            FakeSession(Method.POST, path, requestHeaders, bytes),
            path,
        )
    }

    private fun status(response: Response?): Int {
        requireNotNull(response) { "no response" }
        return response.status.requestStatus
    }

    private fun json(response: Response?): JSONObject {
        requireNotNull(response) { "no response" }
        val text = response.data.bufferedReader().use { it.readText() }
        require(text.isNotEmpty()) { "empty body, status ${response.status.requestStatus}" }
        return JSONObject(text)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private class FakeSession(
        private val method: Method,
        private val path: String,
        private val headers: Map<String, String> = emptyMap(),
        private val body: ByteArray = ByteArray(0),
        private val remoteIp: String = "198.51.100.15",
    ) : IHTTPSession {
        override fun execute() = Unit

        override fun getCookies(): NanoHTTPD.CookieHandler = error("not used")

        override fun getHeaders(): MutableMap<String, String> = headers.toMutableMap()

        override fun getInputStream(): InputStream = ByteArrayInputStream(body)

        override fun getMethod(): Method = method

        override fun getParms(): MutableMap<String, String> = mutableMapOf()

        override fun getParameters(): MutableMap<String, List<String>> = mutableMapOf()

        override fun getQueryParameterString(): String = ""

        override fun getUri(): String = path

        override fun parseBody(files: MutableMap<String, String>) = error("not used")

        override fun getRemoteIpAddress(): String = remoteIp

        override fun getRemoteHostName(): String = remoteIp
    }

    private class FakeHost : KidsWallHost {
        var supported = true
        var subject: KidsWallSubject? = KidsWallSubject("usr_a", "Alex", false)
        var snapshot: JSONObject = JSONObject().put("items", JSONArray())
        var lastAction: KidsWallAction? = null
        var lastSubject: KidsWallSubject? = null
        var receivedAudioBytes = 0L

        override fun supported(): Boolean = supported

        override fun currentSubject(): KidsWallSubject? = subject

        override fun snapshot(
            context: Context,
            subject: KidsWallSubject,
            refreshCatalog: Boolean,
            refreshAudioCatalog: Boolean,
        ): JSONObject = snapshot

        override fun poster(context: Context, subject: KidsWallSubject, id: String): ByteArray? = null

        override fun playback(
            context: Context,
            subject: KidsWallSubject,
            id: String,
        ): LocalMediaPlayback? = null

        override fun audioPlayback(
            context: Context,
            subject: KidsWallSubject,
            id: String,
        ): LocalMediaPlayback? = null

        override fun mediaMaxRequestBytes(): Long = 1_000L

        override fun audioMaxBytes(): Long = 500L

        override fun receiveMedia(
            context: Context,
            input: InputStream,
            declaredLength: Long,
            name: String,
        ): RawMediaReceive = RawMediaReceive.Rejected("INTRO_VIDEO_BAD_FORMAT")

        override fun receiveAudio(
            context: Context,
            input: InputStream,
            declaredLength: Long,
            name: String,
        ): RawMediaReceive {
            receivedAudioBytes += declaredLength
            return RawMediaReceive.Rejected("AUDIO_BAD_FORMAT")
        }

        override fun action(
            context: Context,
            subject: KidsWallSubject,
            action: KidsWallAction,
            body: JSONObject,
        ): ParentCenterActions.Outcome {
            lastAction = action
            lastSubject = subject
            return ParentCenterActions.ok("MEDIA_WALLPAPER_SAVED")
        }

        override fun mediaImageOrigin(): String = ""
    }

    private companion object {
        const val HOST = "198.51.100.15:8790"
        val baseHeaders = mapOf("host" to HOST)
    }
}