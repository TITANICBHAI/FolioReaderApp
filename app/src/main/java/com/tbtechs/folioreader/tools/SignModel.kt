package com.tbtechs.folioreader.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.engine.PdfEdit
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.pdfkit.Placement
import com.tbtechs.folioreader.pdfkit.addPicture
import com.tbtechs.folioreader.pdfkit.shownHeight
import com.tbtechs.folioreader.pdfkit.shownWidth
import com.tbtechs.folioreader.pdfkit.StampKind
import com.tbtechs.folioreader.pdfkit.stampPicture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date

data class SignChoice(
    /** Which page is signed; -1 for the last one. */
    val page: Int = -1,
    /** The middle of the signature on the shown page, as parts of its width and height from the top left. */
    val x: Float = 0.7f,
    val y: Float = 0.85f,
    /** How wide the signature is, as a part of the page's width. */
    val width: Float = 0.3f,
    val dated: Boolean = false,
    val ink: Ink = Ink.BLACK,
) {
    fun pageOf(count: Int): Int = if (page < 0) count - 1 else page.coerceIn(0, count - 1)
}

/** Puts a picture of a signature on one page of a PDF. It is not a certificate-based digital signature. */
class SignModel(application: Application) : PdfEditModel<SignChoice>(application, SignChoice()) {
    /** The signature is kept in the app's own storage, to be used again. */
    private val kept: File get() = File(context.filesDir, "signature.png")

    private val signatureState = MutableStateFlow<Bitmap?>(null)
    val signature: StateFlow<Bitmap?> get() = signatureState

    private val previews = Mutex()

    init {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                if (kept.isFile) BitmapFactory.decodeFile(kept.path) else null
            }
            if (signatureState.value == null) signatureState.value = saved
        }
    }

    fun use(bitmap: Bitmap) {
        signatureState.value = bitmap
        viewModelScope.launch(Dispatchers.IO) {
            try {
                kept.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } catch (e: IOException) {
                // It is still used for this file; it just has to be made again next time.
                kept.delete()
            }
        }
    }

    fun forgetSignature() {
        signatureState.value = null
        kept.delete()
    }

    /** Reads a photo of a signature; false when no ink could be found in it. */
    suspend fun usePhoto(uri: Uri): Boolean {
        val found = withContext(Dispatchers.IO) {
            try {
                Signature.photographed(context, uri)
            } catch (e: IOException) {
                null
            } catch (e: RuntimeException) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        } ?: return false
        use(found)
        return true
    }

    /** A picture of page [index] of the chosen file, [width] pixels wide, or null if it can't be drawn. */
    suspend fun preview(chosen: Picked.Ready, index: Int, width: Int): Bitmap? = previews.withLock {
        withContext(Dispatchers.IO) {
            try {
                DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
                    val height = (width * file.height(index) / file.width(index)).toInt().coerceIn(1, width * 4)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    PdfException.check(file.render(index, bitmap, 0, 0, width, height))
                    bitmap
                }
            } catch (e: IOException) {
                null
            } catch (e: RuntimeException) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        }
    }

    /** What goes on the page: the signature, with today's date under it when asked for. */
    fun stamp(signature: Bitmap, choice: SignChoice): Bitmap =
        if (choice.dated) {
            Signature.dated(signature, DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date()), choice.ink)
        } else {
            signature
        }

    fun sign(name: String) {
        val wanted = choice.value
        val mine = signatureState.value
        start { chosen, progress ->
            if (mine == null) return@start Work.Failed("Make your signature first.")
            val picture = stamp(mine, wanted)
            val width = picture.width
            val height = picture.height
            val pixels = IntArray(width * height)
            picture.getPixels(pixels, 0, width, 0, 0, width, height)
            val rgb = ByteArray(width * height * 3)
            val alpha = ByteArray(width * height)
            for (i in pixels.indices) {
                alpha[i] = (pixels[i] ushr 24).toByte()
                rgb[i * 3] = (pixels[i] shr 16).toByte()
                rgb[i * 3 + 1] = (pixels[i] shr 8).toByte()
                rgb[i * 3 + 2] = pixels[i].toByte()
            }
            withSource(chosen) { file, folder ->
                val result = File(folder, "result.pdf")
                PdfEdit.edit(file, folder, result) {
                    val image = addPicture(width, height, rgb, alpha)
                    stampPicture(intArrayOf(wanted.pageOf(chosen.pages)), image, StampKind.SIGNATURE) { page ->
                        val across = page.shownWidth
                        val up = page.shownHeight
                        val wide = across * wanted.width
                        Placement(across * wanted.x, up * (1 - wanted.y), wide, wide * height / width)
                    }
                }
                progress.stopIfCancelled()
                Work.Done(publish(result, name), if (chosen.encrypted) "The new file has no password." else null)
            }
        }
    }
}
