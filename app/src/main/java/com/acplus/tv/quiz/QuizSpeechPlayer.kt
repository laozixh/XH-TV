package com.acplus.tv.quiz

import com.planyourtv.quiz.*
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.acplus.tv.policy.PolicyVoicePlayer
import com.acplus.tv.policy.QuizAudioGate
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.policy.quiz.QuizSession
import com.planyourtv.quiz.QuizTtsCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * Why a reading produced no sound. [BING] means the keyless Bing voice failed
 * (its unofficial interface can stop working or be rate-limited); the pages
 * suggest DeepSeek or remote management next to the speaker control. [OTHER]
 * covers cloud clips and DeepSeek, where the generic retry hint applies.
 */
enum class QuizSpeechFailure { BING, OTHER }

/**
 * Reads a quiz question or a wrong-answer result.
 *
 * Local rounds follow the parent's explicit source choice. Bing needs no key
 * and caches its MP3 in [QuizTtsCache]; DeepSeek keeps the existing raw-PCM
 * path through [AudioTrack] instead of a WAV file through MediaPlayer, because
 * some TV firmware hands streamed WAV files to a vendor player that reports an
 * empty stream. The chosen source is never substituted for another: an
 * unavailable provider stays silent rather than uploading the text elsewhere.
 *
 * Cloud rounds download QB-generated MP3 clips into [QuizTtsCache] and play the
 * local files. Playback therefore does not touch the network, and a clip cached
 * on the first hearing replays offline. The first clip starts as soon as it is
 * ready while the producer downloads the next part.
 *
 * Only one utterance is allowed at a time. A new question, an answer press, or
 * leaving the quiz bumps [generation], so an in-flight request cannot start
 * speaking after the child has moved on. Failures never gate answering, but the
 * latest one is exposed through [failure] so every quiz page can say why the
 * speaker stayed silent.
 */
object QuizSpeechPlayer {
    private const val TAG = "QuizSpeech"
    private const val CUE_WAIT_MS = 2_500L
    private const val WRITE_CHUNK_BYTES = 8 * 1024
    private const val TRACK_BUFFER_BYTES = 16 * 1024
    // Preview text is fixed here so the phone page cannot use the TV as a
    // general-purpose speech proxy.
    private const val PREVIEW_TEXT = "你好，我是答题语音。让我们一起开始练习吧。"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicLong(0)
    private val _speaking = MutableStateFlow(false)
    private val _failure = MutableStateFlow<QuizSpeechFailure?>(null)

    /**
     * True from the moment a reading is requested (including a cache wait or
     * synthesis) until it finishes, fails, or is stopped. The quiz page uses
     * this only to swap its read icon for the stop icon.
     */
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /**
     * Why the most recent reading produced no sound, or null once another
     * reading plays or the player is stopped. The quiz pages show the reason
     * immediately left of the speaker control instead of under the question.
     */
    val failure: StateFlow<QuizSpeechFailure?> = _failure.asStateFlow()
    private var track: AudioTrack? = null
    private var mediaPlayer: MediaPlayer? = null
    private var cloudJob: Job? = null
    private var appContext: Context? = null
    private var focusRequest: AudioFocusRequest? = null
    private var focusHeld = false

    private val attributes: AudioAttributes
        get() = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

    fun speakQuestion(
        context: Context,
        item: QuizItem,
        manual: Boolean = false,
    ) {
        if (Looper.myLooper() != main.looper) {
            main.post { speakQuestion(context, item, manual) }
            return
        }
        val settings = QuizSessionStore.loadSpeechSettings()
        if (isCloudItem(item)) {
            val runSession = cloudRunSession()
            if (runSession == null) {
                stop()
                return
            }
            val parts = QuizCloudSpeechParts.question(item, settings, manual)
            if (parts.isEmpty()) {
                stop()
            } else {
                startUnified(context.applicationContext, runSession, item, parts)
            }
            return
        }
        val allowed = if (manual) settings.manualActive else settings.active
        val text = if (allowed) QuizSpeechText.question(item, settings) else null
        if (text == null) {
            stop()
            return
        }
        startLocal(context.applicationContext, settings, text, partName = "question")
    }

    /**
     * Called only after a wrong or timed-out answer; never during the question.
     * [manual] is the child tapping the read icon, so it bypasses
     * [QuizSpeechSettings.enabled]; the quiz page saves the re-enabled
     * automatic-reading preference separately.
     */
    fun speakAnswer(
        context: Context,
        item: QuizItem,
        manual: Boolean = false,
    ) {
        if (Looper.myLooper() != main.looper) {
            main.post { speakAnswer(context, item, manual) }
            return
        }
        val settings = QuizSessionStore.loadSpeechSettings()
        if (isCloudItem(item)) {
            val runSession = cloudRunSession()
            if (runSession == null) {
                stop()
                return
            }
            val parts = QuizCloudSpeechParts.answer(item, settings, manual)
            if (parts.isEmpty()) {
                stop()
            } else {
                startUnified(context.applicationContext, runSession, item, parts)
            }
            return
        }
        val allowed = if (manual) settings.manualActive else settings.active
        val text = if (allowed) QuizSpeechText.answer(item, settings) else null
        if (text == null) {
            stop()
            return
        }
        startLocal(context.applicationContext, settings, text, partName = "answer")
    }

    /**
     * Plays the English teacher reading of a read-aloud question after a wrong
     * score. It follows the same source as every other local reading: the saved
     * DeepSeek choice uses DeepSeek speech, and the Bing source uses the fixed
     * English voice rather than the Chinese narration voice. A failure is
     * reported so the feedback page can offer a retry instead of staying silent.
     */
    fun speakReadAloudCorrection(
        context: Context,
        text: String,
        onFailure: () -> Unit,
    ) {
        speakEnglishClip(context, text, partName = "ra-en") { onFailure() }
    }

    /**
     * Plays the word a dictation question asks the child to spell. The prompt is
     * never shown on the page, so this clip is the whole question: a failure is
     * reported with its cause and the page offers a retry. It follows the same
     * source as every other local reading: the saved DeepSeek choice uses
     * DeepSeek speech, and the Bing source uses the fixed English voice rather
     * than the Chinese narration voice. No substitute source is ever used.
     *
     * Automatic playback obeys the same remembered switch as the choice page
     * (2026-12-10 user rule): once the child stops reading, later questions stay
     * silent until the corner control is tapped again ([manual]).
     */
    fun speakDictationPrompt(
        context: Context,
        text: String,
        manual: Boolean = false,
        onFailure: (Throwable?) -> Unit,
    ) {
        if (!englishPromptAllowed(manual, cloud = false)) {
            stop()
            return
        }
        speakEnglishClip(context, text, partName = "dict-en", onFailure = onFailure)
    }

    /**
     * Plays a cloud dictation prompt. The spelling never reaches the TV before
     * the answer, so the clip must come from the QB run (`part=stem`), never
     * from local text. A failure is reported to the page so it can offer a
     * retry instead of silently presenting an unanswerable question. Automatic
     * playback obeys the shared remembered switch ([manual] bypasses it).
     */
    fun speakDictationPromptCloud(
        context: Context,
        item: QuizItem,
        manual: Boolean = false,
        onFailure: (Throwable?) -> Unit,
    ) {
        if (!englishPromptAllowed(manual, cloud = true)) {
            stop()
            return
        }
        speakCloudStemPrompt(context, item, onFailure)
    }

    /**
     * Plays the prompt of a read-aloud question so the child can follow along
     * before recording. It resolves the source exactly like the dictation
     * prompt and every question page, and reports a failure so the page can
     * offer a retry instead of staying silent. Automatic playback obeys the
     * shared remembered switch.
     */
    fun speakReadAloudPrompt(
        context: Context,
        text: String,
        manual: Boolean = false,
        onFailure: (Throwable?) -> Unit,
    ) {
        if (!englishPromptAllowed(manual, cloud = false)) {
            stop()
            return
        }
        speakEnglishClip(context, text, partName = "ra-prompt", onFailure = onFailure)
    }

    /**
     * Plays a cloud read-aloud prompt. The sentence to read comes from the QB
     * run (`part=stem`) like the dictation spelling; the phone never
     * synthesizes QB text locally and never falls back to another source. A
     * failure is reported to the page so it can offer a retry. Automatic
     * playback obeys the shared remembered switch ([manual] bypasses it).
     */
    fun speakReadAloudPromptCloud(
        context: Context,
        item: QuizItem,
        manual: Boolean = false,
        onFailure: (Throwable?) -> Unit,
    ) {
        if (!englishPromptAllowed(manual, cloud = true)) {
            stop()
            return
        }
        speakCloudStemPrompt(context, item, onFailure)
    }

    /**
     * The shared auto-read gate for the English prompt clips. It mirrors the
     * choice page exactly: automatic playback follows the remembered last
     * stop/read tap and the per-part choices, while a tap on the corner control
     * ([manual] = true) always replays the current page.
     */
    private fun englishPromptAllowed(manual: Boolean, cloud: Boolean): Boolean {
        val settings = QuizSessionStore.loadSpeechSettings()
        return if (cloud) {
            if (manual) settings.cloudManualActive else settings.cloudActive
        } else {
            if (manual) settings.manualActive else settings.active
        }
    }

    /**
     * Narrates the clean 发音小技巧 block of a unified QB read-aloud item.
     * The text is generated by the QB server from the item's own IPA
     * (`part=readAloudTips`); the phone never uploads arbitrary text and never
     * falls back to Bing in remote mode.
     */
    fun speakReadAloudTipsCloud(
        context: Context,
        item: QuizItem,
        onFailure: (Throwable?) -> Unit = {},
    ) {
        if (Looper.myLooper() != main.looper) {
            main.post { speakReadAloudTipsCloud(context, item, onFailure) }
            return
        }
        val runSession = cloudRunSession()
        val orderNo = CloudRunClient.orderNoOf(item.questionId)
        if (runSession == null || orderNo == null) {
            Log.w(TAG, "cloud read-aloud tips without a run session")
            onFailure(null)
            return
        }
        val part = QuizTtsCache.Part("readAloudTips", item.questionId)
        startCloud(
            context = context.applicationContext,
            parts = listOf(part),
            fetch = { requested ->
                CloudRunClient.ttsClip(runSession, orderNo, requested.name, requested.letters)
            },
            onFailure = onFailure,
        )
    }

    /** Local-mode narration of the same clean tips; Bing is allowed here only. */
    fun speakReadAloudTips(
        context: Context,
        text: String,
        onFailure: (Throwable?) -> Unit = {},
    ) {
        if (Looper.myLooper() != main.looper) {
            main.post { speakReadAloudTips(context, text, onFailure) }
            return
        }
        val clean = text.trim()
        if (clean.isEmpty()) {
            onFailure(null)
            return
        }
        startLocal(
            context.applicationContext,
            QuizSessionStore.loadSpeechSettings(),
            clean,
            partName = "ra-tips",
        )
    }

    /**
     * Shared cloud prompt path: the run's own teacher clip for question
     * `part=stem`, cached in [QuizTtsCache]. A cloud item with no matching run
     * session stays silent and reports the failure rather than substituting
     * local synthesis for QB content.
     */
    private fun speakCloudStemPrompt(
        context: Context,
        item: QuizItem,
        onFailure: (Throwable?) -> Unit,
    ) {
        if (Looper.myLooper() != main.looper) {
            main.post { speakCloudStemPrompt(context, item, onFailure) }
            return
        }
        val runSession = cloudRunSession()
        val orderNo = CloudRunClient.orderNoOf(item.questionId)
        if (runSession == null || orderNo == null) {
            Log.w(TAG, "cloud stem prompt without a run session")
            onFailure(null)
            return
        }
        val part = QuizTtsCache.Part("stem", item.questionId)
        startCloud(
            context = context.applicationContext,
            parts = listOf(part),
            fetch = { requested ->
                CloudRunClient.ttsClip(runSession, orderNo, requested.name, requested.letters)
            },
            onFailure = onFailure,
        )
    }

    /**
     * Shared English-clip path for read-aloud prompts/corrections and dictation
     * prompts. It resolves the source exactly like the question pages
     * ([QuizSpeechSettings.localPlaybackSource]): a saved DeepSeek choice uses
     * the DeepSeek speech endpoint, otherwise the fixed English Bing voice
     * reads the clip and caches its MP3 in [QuizTtsCache]. An unavailable
     * DeepSeek choice stays silent instead of borrowing Bing. [partName] keeps
     * read-aloud prompts and dictation prompts in separate cache entries even
     * when their texts collide.
     */
    private fun speakEnglishClip(
        context: Context,
        text: String,
        partName: String,
        onFailure: (Throwable?) -> Unit,
    ) {
        if (Looper.myLooper() != main.looper) {
            main.post { speakEnglishClip(context, text, partName, onFailure) }
            return
        }
        val clean = text.trim()
        if (clean.isEmpty()) {
            onFailure(null)
            return
        }
        val settings = QuizSessionStore.loadSpeechSettings()
        when (settings.localPlaybackSource(deepSeekTtsAvailable())) {
            QuizSpeechSource.BING -> startBing(
                context = context.applicationContext,
                text = clean,
                voice = QuizSpeechVoices.EN_ALL.first().id,
                partName = partName,
                reportFailure = true,
                onFailure = onFailure,
            )
            QuizSpeechSource.DEEPSEEK -> startDeepSeek(
                context = context.applicationContext,
                text = clean,
                reportFailure = true,
                onFailure = onFailure,
            )
            null -> stop()
        }
    }

    /**
     * Reads one fixed sample with the parent's unsaved source/voice selection.
     * The request returns before synthesis; failures are silent by design.
     */
    fun preview(
        context: Context,
        source: QuizSpeechSource,
        voice: String,
    ) {
        if (Looper.myLooper() != main.looper) {
            main.post { preview(context, source, voice) }
            return
        }
        if (source == QuizSpeechSource.DEEPSEEK && !deepSeekTtsAvailable()) {
            stop()
            return
        }
        startLocal(
            context.applicationContext,
            QuizSpeechSettings(source = source, voice = voice),
            PREVIEW_TEXT,
            partName = "preview",
            // The settings preview is not a quiz reading; its failure must not
            // leak into the quiz pages' speaker notice.
            reportFailure = false,
        )
    }

    /** DeepSeek speech needs an official host plus a key that still decrypts. */
    fun deepSeekTtsAvailable(): Boolean =
        QuizSessionStore.providerConfigured() &&
            QuizProviderMeta.isOfficialDeepSeek(QuizSessionStore.loadProviderMeta().baseUrl)

    /** Cancels synthesis or playback immediately. Safe to call repeatedly. */
    fun stop() {
        generation.incrementAndGet()
        _speaking.value = false
        // An explicit stop (the child tapped the speaker, the page was left,
        // or reading is switched off) is not a failure: retire the old reason.
        _failure.value = null
        if (Looper.myLooper() == main.looper) stopAudio() else main.post { stopAudio() }
    }

    /**
     * Clears the speaking state only when [request] is still the current one.
     * A superseded request must not flip the icon back while a newer reading
     * is already waiting or playing.
     */
    private fun endSpeaking(request: Long) {
        if (request == generation.get()) _speaking.value = false
    }

    /**
     * `qb_` is assigned only to QB questions, so it also selects the cloud
     * branch. A cloud item with no matching cloud session must stay silent:
     * falling through to DeepSeek would upload QB question text to a third
     * party.
     */
    private fun isCloudItem(item: QuizItem): Boolean =
        item.questionId.startsWith(QbClient.QUESTION_ID_PREFIX)

    /**
     * The stored unified QB run, or null when the current session is not one.
     * A cloud item with no matching session must stay silent.
     */
    private fun cloudRunSession(): QuizSession? {
        val session = QuizSessionStore.loadSession() ?: return null
        if (session.source != QbClient.CLOUD_SESSION_SOURCE) return null
        if (session.cloudRunUid == null) return null
        return session
    }

    private fun startLocal(
        context: Context,
        settings: QuizSpeechSettings,
        text: String,
        partName: String,
        reportFailure: Boolean = true,
    ) {
        when (settings.localPlaybackSource(deepSeekTtsAvailable())) {
            QuizSpeechSource.BING ->
                startBing(context, text, settings.voice, partName, reportFailure)
            QuizSpeechSource.DEEPSEEK -> startDeepSeek(context, text, reportFailure)
            null -> stop()
        }
    }

    private fun startBing(
        context: Context,
        text: String,
        voice: String,
        partName: String,
        reportFailure: Boolean,
        onFailure: ((Throwable?) -> Unit)? = null,
    ) {
        stopAudio()
        val request = generation.incrementAndGet()
        _speaking.value = true
        appContext = context
        QuizTtsCache.install(context)
        val part = QuizTtsCache.Part(
            name = partName,
            cacheText = text,
            namespace = BingTtsClient.namespace(voice),
        )
        val protectedKeys = setOf(QuizTtsCache.keyFor(part))
        scope.launch {
            var outcome: QuizSpeechFailure? = null
            var cause: Throwable? = null
            var played = false
            try {
                // The existing quiz cue ("correct", "wrong", ...) is short but uses
                // the same speaker. Let it finish instead of stacking two voices.
                if (!waitForCue(request)) return@launch
                val file = withContext(Dispatchers.IO) {
                    QuizTtsCache.ensureLocal(part, protectedKeys) {
                        BingTtsClient.synthesize(text, voice)
                    }
                }
                if (request != generation.get()) return@launch
                if (file == null) {
                    outcome = QuizSpeechFailure.BING
                    return@launch
                }
                // A cue can also begin while the audio is being synthesized.
                if (!waitForCue(request)) return@launch
                val hasFocus = requestFocus(context)
                try {
                    if (playMp3(file, request)) {
                        played = true
                    } else {
                        outcome = QuizSpeechFailure.BING
                    }
                } finally {
                    if (hasFocus && request == generation.get()) abandonFocus(context)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "bing speech failed: ${error.javaClass.simpleName}")
                outcome = QuizSpeechFailure.BING
                cause = error
            } finally {
                endSpeaking(request)
                // Only the request that is still current may move the notice;
                // a superseded read must not resurrect or retire a reason.
                if (reportFailure && request == generation.get()) {
                    when {
                        outcome != null -> {
                            _failure.value = outcome
                            onFailure?.invoke(cause)
                        }
                        played -> _failure.value = null
                    }
                }
            }
        }
    }

    private fun startDeepSeek(
        context: Context,
        text: String,
        reportFailure: Boolean,
        onFailure: ((Throwable?) -> Unit)? = null,
    ) {
        stopAudio()
        val request = generation.incrementAndGet()
        _speaking.value = true
        appContext = context
        scope.launch {
            var outcome: QuizSpeechFailure? = null
            var cause: Throwable? = null
            var playbackStarted = false
            try {
                // The existing quiz cue ("correct", "wrong", ...) is short but uses
                // the same speaker. Let it finish instead of stacking two voices.
                if (!waitForCue(request)) return@launch

                val key = withContext(Dispatchers.IO) { QuizSessionStore.providerKey() }
                if (request != generation.get()) return@launch
                if (key == null) {
                    outcome = QuizSpeechFailure.OTHER
                    return@launch
                }
                val pcm = try {
                    withContext(Dispatchers.IO) { DeepSeekTtsClient.synthesize(key, text) }
                } catch (e: Exception) {
                    // Never log the text, answer or key. The class/code is enough to diagnose.
                    Log.w(TAG, "synth failed: ${e.javaClass.simpleName}${e.message?.take(32)?.let { " $it" }.orEmpty()}")
                    outcome = QuizSpeechFailure.OTHER
                    cause = e
                    return@launch
                }
                if (request != generation.get()) return@launch
                // A cue can also begin while the audio is being synthesized.
                if (!waitForCue(request)) return@launch
                // playPcm owns the speaking flag once the track has started; it
                // clears it after the drain finishes, not when this launch returns.
                playbackStarted = playPcm(context, pcm, request)
                if (!playbackStarted) outcome = QuizSpeechFailure.OTHER
            } finally {
                if (!playbackStarted) endSpeaking(request)
                if (reportFailure && request == generation.get()) {
                    when {
                        outcome != null -> {
                            _failure.value = outcome
                            onFailure?.invoke(cause)
                        }
                        playbackStarted -> _failure.value = null
                    }
                }
            }
        }
    }

    /**
     * Reads a unified QB run item. [CloudRunClient.ttsClip] resolves the clip by
     * run order number under the run token; nothing is ever posted to a third
     * party.
     */
    private fun startUnified(
        context: Context,
        session: QuizSession,
        item: QuizItem,
        parts: List<QuizTtsCache.Part>,
    ) {
        val orderNo = CloudRunClient.orderNoOf(item.questionId)
        if (orderNo == null) {
            Log.w(TAG, "unified tts item is not a run question")
            stop()
            return
        }
        startCloud(
            context = context,
            parts = parts,
            fetch = { part ->
                CloudRunClient.ttsClip(session, orderNo, part.name, part.letters)
            },
        )
    }

    private fun startCloud(
        context: Context,
        parts: List<QuizTtsCache.Part>,
        fetch: (QuizTtsCache.Part) -> QbClient.CloudTtsClip,
        onFailure: ((Throwable?) -> Unit)? = null,
    ) {
        stopAudio()
        val request = generation.incrementAndGet()
        _speaking.value = true
        appContext = context
        QuizTtsCache.install(context)
        val protectedKeys = parts.map { QuizTtsCache.keyFor(it) }.toSet()
        val failure = AtomicReference<Throwable?>(null)
        val job = scope.launch {
            val channel = Channel<File>(capacity = 1)
            val producer = launch(Dispatchers.IO) {
                try {
                    for (part in parts) {
                        if (request != generation.get()) break
                        val file = QuizTtsCache.ensure(part, protectedKeys) {
                            fetch(part).url
                        }
                        if (request != generation.get()) break
                        if (file == null) {
                            failure.compareAndSet(null, IOException("tts clip unavailable"))
                            break
                        }
                        channel.send(file)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "tts fetch failed: ${e.javaClass.simpleName}")
                    failure.compareAndSet(null, e)
                } finally {
                    channel.close()
                }
            }
            var hasFocus = false
            var playedAny = false
            try {
                for (file in channel) {
                    if (request != generation.get()) break
                    if (!waitForCue(request)) break
                    if (!hasFocus) {
                        hasFocus = requestFocus(context)
                    }
                    if (playMp3(file, request)) {
                        playedAny = true
                    } else {
                        failure.compareAndSet(null, IOException("tts playback failed"))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "tts playback failed: ${e.javaClass.simpleName}")
                failure.compareAndSet(null, e)
            } finally {
                producer.cancel()
                channel.cancel()
                if (hasFocus && request == generation.get()) abandonFocus(context)
                endSpeaking(request)
                // Completing playback is not a failure: only report a real
                // error, otherwise the page flips to its failed state after
                // every successful clip.
                if (request == generation.get()) {
                    val error = failure.get()
                    if (error != null) {
                        _failure.value = QuizSpeechFailure.OTHER
                        onFailure?.invoke(error)
                    } else if (playedAny) {
                        _failure.value = null
                    }
                }
            }
        }
        cloudJob = job
        job.invokeOnCompletion {
            main.post { if (cloudJob === job) cloudJob = null }
        }
    }

    /** Waits for a generated cue, but never past the cap; false means a newer request won. */
    private suspend fun waitForCue(request: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + CUE_WAIT_MS
        while (PolicyVoicePlayer.isPlaying() && SystemClock.elapsedRealtime() < deadline) {
            delay(40)
        }
        return request == generation.get()
    }

    private suspend fun playMp3(file: File, request: Long): Boolean {
        val player = MediaPlayer()
        val released = AtomicBoolean(false)
        fun release() {
            if (!released.compareAndSet(false, true)) return
            if (mediaPlayer === player) mediaPlayer = null
            runCatching { player.stop() }
            runCatching { player.reset() }
            runCatching { player.release() }
        }
        mediaPlayer = player
        val played: Boolean
        try {
            player.setAudioAttributes(attributes)
            player.setDataSource(file.absolutePath)
            played = suspendCancellableCoroutine { continuation ->
                player.setOnPreparedListener { prepared ->
                    if (request != generation.get()) {
                        continuation.cancel()
                    } else {
                        try {
                            prepared.start()
                        } catch (e: Exception) {
                            Log.w(TAG, "mp3 start failed: ${e.javaClass.simpleName}")
                            if (continuation.isActive) continuation.resume(false)
                        }
                    }
                }
                player.setOnCompletionListener {
                    if (continuation.isActive) continuation.resume(true)
                }
                player.setOnErrorListener { _, what, extra ->
                    Log.w(TAG, "mp3 error: $what/$extra")
                    if (continuation.isActive) continuation.resume(false)
                    true
                }
                continuation.invokeOnCancellation {
                    // MediaPlayer calls must run on the main thread.
                    main.post { release() }
                }
                player.prepareAsync()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "mp3 play failed: ${e.javaClass.simpleName}")
            return false
        } finally {
            release()
        }
        return played
    }

    /**
     * Starts streaming [pcm] on an [AudioTrack]. True means this call owns the
     * speaking flag until the write coroutine drains and finishes the track;
     * false means the caller must clear it, because nothing was started.
     */
    private fun playPcm(context: Context, pcm: ByteArray, request: Long): Boolean {
        if (request != generation.get()) return false
        val minBuffer = AudioTrack.getMinBufferSize(
            DeepSeekTtsClient.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) {
            Log.w(TAG, "pcm unsupported: $minBuffer")
            return false
        }
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(DeepSeekTtsClient.SAMPLE_RATE_HZ)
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
        } catch (e: Exception) {
            Log.w(TAG, "track create failed: ${e.javaClass.simpleName}")
            return false
        }
        if (audio.state != AudioTrack.STATE_INITIALIZED) {
            Log.w(TAG, "track not initialized: ${audio.state}")
            runCatching { audio.release() }
            return false
        }
        track = audio
        requestFocus(context)
        try {
            audio.play()
        } catch (e: Exception) {
            Log.w(TAG, "track play failed: ${e.javaClass.simpleName}")
            finish(audio)
            return false
        }
        scope.launch(Dispatchers.IO) {
            val complete = writePcm(audio, pcm, request)
            if (complete) waitForDrain(audio, pcm.size, request)
            withContext(Dispatchers.Main.immediate) {
                if (request == generation.get()) {
                    finish(audio)
                } else {
                    // stop() already paused and detached this track; the write
                    // coroutine owns the final release so release cannot race
                    // a blocking write.
                    runCatching { audio.release() }
                }
                endSpeaking(request)
            }
        }
        return true
    }

    private fun writePcm(audio: AudioTrack, pcm: ByteArray, request: Long): Boolean {
        var offset = 0
        while (offset < pcm.size) {
            if (request != generation.get()) return false
            val count = minOf(WRITE_CHUNK_BYTES, pcm.size - offset)
            val written = try {
                audio.write(pcm, offset, count)
            } catch (e: Exception) {
                Log.w(TAG, "pcm write failed: ${e.javaClass.simpleName}")
                return false
            }
            if (written <= 0) {
                Log.w(TAG, "pcm write stopped: $written")
                return false
            }
            offset += written
        }
        return true
    }

    private suspend fun waitForDrain(audio: AudioTrack, bytes: Int, request: Long) {
        val totalFrames = bytes / DeepSeekTtsClient.BYTES_PER_SAMPLE
        val durationMs = totalFrames * 1000L / DeepSeekTtsClient.SAMPLE_RATE_HZ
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
        appContext?.let { abandonFocus(it) }
    }

    private fun stopAudio() {
        cloudJob?.cancel()
        cloudJob = null
        // The playback coroutine owns the final release. Stopping here makes
        // cancellation immediate even before that coroutine resumes.
        runCatching { mediaPlayer?.stop() }
        val audio = track
        track = null
        audio?.let {
            // Do not release here: a write may be blocked in the playback
            // coroutine, which releases the track after it wakes up.
            runCatching { it.pause() }
            runCatching { it.flush() }
        }
        appContext?.let { abandonFocus(it) }
    }

    private fun requestFocus(context: Context): Boolean {
        // The round gate already holds a stronger focus. A second request would replace it
        // (and abandoning it at the end of the utterance would leave the round unprotected).
        if (QuizAudioGate.isActive() || focusHeld) return false
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { }
                .build()
            val granted = manager.requestAudioFocus(request) ==
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!granted) return false
            focusRequest = request
            focusHeld = true
        } else {
            @Suppress("DEPRECATION")
            val granted = manager.requestAudioFocus(
                null,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!granted) return false
            focusHeld = true
        }
        return true
    }

    /** Only release focus this player actually obtained; the round gate owns its own. */
    private fun abandonFocus(context: Context) {
        if (!focusHeld) return
        focusHeld = false
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { manager.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            manager.abandonAudioFocus(null)
        }
    }
}
