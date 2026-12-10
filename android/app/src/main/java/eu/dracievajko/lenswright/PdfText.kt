package eu.dracievajko.lenswright

import android.content.Context
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

/** PDF text-layer extraction for chat attachments. */
object PdfText {
    const val MAX_BYTES = 64 * 1024 * 1024

    fun extract(ctx: Context, bytes: ByteArray): String {
        require(bytes.size <= MAX_BYTES) { "PDF is larger than 64 MB" }
        PDFBoxResourceLoader.init(ctx.applicationContext)
        PDDocument.load(bytes).use { doc ->
            if (doc.isEncrypted) throw IllegalArgumentException("encrypted PDF is not supported")
            val stripper = PDFTextStripper()
            stripper.sortByPosition = true
            return stripper.getText(doc).trim()
        }
    }
}
