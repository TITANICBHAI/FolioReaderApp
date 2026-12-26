package com.tbtechs.folioreader

import com.tbtechs.folioreader.tools.NewFormat
import com.tbtechs.folioreader.tools.ResizeChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ResizeChoiceTest {
    @Test
    fun theOtherSideFillsIn() {
        val choice = ResizeChoice().withWidth("200")
        assertEquals("200" to "100", choice.boxes(400, 200))
        assertEquals("600" to "300", choice.withHeight("300").boxes(400, 200))
        assertEquals("", choice.withHeight("300").width)
    }

    @Test
    fun withTheShapeFreeBothSidesStayAsTyped() {
        val choice = ResizeChoice(keepShape = false).withWidth("200").withHeight("230")
        assertEquals("200" to "230", choice.boxes(400, 200))
        // Keeping the shape again holds on to the width and lets the height follow.
        assertEquals("200" to "100", choice.withShapeKept(true).boxes(400, 200))
    }

    @Test
    fun onlySomeFormatsCanBeGrown() {
        assertNull(ResizeChoice(format = NewFormat.PNG, atLeast = "50").problem)
        assertNotNull(ResizeChoice(format = NewFormat.GIF, atLeast = "50").problem)
    }
}
