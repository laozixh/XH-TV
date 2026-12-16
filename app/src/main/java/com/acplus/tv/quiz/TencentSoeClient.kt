package com.acplus.tv.quiz

import android.util.Log
import com.planyourtv.quiz.ReadAloudScoreRequest
import com.planyourtv.quiz.ReadAloudScoreResult
import com.planyourtv.quiz.ReadAloudScorer
import com.planyourtv.quiz.ReadAloudScoringStore
import com.planyourtv.quiz.ScoreFailureKind
import com.planyourtv.quiz.TencentSoeProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Tencent SOE scoring over its new WebSocket API (product 1774).
 *
 * The project has no WebSocket dependency and the Aerial trunk forbids adding
 * third-party SDKs, so this is a small RFC 6455 client over a TLS socket: one
 * text handshake, one binary WAV frame (recording mode), one `{"type":"end"}`,
 * then text results until `final:1`.
 *
 * Secrets never enter a log or an exception message. The signed URL contains
 * the SecretId and the signature, so it is never logged either.
 */
class TencentSoeClient(
    private val credentials: () -> ReadAloudScoringStore.Credentials? = {
        ReadAloudScoringStore.credentials()
    },
) : ReadAloudScorer {
    override suspend fun score(request: ReadAloudScoreRequest): ReadAloudScoreResult =
        withContext(Dispatchers.IO) {
            val key = credentials()
                ?: return@withContext ReadAloudScoreResult.Failed(
                    ScoreFailureKind.NOT_CONFIGURED,
                    retryable = false,
                )
            val startedAt = System.currentTimeMillis()
            val outcome = runCatching {
                scoreOnce(key, request)
            }.getOrElse { error -> classifyTransport(error) }
            Log.i(
                TAG,
                "soe request=${request.requestId} elapsedMs=${System.currentTimeMillis() - startedAt}" +
                    " durationMs=${request.wav.size / 32} outcome=${describe(outcome)}",
            )
            outcome
        }

    private fun scoreOnce(
        key: ReadAloudScoringStore.Credentials,
        request: ReadAloudScoreRequest,
    ): ReadAloudScoreResult {
        val params = TencentSoeProtocol.params(
            appId = key.appId,
            secretId = key.secretId,
            refText = request.refText,
            voiceId = TencentSoeProtocol.newVoiceId(),
            timestampSec = System.currentTimeMillis() / 1000L,
            nonce = TencentSoeProtocol.newNonce(),
        )
        val requestTarget = TencentSoeProtocol.PATH_PREFIX + key.appId + "?" +
            params.encodedQuery() +
            "&signature=" + TencentSoeProtocol.percentEncode(
                TencentSoeProtocol.signature(key.secretKey, key.appId, params),
            )
        return WssSession(requestTarget).use { session ->
            try {
                session.connect()
                session.expectHandshake()
                session.sendBinary(request.wav)
                session.sendText("""{"type":"end"}""")
                session.readResult()
            } catch (error: Exception) {
                if (error !is ServiceException) {
                    // Transport failures were previously indistinguishable; the
                    // phase and exception type make the device-side cause visible.
                    // The request target (SecretId and signature) never appears here.
                    Log.w(
                        TAG,
                        "soe phase=${session.phase} failed: ${error.javaClass.name}: " +
                            "${error.message?.take(200)}",
                    )
                }
                throw error
            }
        }
    }

    private fun classifyTransport(error: Throwable): ReadAloudScoreResult.Failed = when (error) {
        is SocketTimeoutException -> ReadAloudScoreResult.Failed(
            ScoreFailureKind.TIMEOUT,
            retryable = true,
        )
        is SSLPeerUnverifiedException -> ReadAloudScoreResult.Failed(
            ScoreFailureKind.NETWORK,
            retryable = true,
        )
        is SSLException -> ReadAloudScoreResult.Failed(
            ScoreFailureKind.NETWORK,
            retryable = true,
        )
        is java.io.IOException -> ReadAloudScoreResult.Failed(
            ScoreFailureKind.NETWORK,
            retryable = true,
        )
        is ProtocolException -> ReadAloudScoreResult.Failed(
            ScoreFailureKind.INVALID_RESPONSE,
            retryable = true,
        )
        is ServiceException -> ReadAloudScoreResult.Failed(
            TencentSoeProtocol.classifyError(error.code),
            retryable = TencentSoeProtocol.retryable(TencentSoeProtocol.classifyError(error.code)),
        )
        else -> {
            Log.e(TAG, "unexpected SOE failure", error)
            ReadAloudScoreResult.Failed(ScoreFailureKind.INVALID_RESPONSE, retryable = true)
        }
    }

    private fun describe(result: ReadAloudScoreResult): String = when (result) {
        is ReadAloudScoreResult.Scored -> "scored=${result.score}"
        is ReadAloudScoreResult.Failed -> "failed=${result.kind}"
    }

    private class ServiceException(val code: Int) : Exception("SOE code $code")

    private class ProtocolException(message: String) : Exception(message)

    /** One complete WebSocket frame after reassembly of continuation frames. */
    private class Frame(val opcode: Int, val payload: ByteArray, val fin: Boolean)

    /**
     * One WSS connection. Closing is best effort and always releases the
     * socket; an already-closed peer is not an error after a final result.
     */
    private inner class WssSession(private val requestTarget: String) : AutoCloseable {
        private var socket: SSLSocket? = null
        private var input: BufferedInputStream? = null
        private var output: BufferedOutputStream? = null
        private val deadlineAt = System.nanoTime() + TOTAL_TIMEOUT_MS * 1_000_000L

        var phase = "init"
            private set

        fun connect() {
            phase = "tcpConnect"
            val ssl = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            socket = ssl
            ssl.connect(InetSocketAddress(TencentSoeProtocol.HOST, 443), CONNECT_TIMEOUT_MS)
            phase = "tlsHandshake"
            ssl.soTimeout = READ_TIMEOUT_MS
            ssl.startHandshake()
            phase = "hostnameVerify"
            if (!HttpsURLConnection.getDefaultHostnameVerifier()
                    .verify(TencentSoeProtocol.HOST, ssl.session)
            ) {
                throw SSLPeerUnverifiedException("SOE hostname verification failed")
            }
            input = BufferedInputStream(ssl.inputStream)
            output = BufferedOutputStream(ssl.outputStream)
            phase = "wsUpgrade"
            val wsKey = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val keyText = TencentSoeProtocol.base64(wsKey)
            val request = buildString {
                append("GET ").append(requestTarget).append(" HTTP/1.1\r\n")
                append("Host: ").append(TencentSoeProtocol.HOST).append("\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Key: ").append(keyText).append("\r\n")
                append("Sec-WebSocket-Version: 13\r\n")
                append("User-Agent: PlanYourTV\r\n")
                append("\r\n")
            }
            requireOutput().write(request.toByteArray(Charsets.US_ASCII))
            requireOutput().flush()
            var status: String? = null
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine() ?: throw EOFException("SOE handshake ended early")
                if (line.isEmpty()) break
                if (status == null) {
                    status = line
                } else {
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] =
                            line.substring(colon + 1).trim()
                    }
                }
            }
            val statusCode = status?.split(' ')?.getOrNull(1)
            if (statusCode != "101") {
                throw ProtocolException("SOE upgrade rejected: ${status ?: "no status"}")
            }
            val expected = TencentSoeProtocol.base64(
                MessageDigest.getInstance("SHA-1")
                    .digest((keyText + WS_GUID).toByteArray(Charsets.US_ASCII)),
            )
            if (headers["sec-websocket-accept"] != expected) {
                throw ProtocolException("SOE upgrade accept mismatch")
            }
        }

        /** The studio sends `{"code":0,...}` before any audio; non-zero aborts. */
        fun expectHandshake() {
            phase = "handshakeMessage"
            while (true) {
                checkDeadline()
                val frame = readFrame()
                when (frame.opcode) {
                    OP_PING -> sendFrame(OP_PONG, frame.payload)
                    OP_CLOSE -> throw ProtocolException("SOE closed during handshake")
                    OP_TEXT -> {
                        val message = TencentSoeProtocol.parseMessage(
                            frame.payload.toString(Charsets.UTF_8),
                        ) ?: throw ProtocolException("SOE handshake is not JSON")
                        if (message.code != 0) throw ServiceException(message.code)
                        return
                    }
                    else -> Unit
                }
            }
        }

        fun readResult(): ReadAloudScoreResult {
            phase = "readResult"
            var lastResult: TencentSoeProtocol.SoeResult? = null
            var lastRawResult: String? = null
            while (true) {
                checkDeadline()
                val frame = readFrame()
                when (frame.opcode) {
                    OP_PING -> sendFrame(OP_PONG, frame.payload)
                    OP_CLOSE -> {
                        Log.w(TAG, "SOE closed before a final result: ${closeDescription(frame.payload)}")
                        throw EOFException("SOE closed before a final result")
                    }
                    OP_TEXT -> {
                        val text = frame.payload.toString(Charsets.UTF_8)
                        val message = TencentSoeProtocol.parseMessage(text)
                            ?: throw ProtocolException("SOE result is not JSON")
                        if (message.code != 0) throw ServiceException(message.code)
                        message.result?.let {
                            lastResult = it
                            lastRawResult = message.rawResult
                        }
                        if (message.final) {
                            return scoreOf(lastResult, lastRawResult)
                        }
                    }
                    else -> Unit
                }
            }
        }

        private fun scoreOf(
            result: TencentSoeProtocol.SoeResult?,
            raw: String?,
        ): ReadAloudScoreResult {
            if (result == null) {
                Log.e(TAG, "SOE final message carried no result: ${raw ?: "none"}")
                return ReadAloudScoreResult.Failed(
                    ScoreFailureKind.INVALID_RESPONSE,
                    retryable = true,
                )
            }
            if (!result.isUsable()) {
                Log.w(TAG, "SOE reported no usable pronunciation: $raw")
                return ReadAloudScoreResult.Failed(
                    ScoreFailureKind.INVALID_AUDIO,
                    retryable = false,
                )
            }
            val score = result.roundedScore()
            if (score == null) {
                Log.e(TAG, "SOE score is out of range: $raw")
                return ReadAloudScoreResult.Failed(
                    ScoreFailureKind.INVALID_RESPONSE,
                    retryable = true,
                )
            }
            return ReadAloudScoreResult.Scored(
                score = score,
                accuracy = result.accuracy,
                fluency = result.fluency,
                completion = result.completion,
            )
        }

        fun sendBinary(payload: ByteArray) {
            phase = "sendAudio"
            sendFrame(OP_BINARY, payload)
        }

        fun sendText(text: String) {
            phase = "sendEnd"
            sendFrame(OP_TEXT, text.toByteArray(Charsets.UTF_8))
        }

        private fun sendFrame(opcode: Int, payload: ByteArray) {
            val out = requireOutput()
            out.write(0x80 or opcode)
            // RFC 6455: every client frame is masked, and the length byte's top
            // bit announces the 4-byte mask. Tencent closes the socket when the
            // mask bit is missing.
            when {
                payload.size <= 125 -> out.write(0x80 or payload.size)
                payload.size <= 0xFFFF -> {
                    out.write(0x80 or 126)
                    out.write((payload.size ushr 8) and 0xFF)
                    out.write(payload.size and 0xFF)
                }
                else -> {
                    out.write(0x80 or 127)
                    val length = payload.size.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        out.write(((length ushr shift) and 0xFF).toInt())
                    }
                }
            }
            val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
            out.write(mask)
            for (index in payload.indices) {
                out.write(payload[index].toInt() xor mask[index and 3].toInt())
            }
            out.flush()
        }

        private fun readFrame(): Frame {
            var opcode = 0
            var fin = false
            var payload = ByteArray(0)
            var first = true
            while (true) {
                val b0 = readByte()
                val b1 = readByte()
                fin = (b0 and 0x80) != 0
                val frameOpcode = b0 and 0x0F
                if (first) opcode = frameOpcode
                val masked = (b1 and 0x80) != 0
                var length = (b1 and 0x7F).toLong()
                if (length == 126L) {
                    length = ((readByte() shl 8) or readByte()).toLong()
                } else if (length == 127L) {
                    length = 0L
                    repeat(8) { length = (length shl 8) or readByte().toLong() }
                }
                if (length > MAX_FRAME_BYTES) {
                    throw ProtocolException("SOE frame too large: $length")
                }
                val mask = if (masked) ByteArray(4) { readByte().toByte() } else null
                val bytes = ByteArray(length.toInt())
                var read = 0
                while (read < bytes.size) {
                    val count = input?.read(bytes, read, bytes.size - read) ?: -1
                    if (count < 0) throw EOFException("SOE frame ended early")
                    read += count
                }
                if (mask != null) {
                    for (index in bytes.indices) {
                        bytes[index] = (bytes[index].toInt() xor mask[index and 3].toInt()).toByte()
                    }
                }
                payload += bytes
                if (first) {
                    // Control frames are never fragmented; data frames may be.
                    if (fin || frameOpcode >= 0x8) {
                        return Frame(opcode, payload, fin)
                    }
                    first = false
                } else if (fin) {
                    return Frame(opcode, payload, true)
                }
            }
        }

        private fun readByte(): Int {
            val value = input?.read() ?: -1
            if (value < 0) throw EOFException("SOE stream ended")
            return value
        }

        private fun readLine(): String? {
            val builder = StringBuilder()
            while (true) {
                val value = input?.read() ?: return null
                if (value < 0) return if (builder.isEmpty()) null else builder.toString()
                if (value == '\r'.code) {
                    val next = input?.read() ?: return builder.toString()
                    if (next == '\n'.code) return builder.toString()
                    builder.append('\r'.toChar()).append(next.toChar())
                } else {
                    builder.append(value.toChar())
                }
                if (builder.length > MAX_HEADER_LINE) {
                    throw ProtocolException("SOE header line too long")
                }
            }
        }

        private fun checkDeadline() {
            if (System.nanoTime() > deadlineAt) {
                throw SocketTimeoutException("SOE total deadline exceeded")
            }
        }

        override fun close() {
            val ssl = socket
            try {
                if (output != null) {
                    // A normal close is best effort: the socket is going away.
                    runCatching { sendFrame(OP_CLOSE, ByteArray(0)) }
                }
            } finally {
                runCatching { ssl?.close() }
            }
        }

        private fun closeDescription(payload: ByteArray): String {
            if (payload.size < 2) return "empty"
            val code = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
            val reason = if (payload.size > 2) {
                payload.copyOfRange(2, payload.size).toString(Charsets.UTF_8).take(200)
            } else {
                ""
            }
            return "code=$code reason=$reason"
        }

        private fun requireOutput(): BufferedOutputStream =
            output ?: throw ProtocolException("SOE socket is not connected")
    }

    companion object {
        private const val TAG = "TencentSoe"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val TOTAL_TIMEOUT_MS = 40_000L
        private const val MAX_FRAME_BYTES = 8L * 1024 * 1024
        private const val MAX_HEADER_LINE = 8 * 1024
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        private const val OP_CONTINUATION = 0x0
        private const val OP_TEXT = 0x1
        private const val OP_BINARY = 0x2
        private const val OP_CLOSE = 0x8
        private const val OP_PING = 0x9
        private const val OP_PONG = 0xA
    }
}