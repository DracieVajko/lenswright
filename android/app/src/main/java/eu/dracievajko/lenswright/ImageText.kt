package eu.dracievajko.lenswright

import android.content.Context
import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

/**
 * ML Kit text recognition for screenshot/photo attachments. The bundled Latin
 * model runs offline and keeps the 1.25 GB Xiaomi OCR model out of chat.
 */
object ImageText {
    fun recognize(ctx: Context, bitmap: Bitmap): String {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val result = Tasks.await(recognizer.process(image), 20, TimeUnit.SECONDS)
            result.text.trim()
        } finally {
            runCatching { recognizer.close() }
        }
    }
}
