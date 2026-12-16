package com.acplus.tv.quiz

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import com.planyourtv.quiz.ReadAloudAudio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * Plays the child's just-recorded read-aloud clip so it can be checked before
 * confirmation. The clip is the in-memory WAV from [AndroidReadAloudRecorder];
 * nothing is written to disk and nothing leaves the device.
 *
 * Playback is local only. A clip that cannot be decoded or played sets [failed]
 * and is logged; the page must show that instead of pretending the child heard
 * it. Stopping is user-driven and never reports a failure.
 */
class ReadAloudClipPlayer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val generation = AtomicLong(0)
    private val _playing = MutableStateFlow(false)
    private val _failed = MutableStateFlow(false)
    private var track: AudioTrack? = null
    private var released = false

    /** True from a successful start until the clip drains or the page stops it. */
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    /** True when the last playback attempt (or an in-flight one) failed. */
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    private val attributes: AudioAttributes
        get() = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

    /**
     * Starts [wav]. False means nothing was played; the reason is in [failed]
     * and in the log. A later attempt re-reads the same bytes.
     */
    fun play(wav: ByteArray): Boolean {
        // The page may finish a take right as it goes away; a released player
        // must not create a track whose owner is already gone.
        if (released) return false
        stop()
        _failed.value = false
        val pcm = ReadAloudAudio.pcmFromWav(wav)
        if (pcm == null || pcm.isEmpty()) {
            Log.e(TAG, "clip is not 16 kHz / 16-bit / mono PCM WAV (${wav.size} bytes)")
            _failed.value = true
            return false
        }
        val minBuffer = AudioTrack.getMinBufferSize(
            ReadAloudAudio.SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) {
            Log.e(TAG, "AudioTrack rejected 16 kHz mono PCM: $minBuffer")
            _failed.value = true
            return false
        }
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(ReadAloudAudio.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val audio = try {
            AudioTrack(
                attributes,
                format,
                maxOf(minBuffer, TRACK_BUFFER_BYTES),
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE,
            )
        } catch (error: Exception) {
            Log.e(TAG, "cannot create AudioTrack", error)
            _failed.value = true
            return false
        }
        if (audio.state != AudioTrack.STATE_INITIALIZED) {
            Log.e(TAG, "AudioTrack did not initialize: ${audio.state}")
            runCatching { audio.release() }
            _failed.value = true
            return false
        }
        track = audio
        val request = generation.incrementAndGet()
        _playing.value = true
        try {
            audio.play()
        } catch (error: Exception) {
            Log.e(TAG, "AudioTrack.play failed", error)
            finish(audio)
            _failed.value = true
            return false
        }
        scope.launch(Dispatchers.IO) {
            try {
                val complete = write(audio, pcm, request)
                if (complete) waitForDrain(audio, pcm.size, request)
                withContext(Dispatchers.Main.immediate) {
                    if (request == generation.get()) {
                        _playing.value = false
                        if (!complete) _failed.value = true
                    }
                }
            } finally {
                // The coroutine owns the final release: stop() and page
                // disposal detach the track without blocking on a write, and
                // a cancelled page still frees it here.
                withContext(NonCancellable) {
                    if (track === audio) track = null
                    runCatching { audio.stop() }
                    runCatching { audio.release() }
                }
            }
        }
        return true
    }

    /** Stops playback. A pending completion no longer releases twice. */
    fun stop() {
        generation.incrementAndGet()
        val audio = track
        track = null
        audio?.let {
            runCatching { it.pause() }
            runCatching { it.flush() }
        }
        _playing.value = false
    }

    /** Stops playback and clears the failure flag for a fresh clip. */
    fun reset() {
        stop()
        _failed.value = false
    }

    /** Ends the player and its coroutine scope; the page calls this on leave. */
    fun release() {
        released = true
        stop()
        scope.cancel()
    }

    private fun write(audio: AudioTrack, pcm: ByteArray, request: Long): Boolean {
        var offset = 0
        while (offset < pcm.size) {
            if (request != generation.get()) return false
            val count = minOf(WRITE_CHUNK_BYTES, pcm.size - offset)
            val written = try {
                audio.write(pcm, offset, count)
            } catch (error: Exception) {
                Log.e(TAG, "clip write failed", error)
                return false
            }
            if (written <= 0) {
                Log.e(TAG, "clip write stopped: $written")
                return false
            }
            offset += written
        }
        return true
    }

    private suspend fun waitForDrain(audio: AudioTrack, bytes: Int, request: Long) {
        val totalFrames = bytes / ReadAloudAudio.BYTES_PER_SAMPLE
        val durationMs = totalFrames * 1000L / ReadAloudAudio.SAMPLE_RATE
        val deadline = SystemClock.elapsedRealtime() + durationMs + 3_000L
        while (request == generation.get() && SystemClock.elapsedRealtime() < deadline) {
            val head = runCatching { audio.playbackHeadPosition }.getOrDefault(0)
            if (head >= totalFrames) return
            delay(50)
        }
    }

    private fun finish(audio: AudioTrack) {
        if (track !== audio) return
        track = null
        runCatching { audio.stop() }
        runCatching { audio.release() }
        _playing.value = false
    }

    private companion object {
        private const val TAG = "ReadAloudClip"
        private const val WRITE_CHUNK_BYTES = 8 * 1024
        private const val TRACK_BUFFER_BYTES = 16 * 1024
    }
}