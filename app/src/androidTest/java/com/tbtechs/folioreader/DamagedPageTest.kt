package com.tbtechs.folioreader

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.canvas.CanvasDocument
import com.tbtechs.folioreader.doc.canvas.CanvasPage
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/** A page that can't be built is shown as a blank page that says so, where the reader will see it. */
@RunWith(AndroidJUnit4::class)
class DamagedPageTest {
    private val broken = object : CanvasDocument() {
        override val kind = DocKind.TEXT
        override val pageCount = 1
        override fun pageWidth(page: Int) = 600f
        override fun pageHeight(page: Int) = 400f
        override fun buildPage(page: Int): CanvasPage = throw IOException("broken on purpose")
    }

    @Test
    fun theNoticeIsWrittenAcrossTheMiddle() {
        val bitmap = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
        assertTrue(broken.render(0, bitmap, 0, 0, 600, 400))
        var left = 600
        var right = -1
        var top = 400
        var bottom = -1
        for (y in 0 until 400) {
            for (x in 0 until 600) {
                if (bitmap.getPixel(x, y) == Color.WHITE) continue
                left = minOf(left, x)
                right = maxOf(right, x)
                top = minOf(top, y)
                bottom = maxOf(bottom, y)
            }
        }
        broken.close()
        val seen = "ink from $left,$top to $right,$bottom"
        assertTrue("nothing readable was written: $seen", right - left > 200)
        assertTrue("not across the middle: $seen", left < 300 && right > 300 && top > 150 && bottom < 250)
    }
}
