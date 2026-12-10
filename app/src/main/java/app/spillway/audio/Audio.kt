package app.spillway.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Records 16 kHz mono float PCM (what Whisper expects). Audio stays in memory and is discarded after
 * transcription – nothing is written to disk or sent anywhere.
 */
class AudioCapture(private val context: Context, private val maxSeconds: Int = 600) {
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level
    private val _seconds = MutableStateFlow(0)
    val seconds: StateFlow<Int> = _seconds
    private var record: AudioRecord? = null
    private var job: Job? = null
    private val chunks = ArrayList<FloatArray>()
    @Volatile private var total = 0

    fun hasPermission() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope): Boolean {
        if (!hasPermission() || record != null) return false
        val rate = 16_000
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (min <= 0) return false
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, maxOf(min, rate))
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
        synchronized(chunks) { chunks.clear(); total = 0 }
        record = r
        r.startRecording()
        job = scope.launch(Dispatchers.IO) {
            val buf = FloatArray(rate / 10)
            while (isActive) {
                val n = r.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                if (n <= 0) continue
                var sum = 0.0
                for (i in 0 until n) sum += buf[i] * buf[i]
                _level.value = (sqrt(sum / n) * 6).toFloat().coerceIn(0f, 1f)
                synchronized(chunks) { chunks += buf.copyOf(n); total += n }
                _seconds.value = total / rate
                if (total >= rate * maxSeconds) break
            }
        }
        return true
    }

    /** Stops and returns the recording. */
    fun stop(): FloatArray {
        job?.cancel(); job = null
        record?.let { runCatching { it.stop() }; it.release() }
        record = null
        _level.value = 0f
        synchronized(chunks) {
            val out = FloatArray(total)
            var p = 0
            for (c in chunks) { c.copyInto(out, p); p += c.size }
            chunks.clear(); total = 0
            return out
        }
    }

    fun cancel() { stop(); _seconds.value = 0 }
    val isRecording get() = record != null
}

/**
 * Fallback when no Whisper model is installed: Android's ON-DEVICE recogniser (never the cloud one).
 * Labelled in the UI as "Android speech recognition"; availability depends on the phone's language packs.
 */
class SystemRecognizer(private val context: Context) {
    sealed interface Event {
        data class Partial(val text: String) : Event
        data class Final(val text: String) : Event
        /** [silence] = nothing was heard (a pause), not a real failure. */
        data class Error(val message: String, val silence: Boolean = false) : Event
    }

    private var recognizer: SpeechRecognizer? = null

    fun isAvailable(): Boolean = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    /** Must be called on the main thread. */
    fun start(language: String?, onEvent: (Event) -> Unit) {
        stop()
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { onEvent(Event.Partial(it)) }
            }
            override fun onResults(results: Bundle?) {
                onEvent(Event.Final(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()))
            }
            override fun onError(error: Int) {
                val silence = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                onEvent(Event.Error(when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch anything"
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "Your phone has no offline speech pack for this language. Tap Type instead, or install Whisper in Settings › Models."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is needed"
                    else -> "Speech recognition error ($error)"
                }, silence))
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
        language?.let { intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
        r.startListening(intent)
    }

    fun finish() { recognizer?.stopListening() }
    fun stop() { recognizer?.destroy(); recognizer = null }
}

/**
 * Android's recogniser ends a session at the first pause. This keeps it listening – restarting after
 * each pause – until [finish] is called, then delivers everything heard once, joined as sentences
 * (which also gives the task splitter clear boundaries). All calls on the main thread.
 */
class ContinuousDictation(context: Context) {
    private val recognizer = SystemRecognizer(context)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val heard = mutableListOf<String>()
    private var stopRequested = false
    private var active = false
    private var language: String? = null
    private var onPartial: (String) -> Unit = {}
    private var onDone: (text: String, error: String?) -> Unit = { _, _ -> }
    private val giveUp = Runnable { complete(null) }

    fun isAvailable() = recognizer.isAvailable()
    val isActive get() = active

    fun start(language: String?, onPartial: (String) -> Unit, onDone: (text: String, error: String?) -> Unit) {
        cancel()
        this.language = language; this.onPartial = onPartial; this.onDone = onDone
        heard.clear(); stopRequested = false; active = true
        listen()
    }

    /** Stop listening and deliver what was heard. */
    fun finish() {
        if (!active) return
        stopRequested = true
        recognizer.finish()
        // If Stop lands between two listening sessions no final result comes: don't hang.
        main.postDelayed(giveUp, 2500)
    }

    /** Stop and discard. */
    fun cancel() {
        active = false; stopRequested = true; heard.clear()
        main.removeCallbacks(giveUp)
        recognizer.stop()
    }

    private fun listen() {
        recognizer.start(language) { ev ->
            if (!active) return@start
            when (ev) {
                is SystemRecognizer.Event.Partial -> onPartial((heard + ev.text).joinToString(" "))
                is SystemRecognizer.Event.Final -> {
                    if (ev.text.isNotBlank()) heard += ev.text.trim()
                    if (stopRequested) complete(null) else relisten()
                }
                is SystemRecognizer.Event.Error -> when {
                    ev.silence && !stopRequested -> relisten()   // a pause: keep listening
                    ev.silence -> complete(null)
                    else -> complete(ev.message)
                }
            }
        }
    }

    /** Restart outside the recogniser's own callback (it is destroyed and recreated). */
    private fun relisten() = main.post { if (active) { if (stopRequested) complete(null) else listen() } }

    private fun complete(error: String?) {
        if (!active) return
        active = false
        main.removeCallbacks(giveUp)
        recognizer.stop()
        val text = heard.filter { it.isNotBlank() }.joinToString(" ") { p -> p.trim().let { if (it.last() in ".!?") it else "$it." } }
        heard.clear()
        onDone(text, error)
    }
}
