package com.planyourtv.web

import com.planyourtv.quiz.ReadAloudAudio
import com.planyourtv.quiz.RecordingResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The "test scoring" button sends this bundled clip instead of a child's
 * voice. A malformed or silent asset would look like a key/network problem in
 * the panel, so its format and audibility are pinned here.
 */
class ReadAloudSampleAssetTest {
    @Test
    fun theBundledSampleIsAUsableSixteenKhzWord() {
        val file = File("src/main/assets/web/read_aloud_sample.wav")
        assertTrue("missing ${file.absolutePath}", file.isFile)
        val wav = file.readBytes()
        assertTrue("too small: ${wav.size}", wav.size > 44)

        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(1, le16(wav, 20)) // PCM
        assertEquals(1, le16(wav, 22)) // mono
        assertEquals(ReadAloudAudio.SAMPLE_RATE, le32(wav, 24))
        assertEquals(ReadAloudAudio.BITS_PER_SAMPLE, le16(wav, 34))

        val pcm = wav.copyOfRange(44, wav.size)
        assertEquals(wav.size - 44, le32(wav, 40))
        val durationMs = ReadAloudAudio.durationMs(pcm)
        assertTrue("duration $durationMs ms", durationMs in 300..3_000)
        assertTrue(
            "sample is silent (rms ${ReadAloudAudio.rms(pcm)})",
            ReadAloudAudio.rms(pcm) > ReadAloudAudio.SILENCE_RMS,
        )
        // The same local gate a real clip passes must accept this sample.
        assertTrue(ReadAloudAudio.evaluate(pcm, "apple") is RecordingResult.Captured)
    }

    private fun le16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}