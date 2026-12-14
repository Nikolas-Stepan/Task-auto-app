package app.spillway.entry

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import app.spillway.ui.MainActivity
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * "Share to Spillway": text, links and screenshots from any app. Screenshots are read on the phone with the
 * bundled text recogniser (no image leaves the device). The words land in the capture screen for a look
 * before anything is filed – nothing is saved from here directly.
 */
class ShareActivity : Activity() {
    companion object {
        const val EXTRA_SHARED_TEXT = "app.spillway.SHARED_TEXT"
        const val MAX_CHARS = 4000
    }

    private val scope: CoroutineScope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scope.launch {
            val text = runCatching { collect(intent) }.getOrNull().orEmpty().trim()
            if (text.isBlank()) {
                Toast.makeText(this@ShareActivity, "Nothing readable to file there", Toast.LENGTH_SHORT).show()
            } else {
                if (text.length > MAX_CHARS) Toast.makeText(this@ShareActivity, "Using the first $MAX_CHARS characters", Toast.LENGTH_LONG).show()
                startActivity(
                    Intent(this@ShareActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        .putExtra(EXTRA_SHARED_TEXT, text.take(MAX_CHARS)),
                )
            }
            finish()
        }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private suspend fun collect(intent: Intent): String {
        val parts = mutableListOf<String>()
        intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() }?.let(parts::add)
        intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }?.let { t -> if (t !in parts) parts += t }
        for (uri in images(intent).filter { it.scheme == "content" }) recognise(uri)?.takeIf { it.isNotBlank() }?.let(parts::add)
        return parts.joinToString("\n")
    }

    private fun images(intent: Intent): List<Uri> {
        if (intent.type?.startsWith("image/") != true) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(stream(intent))
            Intent.ACTION_SEND_MULTIPLE -> streams(intent).take(5)
            else -> emptyList()
        }
    }

    @Suppress("DEPRECATION")
    private fun stream(i: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streams(i: Intent): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()

    private suspend fun recognise(uri: Uri): String? {
        val image = withContext(Dispatchers.IO) { runCatching { InputImage.fromFilePath(this@ShareActivity, uri) }.getOrNull() } ?: return null
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            suspendCancellableCoroutine { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { cont.resume(it.text) }
                    .addOnFailureListener { cont.resume(null) }
            }
        } finally {
            recognizer.close()
        }
    }
}
