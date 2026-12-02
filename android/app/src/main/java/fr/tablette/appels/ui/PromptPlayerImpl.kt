package fr.tablette.appels.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import fr.tablette.appels.core.PromptPlayer
import java.io.File
import java.util.Locale

/**
 * Plays the parent's recorded prompt when the file exists, otherwise French text-to-speech.
 *
 * - Only one prompt at a time: a new play() interrupts the previous one.
 * - onDone runs on the main thread when the prompt finishes or fails. It is NOT called
 *   when the prompt is interrupted by stop() or by another play().
 * - Text-to-speech is initialised once; text asked before it is ready is queued.
 * - Nothing is recorded and the spoken text is never logged.
 */
class PromptPlayerImpl(context: Context) : PromptPlayer {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    // All fields below are only touched on the main thread.
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsFailed = false
    private var player: MediaPlayer? = null

    /** Incremented by every play() and stop(): callbacks from an older prompt are ignored. */
    private var generation = 0
    private var currentOnDone: (() -> Unit)? = null
    private var pendingText: String? = null

    init {
        onMain { initTts() }
    }

    override fun play(path: String?, fallbackText: String, onDone: () -> Unit) {
        onMain {
            stopInternal()
            val gen = generation
            currentOnDone = onDone
            if (path != null && playFile(path, gen)) return@onMain
            speakOrQueue(fallbackText, gen)
        }
    }

    override fun stop() {
        onMain { stopInternal() }
    }

    /** Frees the text-to-speech engine. The player cannot be used afterwards. */
    fun release() {
        onMain {
            stopInternal()
            try {
                tts?.shutdown()
            } catch (e: Exception) {
                Log.w(TAG, "TTS shutdown failed", e)
            }
            tts = null
            ttsReady = false
            ttsFailed = true
        }
    }

    // ---------------------------------------------------------------------
    // Recorded prompt
    // ---------------------------------------------------------------------

    private fun playFile(path: String, gen: Int): Boolean {
        val file = File(path)
        if (!file.isFile) return false
        val mp = MediaPlayer()
        return try {
            mp.setAudioAttributes(attributes)
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { finish(gen) }
            mp.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "Recorded prompt error ($what/$extra)")
                finish(gen)
                true
            }
            mp.prepare()
            mp.start()
            player = mp
            true
        } catch (e: Exception) {
            Log.w(TAG, "Cannot play recorded prompt, using text-to-speech", e)
            try {
                mp.release()
            } catch (_: Exception) {
            }
            false
        }
    }

    private fun releasePlayer() {
        val mp = player ?: return
        player = null
        try {
            mp.setOnCompletionListener(null)
            mp.setOnErrorListener(null)
            if (mp.isPlaying) mp.stop()
        } catch (_: Exception) {
        }
        try {
            mp.release()
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------------
    // Text-to-speech
    // ---------------------------------------------------------------------

    private fun initTts() {
        try {
            // Le callback peut arriver pendant le constructeur : on le repasse sur le fil principal.
            tts = TextToSpeech(app) { status -> main.post { onTtsInit(status) } }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot create text-to-speech", e)
            ttsFailed = true
        }
    }

    private fun onTtsInit(status: Int) {
        val engine = tts
        if (status != TextToSpeech.SUCCESS || engine == null) {
            Log.w(TAG, "Text-to-speech unavailable (status=$status)")
            ttsFailed = true
            if (pendingText != null) {
                pendingText = null
                finish(generation)
            }
            return
        }
        val lang = engine.setLanguage(Locale.FRANCE)
        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
            Log.w(TAG, "French voice not installed (result=$lang)")
        }
        engine.setSpeechRate(0.9f) // un peu plus lent pour une enfant de 4 ans
        engine.setAudioAttributes(attributes)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                main.post { onUtteranceFinished(utteranceId) }
            }

            // Seule methode d'erreur abstraite ; onError(id, code) l'appelle par defaut.
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(utteranceId: String?) {
                main.post { onUtteranceFinished(utteranceId) }
            }
        })
        ttsReady = true
        val text = pendingText
        pendingText = null
        if (text != null) speak(text, generation)
    }

    private fun speakOrQueue(text: String, gen: Int) {
        when {
            ttsFailed -> main.post { finish(gen) } // pas de voix : on n'attend pas
            !ttsReady -> pendingText = text
            else -> speak(text, gen)
        }
    }

    private fun speak(text: String, gen: Int) {
        val result = try {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_PREFIX + gen)
        } catch (e: Exception) {
            Log.w(TAG, "TTS speak failed", e)
            TextToSpeech.ERROR
        }
        if (result != TextToSpeech.SUCCESS) main.post { finish(gen) }
    }

    private fun onUtteranceFinished(utteranceId: String?) {
        val gen = utteranceId?.removePrefix(UTTERANCE_PREFIX)?.toIntOrNull() ?: return
        finish(gen)
    }

    // ---------------------------------------------------------------------

    private fun finish(gen: Int) {
        if (gen != generation) return
        releasePlayer()
        val callback = currentOnDone
        currentOnDone = null
        try {
            callback?.invoke()
        } catch (e: Exception) {
            Log.e(TAG, "onDone callback failed", e)
        }
    }

    private fun stopInternal() {
        generation++
        currentOnDone = null
        pendingText = null
        releasePlayer()
        if (ttsReady) {
            try {
                tts?.stop()
            } catch (_: Exception) {
            }
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private companion object {
        const val TAG = "Tablette/Prompts"
        const val UTTERANCE_PREFIX = "prompt-"
    }
}
