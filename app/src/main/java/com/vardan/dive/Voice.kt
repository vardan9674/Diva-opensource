package com.vardan.dive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Always-on listening while the mic is on (Skydive-style: talk while it works).
 * Pauses itself while speaking so it doesn't hear its own voice.
 */
class Voice(private val svc: AgentService) : RecognitionListener, TextToSpeech.OnInitListener {
    private val main = Handler(Looper.getMainLooper())
    private var sr: SpeechRecognizer? = null
    private val tts = TextToSpeech(svc, this)
    private var ttsReady = false
    @Volatile private var speaking = false
    @Volatile var listening = false
        private set
    private var misses = 0

    private fun ui(f: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) f() else main.post(f) }

    fun start() = ui {
        if (svc.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            svc.overlay.status("Mic permission missing — open the Dive app to grant it.")
            svc.overlay.openInput()
            return@ui
        }
        if (!SpeechRecognizer.isRecognitionAvailable(svc)) {
            svc.overlay.status("No speech recognizer on this phone — use ⌨.")
            svc.overlay.openInput()
            return@ui
        }
        listening = true
        misses = 0
        svc.overlay.setMic(true)
        svc.overlay.status("Listening…")
        svc.agent.warm()
        begin()
    }

    fun stop() = ui {
        listening = false
        sr?.cancel()
        svc.overlay.setMic(false)
        if (!svc.agent.running) svc.overlay.status("Mic off")
    }

    private fun begin() {
        if (!listening || speaking) return
        if (sr == null) sr = SpeechRecognizer.createSpeechRecognizer(svc).also { it.setRecognitionListener(this) }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
        }
        try { sr?.startListening(i) } catch (_: Exception) { restart(500) }
    }

    private fun restart(ms: Long) = main.postDelayed({ begin() }, ms)

    // ---------- RecognitionListener ----------
    override fun onResults(b: Bundle?) {
        val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
        if (!t.isNullOrEmpty()) { misses = 0; svc.submit(t) }
        restart(80)
    }

    override fun onPartialResults(b: Bundle?) {
        val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        if (!t.isNullOrBlank()) svc.overlay.status("🗣 $t")
    }

    override fun onError(error: Int) {
        if (!listening) return
        when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> { stop(); return }
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> {
                sr?.destroy(); sr = null; restart(400); return
            }
            SpeechRecognizer.ERROR_NO_MATCH -> {
                // Heard something but couldn't make it out: offer the keyboard after a couple of misses.
                if (++misses >= 2 && !svc.agent.running) {
                    svc.overlay.status("Didn't catch that — say it again or type it.")
                    svc.overlay.openInput()
                    misses = 0
                }
            }
        }
        restart(250)
    }

    override fun onReadyForSpeech(p: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rms: Float) {}
    override fun onBufferReceived(b: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(t: Int, p: Bundle?) {}

    // ---------- speech out ----------
    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        ttsReady = true
        tts.language = Locale.US
        tts.setSpeechRate(1.12f)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { main.post { speaking = false; begin() } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { main.post { speaking = false; begin() } }
        })
    }

    fun say(text: String) = ui {
        if (!Prefs.speak || !ttsReady || text.isBlank()) return@ui
        speaking = true
        sr?.cancel()
        if (tts.speak(text.take(400), TextToSpeech.QUEUE_FLUSH, null, "d" + System.nanoTime()) == TextToSpeech.ERROR) {
            speaking = false; begin()
        }
    }

    fun shutdown() = ui {
        listening = false
        sr?.destroy(); sr = null
        tts.stop(); tts.shutdown()
    }
}
