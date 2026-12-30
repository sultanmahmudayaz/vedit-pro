package com.sultan.aiaagent.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.sultan.aiaagent.data.tr
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class VoiceState(val listening: Boolean = false, val speaking: Boolean = false, val partial: String = "", val level: Float = 0f, val error: String? = null)

/**
 * Speech in and out for a visible screen. Listening starts only through [listen] and ends after one utterance; the owner
 * must call [release] when its screen goes away. All calls happen on the main thread.
 */
class Voice(private val context: Context) {
    private val mutable = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> = mutable.asStateFlow()
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pending: (() -> Unit)? = null
    private var afterSpeech: (() -> Unit)? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    val available get() = SpeechRecognizer.isRecognitionAvailable(context)

    fun listen(language: String, onResult: (String) -> Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return fail(tr("Microphone permission is off.", "মাইক্রোফোনের অনুমতি নেই।"))
        if (!available) return fail(tr("No speech recognition service is installed. Install or enable the Google app.", "ভয়েস শনাক্তকরণ সেবা নেই। Google অ্যাপ ইনস্টল বা চালু করুন।"))
        stopSpeaking()
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) = mutable.update { it.copy(listening = true, error = null, partial = "") }
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rms: Float) = mutable.update { it.copy(level = (rms / 10f).coerceIn(0f, 1f)) }
                override fun onBufferReceived(b: ByteArray?) = Unit
                override fun onEndOfSpeech() = mutable.update { it.copy(level = 0f) }
                override fun onError(code: Int) = fail(message(code))
                override fun onResults(b: Bundle?) {
                    val text = b.best()
                    mutable.update { it.copy(listening = false, partial = text, level = 0f) }
                    if (text.isNotBlank()) onResult(text)
                }
                override fun onPartialResults(b: Bundle?) { b.best().let { t -> if (t.isNotBlank()) mutable.update { it.copy(partial = t) } } }
                override fun onEvent(type: Int, p: Bundle?) = Unit
            })
            startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language).putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName),
            )
        }
        mutable.update { it.copy(listening = true, error = null, partial = "") }
    }

    private fun Bundle?.best() = this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private fun fail(m: String?) = mutable.update { it.copy(listening = false, level = 0f, error = m) }

    private fun message(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> tr("I did not hear anything. Try again.", "কিছু শুনতে পাইনি। আবার বলুন।")
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> tr("Speech recognition needs the internet for this language.", "এই ভাষায় ভয়েস শনাক্ত করতে ইন্টারনেট লাগে।")
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> tr("The microphone is not allowed.", "মাইক্রোফোনের অনুমতি নেই।")
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> tr("Speech recognition is busy. Try again.", "ভয়েস সেবা ব্যস্ত। আবার চেষ্টা করুন।")
        12, 13 -> tr("This language is not supported by the phone's speech service.", "ফোনের ভয়েস সেবায় এই ভাষা নেই।")
        else -> tr("Speech recognition failed ($code).", "ভয়েস শনাক্ত করা যায়নি ($code)।")
    }

    /** Ends push-to-talk and processes what was said. */
    fun finishListening() { recognizer?.stopListening() }

    fun cancelListening() { recognizer?.cancel(); mutable.update { it.copy(listening = false, level = 0f) } }

    fun speak(text: String, onDone: () -> Unit = {}) {
        val plain = text.replace(Regex("[*_`#>]"), "").replace(Regex("https?://\\S+"), "").trim()
        if (plain.isEmpty()) return onDone()
        val start = {
            val engine = tts!!
            val locale = if (plain.any { it in '\u0980'..'\u09FF' }) Locale("bn", "BD") else Locale.US
            if (engine.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) {
                mutable.update { it.copy(error = tr("No voice is installed for ${locale.displayLanguage}. Add one in the phone's text-to-speech settings.", "ফোনে ${locale.displayLanguage} ভয়েস নেই। টেক্সট-টু-স্পিচ সেটিংসে যোগ করুন।")) }
                onDone()
            } else {
                afterSpeech = onDone
                mutable.update { it.copy(speaking = true) }
                val parts = plain.chunked(TextToSpeech.getMaxSpeechInputLength() - 100)
                parts.forEachIndexed { i, p -> engine.speak(p, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, if (i == parts.lastIndex) "last" else "part") }
            }
        }
        if (ttsReady) return start()
        pending = start
        if (tts == null) tts = TextToSpeech(context) { status ->
            main.post {
                if (status == TextToSpeech.SUCCESS && tts != null) { ttsReady = true; tts!!.setOnUtteranceProgressListener(progress); pending?.invoke() }
                else { tts = null; fail(tr("Text-to-speech is not available on this phone.", "এই ফোনে টেক্সট-টু-স্পিচ নেই।")); onDone() }
                pending = null
            }
        }
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(id: String?) = Unit
        override fun onDone(id: String?) { if (id == "last") main.post(::ended) }
        @Deprecated("Deprecated in Java") override fun onError(id: String?) { main.post(::ended) }
        override fun onStop(id: String?, interrupted: Boolean) { main.post { mutable.update { it.copy(speaking = false) } } }
    }

    private fun ended() { mutable.update { it.copy(speaking = false) }; afterSpeech?.also { afterSpeech = null }?.invoke() }

    fun stopSpeaking() { afterSpeech = null; pending = null; tts?.stop(); mutable.update { it.copy(speaking = false) } }

    fun release() {
        stopSpeaking()
        recognizer?.destroy(); recognizer = null
        tts?.shutdown(); tts = null; ttsReady = false
        mutable.value = VoiceState()
    }
}
