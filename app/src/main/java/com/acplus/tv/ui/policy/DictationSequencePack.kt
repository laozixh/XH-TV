package com.acplus.tv.ui.policy

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Process
import android.util.Log
import com.acplus.tv.policy.media.DictationSequencePack

private const val TAG = "DictationSong"

/**
 * Low-latency sequence player. Every clip is decoded into [SoundPool]; a key press plays
 * the current clip and advances the cursor, and the last clip wraps to the first. Decoding
 * runs on a background thread: a slow TV cannot afford 278 loads on the main thread, where
 * they block key dispatch long enough for the system to declare an ANR. A clip that is
 * still loading holds the cursor (the press is silent but the next press plays the intended
 * note); a clip that failed to decode is skipped with a log.
 */
internal class DictationSequencePlayer(
    context: Context,
    private val pack: DictationSequencePack,
) {
    private val lock = Any()
    private val pool: SoundPool
    private val sampleIds = IntArray(pack.segments.size)
    private val loaded = BooleanArray(pack.segments.size)
    private val failed = BooleanArray(pack.segments.size)
    private var cursor = 0
    private var warnedNotReady = false
    @Volatile private var released = false

    init {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        pool = SoundPool.Builder()
            .setMaxStreams(16)
            .setAudioAttributes(attributes)
            .build()
        pool.setOnLoadCompleteListener { _, sampleId, status ->
            synchronized(lock) {
                if (released || sampleId == 0) return@synchronized
                val index = sampleIds.indexOf(sampleId)
                if (index < 0) return@synchronized
                if (status == 0) {
                    loaded[index] = true
                    if (index == 0) Log.i(TAG, "first clip ready")
                } else {
                    failed[index] = true
                    Log.e(TAG, "clip ${pack.segments[index].name} could not be decoded")
                }
            }
        }
        // Load in the background, in order, at a low priority. The first clips are ready
        // quickly; a press whose clip is not ready yet stays silent and holds the cursor.
        val loader = object : Runnable {
            override fun run() {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                for (index in pack.segments.indices) {
                    synchronized(lock) {
                        if (released) return
                        val id = try {
                            pool.load(pack.segments[index].absolutePath, 1)
                        } catch (t: Throwable) {
                            Log.e(TAG, "clip ${pack.segments[index].name} could not be loaded", t)
                            0
                        }
                        if (id == 0) failed[index] = true else sampleIds[index] = id
                    }
                }
                Log.i(TAG, "${pack.segments.size} clips requested")
            }
        }
        Thread(loader, "dictation-song-loader").start()
    }

    fun playNext(masterVolume: Int, ducked: Boolean) {
        synchronized(lock) {
            var visited = 0
            while (visited < sampleIds.size) {
                val index = cursor
                when {
                    loaded[index] -> {
                        val volume = (masterVolume / 100f).coerceIn(0f, 1f) *
                            if (ducked) 0.5f else 1f
                        pool.play(sampleIds[index], volume, volume, 1, 0, 1f)
                        cursor = (index + 1) % sampleIds.size
                        return
                    }
                    failed[index] -> {
                        // A broken clip must not trap the sequence on that note.
                        cursor = (index + 1) % sampleIds.size
                        visited++
                    }
                    else -> {
                        if (!warnedNotReady) {
                            warnedNotReady = true
                            Log.w(TAG, "sequence still loading; press is silent")
                        }
                        return
                    }
                }
            }
            Log.e(TAG, "every clip in ${pack.id} failed to load")
        }
    }

    fun release() {
        synchronized(lock) {
            released = true
            pool.release()
        }
    }
}

internal object DictationSequenceSession {
    private var packId: String? = null
    private var player: DictationSequencePlayer? = null

    /** Starts decoding before the first press. The loader thread does all the work. */
    @Synchronized
    fun prepare(context: Context, pack: DictationSequencePack) {
        if (player == null || packId != pack.id) {
            player?.release()
            player = DictationSequencePlayer(context.applicationContext, pack)
            packId = pack.id
            Log.i(TAG, "preloading ${pack.segments.size} clips for ${pack.id}")
        }
    }

    @Synchronized
    fun play(context: Context, pack: DictationSequencePack, masterVolume: Int, ducked: Boolean) {
        prepare(context, pack)
        player?.playNext(masterVolume, ducked)
    }
}
