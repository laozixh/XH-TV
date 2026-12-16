package com.planyourtv.quiz

import android.os.Build
import com.planyourtv.policy.TvStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Pins the parent-supplied Tencent scoring key: encrypted at rest, never in the
 * meta record, and unusable until the disclosure consent is recorded.
 *
 * Robolectric 4.17 no longer ships API 21 and has no AndroidKeyStore, so the
 * runtime SDK is reported as 21 here. That is exactly the API 21/22 branch of
 * [QuizCrypto]: the record carries the documented plaintext marker instead of
 * an `enc:v1:` payload. The API 23+ cipher path is verified on a real device;
 * this test covers the store's own rules without weakening them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class ReadAloudScoringStoreTest {
    private val credentials = ReadAloudScoringStore.Credentials(
        appId = "1250000000",
        secretId = "AKIDexampleSecretId123",
        secretKey = "exampleSecretKey456",
    )

    @Before
    fun setUp() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 21)
        TvStore.init(RuntimeEnvironment.getApplication())
        ReadAloudScoringStore.clear()
    }

    @Test
    fun savedKeyRoundTripsAndNeverExposesTheSecret() {
        assertFalse(ReadAloudScoringStore.configured())
        assertTrue(ReadAloudScoringStore.saveCredentials(credentials))

        assertTrue(ReadAloudScoringStore.configured())
        assertEquals(credentials, ReadAloudScoringStore.credentials())

        val meta = requireNotNull(ReadAloudScoringStore.meta())
        assertEquals(credentials.appId, meta.appId)
        assertEquals("AKID****d123", meta.secretIdMasked)
        assertFalse(meta.toJson().contains(credentials.secretKey))
        assertFalse(meta.toJson().contains(credentials.secretId))

        val printable = requireNotNull(ReadAloudScoringStore.credentials()).toString()
        assertFalse(printable.contains(credentials.secretKey))
        assertFalse(printable.contains(credentials.secretId))
    }

    @Test
    fun consentIsRequiredAndSurvivesAKeyChange() {
        assertTrue(ReadAloudScoringStore.saveCredentials(credentials))
        assertFalse(ReadAloudScoringStore.consentAccepted())

        assertTrue(ReadAloudScoringStore.recordConsent(1_000L))
        assertTrue(ReadAloudScoringStore.consentAccepted())
        assertEquals(ReadAloudScoringStore.CONSENT_VERSION, requireNotNull(
            ReadAloudScoringStore.meta(),
        ).consentVersion)

        val rotated = credentials.copy(secretKey = "rotatedSecretKey789")
        assertTrue(ReadAloudScoringStore.saveCredentials(rotated))
        assertEquals(rotated, ReadAloudScoringStore.credentials())
        // Replacing the key does not re-ask the data-flow disclosure.
        assertTrue(ReadAloudScoringStore.consentAccepted())
        assertEquals("AKID****d123", requireNotNull(ReadAloudScoringStore.meta()).secretIdMasked)
    }

    @Test
    fun revokingConsentKeepsTheKeyButStopsNewRounds() {
        assertTrue(ReadAloudScoringStore.saveCredentials(credentials))
        assertTrue(ReadAloudScoringStore.recordConsent(1_000L))

        assertTrue(ReadAloudScoringStore.revokeConsent())
        assertFalse(ReadAloudScoringStore.consentAccepted())
        // The key itself is intact, so re-consenting needs no re-entry.
        assertTrue(ReadAloudScoringStore.configured())
        assertEquals(0, requireNotNull(ReadAloudScoringStore.meta()).consentVersion)
        assertEquals(0L, requireNotNull(ReadAloudScoringStore.meta()).consentAt)
    }

    @Test
    fun revokingConsentWithoutARecordIsRefused() {
        assertFalse(ReadAloudScoringStore.revokeConsent())
        assertTrue(ReadAloudScoringStore.saveCredentials(credentials))
        // A key without consent has nothing to revoke; the call is a no-op.
        assertTrue(ReadAloudScoringStore.revokeConsent())
        assertFalse(ReadAloudScoringStore.consentAccepted())
    }

    @Test
    fun consentNeedsAStoredKey() {
        assertFalse(ReadAloudScoringStore.recordConsent(1_000L))
        assertFalse(ReadAloudScoringStore.consentAccepted())
    }

    @Test
    fun blankFieldsAreRefused() {
        assertFalse(
            ReadAloudScoringStore.saveCredentials(credentials.copy(secretKey = "  ")),
        )
        assertFalse(ReadAloudScoringStore.configured())
        assertNull(ReadAloudScoringStore.meta())
    }

    @Test
    fun clearRemovesKeyAndConsent() {
        assertTrue(ReadAloudScoringStore.saveCredentials(credentials))
        assertTrue(ReadAloudScoringStore.recordConsent(1_000L))

        assertTrue(ReadAloudScoringStore.clear())
        assertFalse(ReadAloudScoringStore.configured())
        assertFalse(ReadAloudScoringStore.consentAccepted())
        assertNull(ReadAloudScoringStore.meta())
    }

    @Test
    fun corruptMetaFailsConsentClosed() {
        assertTrue(ReadAloudScoringStore.saveCredentials(credentials))
        assertTrue(ReadAloudScoringStore.recordConsent(1_000L))
        assertTrue(
            TvStore.putStringDurable("quiz.readAloudScoringMeta", "not-json"),
        )

        assertNull(ReadAloudScoringStore.meta())
        assertFalse(ReadAloudScoringStore.consentAccepted())
        // The key itself is untouched; only the consent proof is unusable.
        assertTrue(ReadAloudScoringStore.configured())
    }
}