package com.planyourtv.quiz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Base64

/**
 * Pins the Tencent SOE-N wire contract without a network: the signed query is
 * byte-for-byte stable, the lenient result strings are parsed, a negative
 * "not evaluated" score never becomes a wrong answer, and every documented
 * error code lands in one classified failure.
 *
 * The expected signature was computed independently with Python's hmac/hashlib
 * from the same documented algorithm, so this is a cross-check rather than the
 * Kotlin implementation grading itself.
 */
@RunWith(RobolectricTestRunner::class)
class TencentSoeProtocolTest {
    private val appId = "1250000000"
    private val secretId = "AKIDexampleSecretId123"
    private val secretKey = "exampleSecretKey456"
    private val voiceId = "0123abcd-0000-4000-8000-000000000000"
    private val timestampSec = 1_760_000_000L
    private val nonce = 123_456_789L
    private val expectedSignature = "YpXcNo583j+YHGbleNbVqLkatg0="

    private fun params(refText: String = "apple"): TencentSoeProtocol.Params =
        TencentSoeProtocol.params(
            appId = appId,
            secretId = secretId,
            refText = refText,
            voiceId = voiceId,
            timestampSec = timestampSec,
            nonce = nonce,
        )

    @Test
    fun theCanonicalQueryIsSortedAndCarriesEveryRecordingParameter() {
        assertEquals(
            "eval_mode=0&expired=1760003600&nonce=123456789&rec_mode=1" +
                "&ref_text=apple&score_coeff=1.0&secretid=AKIDexampleSecretId123" +
                "&sentence_info_enabled=1&server_engine_type=16k_en&text_mode=0" +
                "&timestamp=1760000000&voice_format=1&voice_id=$voiceId",
            params().canonicalQuery(),
        )
    }

    @Test
    fun theSignatureMatchesTheIndependentVector() {
        assertEquals(
            expectedSignature,
            TencentSoeProtocol.signature(secretKey, appId, params()),
        )
    }

    @Test
    fun theSignedUrlEncodesTheSignatureAndKeepsTheSecretIdInTheQuery() {
        val url = TencentSoeProtocol.signedUrl(secretKey, appId, params())

        assertTrue(url.startsWith("wss://soe.cloud.tencent.com/soe/api/$appId?"))
        assertTrue(url.contains("secretid=AKIDexampleSecretId123"))
        assertTrue(
            url.endsWith(
                "&signature=YpXcNo583j%2BYHGbleNbVqLkatg0%3D",
            ),
        )
        // A raw + or = in the signature breaks the SOE auth intermittently.
        assertFalse(url.contains(expectedSignature))
    }

    @Test
    fun percentEncodingCoversSpacesAndSignatureCharacters() {
        assertEquals("a%20b%2Bc%3Dd%2Fe", TencentSoeProtocol.percentEncode("a b+c=d/e"))
    }

    @Test
    fun aPhraseUsesSentenceModeAndATrimmedReferenceText() {
        val phrase = params("  good morning  ")

        assertEquals("1", phrase.values["eval_mode"])
        assertEquals("good morning", phrase.values["ref_text"])
        assertEquals(0, TencentSoeProtocol.engineFor("apple").evalMode)
        assertEquals(1, TencentSoeProtocol.engineFor("good morning").evalMode)
        assertEquals("16k_en", TencentSoeProtocol.engineFor("apple").engineType)
    }

    @Test
    fun aHandshakeFrameCarriesNoResultAndIsNotFinal() {
        val message = requireNotNull(
            TencentSoeProtocol.parseMessage(
                """{"code":0,"message":"success","voice_id":"v-1"}""",
            ),
        )

        assertEquals(0, message.code)
        assertFalse(message.final)
        assertNull(message.result)
    }

    @Test
    fun theFinalFrameCarriesTheLenientResultString() {
        val message = requireNotNull(
            TencentSoeProtocol.parseMessage(
                """{"code":0,"message":"success","voice_id":"v-1","final":1,""" +
                    """"result":"{SuggestedScore:92.4 PronAccuracy:93 PronFluency:90 """ +
                    """PronCompletion:100}"}""",
            ),
        )

        assertTrue(message.final)
        val result = requireNotNull(message.result)
        assertTrue(result.isUsable())
        assertEquals(92, result.roundedScore())
        assertEquals(93.0, requireNotNull(result.accuracy), 0.001)
        assertEquals(90.0, requireNotNull(result.fluency), 0.001)
        assertEquals(100.0, requireNotNull(result.completion), 0.001)
    }

    @Test
    fun aJsonObjectResultIsParsedToo() {
        val result = requireNotNull(
            TencentSoeProtocol.parseResult(
                """{"SuggestedScore":85.6,"PronAccuracy":86,"PronFluency":85,"PronCompletion":86}""",
            ),
        )

        assertTrue(result.isUsable())
        assertEquals(86, result.roundedScore())
    }

    @Test
    fun aNegativeIntermediateScoreIsNeverAUsableResult() {
        val result = requireNotNull(
            TencentSoeProtocol.parseResult(
                "{SuggestedScore:-0.36 PronAccuracy:-1 PronFluency:-1 PronCompletion:0}",
            ),
        )

        assertFalse(result.isUsable())
        assertNull(TencentSoeProtocol.parseResult(""))
    }

    @Test
    fun aScoreOutsideZeroToHundredHasNoRoundedValue() {
        assertNull(requireNotNull(TencentSoeProtocol.parseResult("{SuggestedScore:130}")).roundedScore())
        assertNull(requireNotNull(TencentSoeProtocol.parseResult("{SuggestedScore:100.6}")).roundedScore())
        assertEquals(100, requireNotNull(TencentSoeProtocol.parseResult("{SuggestedScore:99.6}")).roundedScore())
    }

    @Test
    fun malformedFramesReturnNullInsteadOfThrowing() {
        assertNull(TencentSoeProtocol.parseMessage("not json"))
        assertNull(TencentSoeProtocol.parseMessage(""))
    }

    @Test
    fun everyErrorCodeLandsInAClassifiedFailure() {
        assertEquals(ScoreFailureKind.AUTH, TencentSoeProtocol.classifyError(4002))
        assertEquals(ScoreFailureKind.SERVICE_NOT_OPENED, TencentSoeProtocol.classifyError(4003))
        assertEquals(ScoreFailureKind.QUOTA, TencentSoeProtocol.classifyError(4004))
        assertEquals(ScoreFailureKind.QUOTA, TencentSoeProtocol.classifyError(4006))
        assertEquals(ScoreFailureKind.INVALID_AUDIO, TencentSoeProtocol.classifyError(4007))
        assertEquals(ScoreFailureKind.INVALID_AUDIO, TencentSoeProtocol.classifyError(4014))
        assertEquals(ScoreFailureKind.REF_TEXT_REJECTED, TencentSoeProtocol.classifyError(4102))
        assertEquals(ScoreFailureKind.NETWORK, TencentSoeProtocol.classifyError(4009))
        assertEquals(ScoreFailureKind.SERVER, TencentSoeProtocol.classifyError(5001))
        assertEquals(ScoreFailureKind.INVALID_RESPONSE, TencentSoeProtocol.classifyError(4010))
        // Unknown codes are service-side faults, never a wrong answer.
        assertEquals(ScoreFailureKind.SERVER, TencentSoeProtocol.classifyError(9999))
    }

    @Test
    fun onlyTransportAndServerFailuresAreRetryable() {
        assertTrue(TencentSoeProtocol.retryable(ScoreFailureKind.NETWORK))
        assertTrue(TencentSoeProtocol.retryable(ScoreFailureKind.TIMEOUT))
        assertTrue(TencentSoeProtocol.retryable(ScoreFailureKind.SERVER))
        assertFalse(TencentSoeProtocol.retryable(ScoreFailureKind.AUTH))
        assertFalse(TencentSoeProtocol.retryable(ScoreFailureKind.QUOTA))
        assertFalse(TencentSoeProtocol.retryable(ScoreFailureKind.INVALID_AUDIO))
        assertFalse(TencentSoeProtocol.retryable(ScoreFailureKind.REF_TEXT_REJECTED))
        assertFalse(TencentSoeProtocol.retryable(ScoreFailureKind.INVALID_RESPONSE))
    }

    @Test
    fun theApi21SafeBase64MatchesThePlatformEncoder() {
        val random = java.util.Random(7)
        for (size in 0..5) {
            val bytes = ByteArray(size).also { random.nextBytes(it) }
            assertEquals(
                "size $size",
                Base64.getEncoder().encodeToString(bytes),
                TencentSoeProtocol.base64(bytes),
            )
        }
    }
}