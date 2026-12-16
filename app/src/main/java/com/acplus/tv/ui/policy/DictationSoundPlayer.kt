package com.acplus.tv.ui.policy

import android.content.Context
import android.media.SoundPool
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.acplus.tv.R
import com.acplus.tv.policy.media.DictationSoundConfig
import com.acplus.tv.policy.media.PolicyVideoLibrary

/**
 * The dictation page's two sound layers.
 *
 * The key sound is a [SoundPool] sample, because it must answer every key press immediately
 * and must never take audio focus from the teacher's voice. When the selected sound is
 * pitched, the five pentatonic rates turn one sample into a small keyboard; the index resets
 * at every word. The optional music is an [ExoPlayer] loop that is prepared once and only
 * changes volume while the page is answering.
 *
 * There is no fallback: a selected file that is missing or of the wrong kind simply produces
 * no sound and logs once. The page's sound switch and the visual notes stay independent of
 * whether a file happens to be readable.
 */
internal class DictationSoundPlayer(
    context: Context,
    private val config: DictationSoundConfig,
) {
    private companion object {
        const val TAG = "DictationSound"
        const val DEBOUNCE_MS = 40L

        /** C-major pentatonic degrees: C, D, E, G, A. */
        val PENTATONIC_RATES = floatArrayOf(1.0f, 1.122f, 1.26f, 1.498f, 1.682f)
    }

    private val app = context.applicationContext
    private val pool: SoundPool
    private var sampleId = 0
    @Volatile private var sampleLoaded = false
    private var warnedMissing = false
    private var lastPlayAt = 0L
    private val music: ExoPlayer?

    init {
        val attributes = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_GAME)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        pool = SoundPool.Builder()
            .setMaxStreams(8)
            .setAudioAttributes(attributes)
            .build()
        pool.setOnLoadCompleteListener { _, id, status ->
            if (id == sampleId) {
                sampleLoaded = status == 0
                if (status != 0) Log.w(TAG, "key sound could not be decoded")
            }
        }
        when {
            config.sfxId == PolicyVideoLibrary.DICTATION_BUILTIN_SFX -> {
                sampleId = pool.load(app, R.raw.dictation_ding, 1)
            }
            config.sfxFile != null -> {
                sampleId = pool.load(config.sfxFile.absolutePath, 1)
            }
            config.sfxSequence -> {
                // The dictation page plays the ordered clips itself; there is no single sample.
            }
            else -> {
                Log.e(TAG, "dictation key sound has no local file: ${config.sfxId}")
            }
        }

        val entry = config.music
        music = if (entry != null && entry.file.isFile) {
            ExoPlayer.Builder(app).build().apply {
                setMediaItem(MediaItem.fromUri(Uri.fromFile(entry.file)))
                repeatMode = Player.REPEAT_MODE_ONE
                // The teacher's voice owns focus; this loop must duck under it, not fight it.
                setAudioAttributes(
                    androidx.media3.common.AudioAttributes.Builder()
                        .setUsage(C.USAGE_GAME)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    false,
                )
                volume = 0f
                prepare()
            }
        } else {
            if (entry == null) {
                // Selected but missing: keep the page silent for this layer, never substitute.
                if (config.musicId != null) Log.e(TAG, "dictation music has no local file")
            }
            null
        }
    }

    /**
     * Plays one key sound. [pitchIndex] is the letter's position inside its word; when the
     * sample is not pitched the rate is fixed at 1.0. [ducked] lowers the key sound while the
     * teacher is speaking so the word stays intelligible.
     */
    fun playLetter(pitchIndex: Int, masterVolume: Int, ducked: Boolean) {
        // A sequence pack owns this layer; the page calls the sequence session instead.
        if (config.sfxSequence) return
        if (sampleId == 0 || !sampleLoaded) {
            if (!warnedMissing) {
                warnedMissing = true
                Log.w(TAG, "key sound is not loaded yet; skipping this press")
            }
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastPlayAt < DEBOUNCE_MS) return
        lastPlayAt = now
        val volume = (masterVolume / 100f).coerceIn(0f, 1f) *
            if (ducked) 0.5f else 1f
        val rate = if (config.sfxPitched) {
            PENTATONIC_RATES[
                pitchIndex.coerceAtLeast(0) % PENTATONIC_RATES.size,
            ]
        } else {
            1f
        }
        pool.play(sampleId, volume, volume, 1, 0, rate)
    }

    /** Music gain includes the master volume, the 0.4 music trim and the speech duck. */
    fun setMusicGain(gain: Float) {
        music?.volume = gain.coerceIn(0f, 1f)
    }

    fun setMusicActive(active: Boolean) {
        val player = music ?: return
        if (active) {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
        } else {
            player.pause()
        }
    }

    fun release() {
        pool.release()
        music?.release()
    }
}
