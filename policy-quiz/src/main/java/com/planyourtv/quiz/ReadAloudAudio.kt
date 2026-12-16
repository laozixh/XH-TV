package com.planyourtv.quiz

import java.io.ByteArrayOutputStream

/**
 * Local audio checks shared by the platform recorder: the SOE contract is
 * 16 kHz / 16-bit / mono PCM WAV, and a clip that is too short or silent must
 * be refused before any network call (it is not a wrong answer).
 */
object ReadAloudAudio {
    const val SAMPLE_RATE = 16_000
    const val BITS_PER_SAMPLE = 16
    const val CHANNELS = 1
    const val BYTES_PER_SAMPLE = BITS_PER_SAMPLE / 8

    /** Word and phrase minimums; short enough for a child, long enough to score. */
    const val MIN_WORD_MS = 400L
    const val MIN_PHRASE_MS = 600L

    /** RMS below this (of 32768) is treated as silence. */
    const val SILENCE_RMS = 200.0

    fun isPhrase(text: String): Boolean = text.trim().contains(Regex("\\s+"))

    fun minDurationMs(text: String): Long =
        if (isPhrase(text)) MIN_PHRASE_MS else MIN_WORD_MS

    fun durationMs(pcm: ByteArray): Long {
        val bytesPerMs = SAMPLE_RATE * BYTES_PER_SAMPLE / 1000
        return pcm.size.toLong() / bytesPerMs
    }

    fun rms(pcm: ByteArray): Double {
        val samples = pcm.size / BYTES_PER_SAMPLE
        if (samples == 0) return 0.0
        var sum = 0.0
        var index = 0
        while (index + 1 < pcm.size) {
            val sample = ((pcm[index + 1].toInt() shl 8) or (pcm[index].toInt() and 0xFF)).toShort()
            val value = sample.toDouble()
            sum += value * value
            index += 2
        }
        return Math.sqrt(sum / samples)
    }

    /** Wraps raw little-endian PCM in a 44-byte WAV header. */
    fun wav(pcm: ByteArray): ByteArray {
        val dataSize = pcm.size
        val byteRate = SAMPLE_RATE * CHANNELS * BYTES_PER_SAMPLE
        val blockAlign = CHANNELS * BYTES_PER_SAMPLE
        val out = ByteArrayOutputStream(44 + dataSize)
        fun ascii(value: String) = out.write(value.toByteArray(Charsets.US_ASCII))
        fun le32(value: Int) {
            out.write(value and 0xFF)
            out.write((value ushr 8) and 0xFF)
            out.write((value ushr 16) and 0xFF)
            out.write((value ushr 24) and 0xFF)
        }
        fun le16(value: Int) {
            out.write(value and 0xFF)
            out.write((value ushr 8) and 0xFF)
        }
        ascii("RIFF")
        le32(36 + dataSize)
        ascii("WAVE")
        ascii("fmt ")
        le32(16)
        le16(1) // PCM
        le16(CHANNELS)
        le32(SAMPLE_RATE)
        le32(byteRate)
        le16(blockAlign)
        le16(BITS_PER_SAMPLE)
        ascii("data")
        le32(dataSize)
        out.write(pcm)
        return out.toByteArray()
    }

    /**
     * Extracts the PCM payload from a WAV written by [wav]. Anything that is
     * not 16 kHz / 16-bit / mono PCM returns null; playing it as if it were
     * would replace the child's clip with noise or nothing at all.
     */
    fun pcmFromWav(wav: ByteArray): ByteArray? {
        if (wav.size < 44) return null
        fun ascii(offset: Int) = String(wav, offset, 4, Charsets.US_ASCII)
        fun le16(offset: Int) =
            (wav[offset].toInt() and 0xFF) or ((wav[offset + 1].toInt() and 0xFF) shl 8)
        fun le32(offset: Int) =
            (wav[offset].toInt() and 0xFF) or
                ((wav[offset + 1].toInt() and 0xFF) shl 8) or
                ((wav[offset + 2].toInt() and 0xFF) shl 16) or
                ((wav[offset + 3].toInt() and 0xFF) shl 24)
        if (ascii(0) != "RIFF" || ascii(8) != "WAVE" || ascii(12) != "fmt ") return null
        if (le32(16) != 16) return null
        if (le16(20) != 1 || le16(22) != CHANNELS) return null
        if (le32(24) != SAMPLE_RATE || le16(34) != BITS_PER_SAMPLE) return null
        if (ascii(36) != "data") return null
        val dataSize = le32(40)
        if (dataSize <= 0 || dataSize > wav.size - 44) return null
        return wav.copyOfRange(44, 44 + dataSize)
    }

    /**
     * Final local check before scoring: too short or silent clips return
     * [RecordingResult.Invalid] and are never submitted.
     */
    fun evaluate(
        pcm: ByteArray,
        refText: String,
        silenceRms: Double = SILENCE_RMS,
    ): RecordingResult {
        val duration = durationMs(pcm)
        if (duration < minDurationMs(refText)) {
            return RecordingResult.Invalid(InvalidReason.TOO_SHORT)
        }
        if (rms(pcm) < silenceRms) {
            return RecordingResult.Invalid(InvalidReason.SILENT)
        }
        return RecordingResult.Captured(wav = wav(pcm), durationMs = duration)
    }
}