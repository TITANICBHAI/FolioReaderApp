package com.tbtechs.folioreader

import com.tbtechs.folioreader.viewer.SearchableText
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchableTextTest {
    private fun hits(source: String, typed: String): List<String> =
        SearchableText.of(source).find(SearchableText.query(typed)).map { source.substring(it) }

    @Test
    fun ignoresCaseAndAccents() {
        assertEquals(listOf("Café", "CAFÉ"), hits("Café and CAFÉ", "cafe"))
        assertEquals(listOf("café"), hits("a café here", "café"))
        assertEquals(listOf("naïve"), hits("so naïve", "naive"))
    }

    @Test
    fun matchesLigaturesQuotesAndDashes() {
        assertEquals(listOf("ﬁle"), hits("the ﬁle", "file"))
        assertEquals(listOf("“quoted” – text"), hits("a “quoted” – text", "\"quoted\" - text"))
    }

    @Test
    fun joinsWordsBrokenAtLineEnds() {
        assertEquals(listOf("exam-\nple"), hits("an exam-\nple", "example"))
        assertEquals(listOf("exam\u0002\nple"), hits("an exam\u0002\nple", "example"))
        assertEquals(listOf("two\nwords"), hits("two\nwords", "two words"))
        // A real hyphen before a capital stays.
        assertEquals(emptyList<String>(), hits("north-\nSouth", "northsouth"))
    }

    @Test
    fun keepsMarksOfOtherScripts() {
        assertEquals(listOf("कि"), hits("किताब", "कि"))
        assertEquals(emptyList<String>(), hits("काम", "कि"))
    }

    @Test
    fun handlesEmptyAndMissing() {
        assertEquals(emptyList<String>(), hits("abc", "   "))
        assertEquals(emptyList<String>(), hits("", "a"))
        assertEquals(listOf("aa", "aa"), hits("aaaa", "aa"))
    }
}
