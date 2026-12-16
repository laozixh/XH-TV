package com.acplus.tv.quiz

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import com.planyourtv.quiz.ReadAloudAudio
import com.planyourtv.quiz.ReadAloudRecorder
import com.planyourtv.quiz.RecorderFailure
import com.planyourtv.quiz.RecordingResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Microphone recorder for English read-aloud questions. The clip stays in RAM
 * until the score is committed; nothing is written to the media library or to
 * disk. The raw clip is always handed over as captured: the child hears it,
 * confirms it (or records again) and only then is it scored. No local check
 * rejects a clip for being short or quiet.
 */
class AndroidReadAloudRecorder(
    context: Context,
) : ReadAloudRecorder {
    private val appContext = context.applicationContext

    private class Session(
        val audio: AudioRecord,
        val sink: ByteArrayOutputStream,
        val worker: Thread,
    )

    private val lock = Any()
    private var session: Session? = null

    private val _level = MutableStateFlow(0f)
    override val level: StateFlow<Float> = _level.asStateFlow()

    @Volatile
    private var running = false

    @Volatile
    private var captureFailed = false

    @SuppressLint("MissingPermission")
    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (session != null) {
                return@withContext Result.failure(
                    IllegalStateException("read-aloud recorder already running"),
                )
            }
            if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return@withContext Result.failure(ReadAloudRecorderException(RecorderFailure.PERMISSION_DENIED))
            }
            val minBuffer = AudioRecord.getMinBufferSize(
                ReadAloudAudio.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuffer <= 0) {
                Log.e(TAG, "AudioRecord rejected 16 kHz mono PCM: $minBuffer")
                return@withContext Result.failure(ReadAloudRecorderException(RecorderFailure.START_FAILED))
            }
            val audio = try {
                AudioRecord(
                    // MIC, not VOICE_RECOGNITION: on the OnePlus 9 (2026-12-05) the
                    // recognition source captured normal speech at RMS ~51 (below the
                    // local silence threshold), while MIC captured the same speech at
                    // RMS ~318. The silent-source clips were rejected before scoring.
                    MediaRecorder.AudioSource.MIC,
                    ReadAloudAudio.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuffer * 2, ReadAloudAudio.SAMPLE_RATE),
                )
            } catch (error: Exception) {
                Log.e(TAG, "cannot create AudioRecord", error)
                return@withContext Result.failure(ReadAloudRecorderException(RecorderFailure.START_FAILED))
            }
            if (audio.state != AudioRecord.STATE_INITIALIZED) {
                audio.release()
                Log.e(TAG, "AudioRecord did not initialize")
                return@withContext Result.failure(ReadAloudRecorderException(RecorderFailure.START_FAILED))
            }
            try {
                audio.startRecording()
            } catch (error: SecurityException) {
                audio.release()
                return@withContext Result.failure(
                    ReadAloudRecorderException(RecorderFailure.PERMISSION_DENIED),
                )
            } catch (error: Exception) {
                audio.release()
                Log.e(TAG, "AudioRecord.startRecording failed", error)
                return@withContext Result.failure(ReadAloudRecorderException(RecorderFailure.START_FAILED))
            }
            if (audio.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                audio.release()
                Log.e(TAG, "AudioRecord is not recording after start")
                return@withContext Result.failure(ReadAloudRecorderException(RecorderFailure.START_FAILED))
            }
            val sink = ByteArrayOutputStream()
            captureFailed = false
            _level.value = 0f
            running = true
            val worker = Thread({ capture(audio, sink) }, "read-aloud-record").apply {
                isDaemon = true
                start()
            }
            session = Session(audio, sink, worker)
            Result.success(Unit)
        }
    }

    @SuppressLint("MissingPermission")
    private fun capture(audio: AudioRecord, sink: ByteArrayOutputStream) {
        // 100 ms at 16 kHz mono 16-bit; AudioRecord fills what the driver has.
        val buffer = ByteArray(3_200)
        while (running) {
            val read = try {
                audio.read(buffer, 0, buffer.size)
            } catch (error: Exception) {
                Log.e(TAG, "AudioRecord.read failed", error)
                -1
            }
            if (read > 0) {
                synchronized(lock) { sink.write(buffer, 0, read) }
                _level.value = ((ReadAloudAudio.rms(buffer.copyOf(read)) / 32_768.0) * 4.0)
                    .coerceIn(0.0, 1.0)
                    .toFloat()
            } else if (read < 0) {
                captureFailed = true
                running = false
            }
        }
    }

    override suspend fun stop(): RecordingResult = withContext(Dispatchers.IO) {
        val current = synchronized(lock) {
            session.also { session = null }
        } ?: return@withContext RecordingResult.Failed(RecorderFailure.START_FAILED)
        running = false
        release(current)
        _level.value = 0f
        if (captureFailed) {
            return@withContext RecordingResult.Failed(RecorderFailure.INTERRUPTED)
        }
        val pcm = synchronized(lock) { current.sink.toByteArray() }
        // The clip is never persisted; these numbers are the only on-device
        // evidence for "the child heard nothing" reports (silent room vs. a
        // microphone path that returned almost no samples).
        val durationMs = ReadAloudAudio.durationMs(pcm)
        Log.i(
            TAG,
            "clip ${pcm.size} bytes, $durationMs ms, rms ${ReadAloudAudio.rms(pcm).toInt()}",
        )
        // Recording is fully manual: whatever was captured goes to the review
        // step untouched. Silence or a very short take is for the child to hear
        // and replace with a new take, not for the recorder to judge.
        RecordingResult.Captured(wav = ReadAloudAudio.wav(pcm), durationMs = durationMs)
    }

    override fun cancel() {
        val current = synchronized(lock) { session.also { session = null } } ?: return
        running = false
        release(current)
        _level.value = 0f
    }

    @SuppressLint("MissingPermission")
    private fun release(current: Session) {
        try {
            current.audio.stop()
        } catch (error: Exception) {
            Log.w(TAG, "AudioRecord.stop failed", error)
        }
        runCatching { current.worker.join(1_500L) }
        try {
            current.audio.release()
        } catch (error: Exception) {
            Log.w(TAG, "AudioRecord.release failed", error)
        }
    }

    private class ReadAloudRecorderException(val kind: RecorderFailure) : Exception(kind.name)

    companion object {
        private const val TAG = "ReadAloudRecorder"

        /** The page maps a start failure to a user-visible reason. */
        fun failureKind(error: Throwable?): RecorderFailure =
            (error as? ReadAloudRecorderException)?.kind ?: RecorderFailure.START_FAILED
    }
}