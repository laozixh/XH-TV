package com.planyourtv.quiz

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the local recording checks: the WAV header SOE expects, the word /
 * phrase minimums, and the rule that a too-short or silent clip is an invalid
 * recording rather than a wrong answer.
 */
class ReadAloudAudioTest {
    @Test
    fun durationUsesSixteenKhzMonoSixteenBitFrames() {
        assertEquals(250L, ReadAloudAudio.durationMs(pcm(ms = 250)))
        assertEquals(1_000L, ReadAloudAudio.durationMs(pcm(ms = 1_000)))
    }

    @Test
    fun phrasesNeedMoreAudioThanWords() {
        assertEquals(400L, ReadAloudAudio.minDurationMs("apple"))
        assertEquals(600L, ReadAloudAudio.minDurationMs("good morning"))
        assertTrue(ReadAloudAudio.isPhrase("good  morning"))
        assertTrue(!ReadAloudAudio.isPhrase("  apple "))
    }

    @Test
    fun aShortClipIsInvalidNotWrong() {
        val result = ReadAloudAudio.evaluate(pcm(ms = 200), "apple")
        assertEquals(
            RecordingResult.Invalid(InvalidReason.TOO_SHORT),
            result,
        )
    }

    @Test
    fun aShortPhraseIsAlsoTooShort() {
        // Longer than the word minimum, still below the phrase minimum.
        val result = ReadAloudAudio.evaluate(pcm(ms = 500), "good morning")
        assertEquals(RecordingResult.Invalid(InvalidReason.TOO_SHORT), result)
    }

    @Test
    fun aSilentClipIsInvalidNotWrong() {
        val result = ReadAloudAudio.evaluate(pcm(ms = 500, amplitude = 0), "apple")
        assertEquals(RecordingResult.Invalid(InvalidReason.SILENT), result)
    }

    @Test
    fun aUsableClipComesBackAsAWav() {
        val pcm = pcm(ms = 500, amplitude = 1_000)
        val result = ReadAloudAudio.evaluate(pcm, "apple")

        val captured = result as RecordingResult.Captured
        assertEquals(500L, captured.durationMs)
        assertEquals(44 + pcm.size, captured.wav.size)
        assertArrayEquals(pcm, captured.wav.copyOfRange(44, captured.wav.size))
    }

    @Test
    fun theWavHeaderDeclaresSixteenKhzMonoPcm() {
        val wav = ReadAloudAudio.wav(pcm(ms = 100, amplitude = 1_000))

        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(wav.size - 8, le32(wav, 4))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals(16, le32(wav, 16))
        assertEquals(1, le16(wav, 20)) // PCM
        assertEquals(1, le16(wav, 22)) // mono
        assertEquals(16_000, le32(wav, 24))
        assertEquals(32_000, le32(wav, 28))
        assertEquals(2, le16(wav, 32))
        assertEquals(16, le16(wav, 34))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(wav.size - 44, le32(wav, 40))
    }

    @Test
    fun rmsSeesTheAmplitudeAndNotTheBytePattern() {
        assertEquals(1_000.0, ReadAloudAudio.rms(pcm(ms = 100, amplitude = 1_000)), 0.001)
        assertEquals(0.0, ReadAloudAudio.rms(ByteArray(0)), 0.0)
    }

    @Test
    fun theRecordedClipRoundTripsThroughTheWavHeader() {
        val source = pcm(ms = 500, amplitude = 1_000)
        val wav = ReadAloudAudio.wav(source)

        assertArrayEquals(source, ReadAloudAudio.pcmFromWav(wav))
    }

    @Test
    fun aForeignOrTruncatedWavIsRefusedInsteadOfPlayed() {
        val wav = ReadAloudAudio.wav(pcm(ms = 100, amplitude = 1_000))

        // Not RIFF / WAVE / fmt.
        assertTrue(ReadAloudAudio.pcmFromWav(ByteArray(0)) == null)
        assertTrue(ReadAloudAudio.pcmFromWav(wav.copyOfRange(0, 40)) == null)
        assertTrue(ReadAloudAudio.pcmFromWav(wav.copyOfRange(8, wav.size)) == null)

        // The header claims more audio than the buffer holds.
        val truncated = wav.copyOfRange(0, wav.size - 10)
        assertTrue(ReadAloudAudio.pcmFromWav(truncated) == null)

        // A different sample rate in the fmt chunk: do not resample silently.
        val otherRate = wav.copyOf()
        otherRate[24] = 0x22 // 0x3E80 -> 0x3E22
        otherRate[25] = 0x3E
        assertTrue(ReadAloudAudio.pcmFromWav(otherRate) == null)

        // Stereo instead of mono.
        val stereo = wav.copyOf()
        stereo[22] = 2
        assertTrue(ReadAloudAudio.pcmFromWav(stereo) == null)

        // 8-bit instead of 16-bit.
        val eightBit = wav.copyOf()
        eightBit[34] = 8
        assertTrue(ReadAloudAudio.pcmFromWav(eightBit) == null)
    }

    /** A square wave: alternating +-amplitude keeps RMS exactly at the amplitude. */
    private fun pcm(ms: Int, amplitude: Int = 1_000): ByteArray {
        val samples = ReadAloudAudio.SAMPLE_RATE * ms / 1000
        val out = ByteArray(samples * ReadAloudAudio.BYTES_PER_SAMPLE)
        for (index in 0 until samples) {
            val value = if (index % 2 == 0) amplitude else -amplitude
            out[index * 2] = (value and 0xFF).toByte()
            out[index * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun le16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}