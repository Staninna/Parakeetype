package org.schabi.parakeetype.bubble

import org.junit.Assert.assertEquals
import org.junit.Test

class TextSpliceTest {

    @Test
    fun `empty field takes the transcript as is`() {
        assertEquals("Hello there.", pieceFor("", "", " Hello there. "))
    }

    @Test
    fun `appends with a space after a word`() {
        assertEquals(" How are you?", pieceFor("Hi Stan.", "", "How are you?"))
    }

    @Test
    fun `no extra space after existing whitespace`() {
        assertEquals("How", pieceFor("Hi Stan. ", "", "How"))
        assertEquals("How", pieceFor("Hi Stan.\u00A0", "", "How"))
    }

    @Test
    fun `inserting in the middle adds spaces on both sides`() {
        assertEquals(" two", pieceFor("one", " three", "two"))
        assertEquals("two ", pieceFor("one ", "three", "two"))
    }

    @Test
    fun `punctuation attaches to the previous word`() {
        assertEquals(",", pieceFor("wait", " what", ","))
    }

    @Test
    fun `no space after an opening bracket or before a closing one`() {
        assertEquals("note", pieceFor("(", ")", "note"))
    }

    @Test
    fun `blank transcript is nothing`() {
        assertEquals("", pieceFor("abc", "def", "   "))
    }

    @Test
    fun `a selection is an ordered range`() {
        assertEquals(4..7, selectionRange(13, 4, 7))
        assertEquals(4..7, selectionRange(13, 7, 4))
    }

    @Test
    fun `an unknown selection is the end of the text`() {
        assertEquals(3..3, selectionRange(3, -1, -1))
        assertEquals(3..3, selectionRange(3, 10, 10))
    }

    @Test
    fun `field text is the text while the field has a caret`() {
        assertEquals("Hello", fieldText("Hello", showingHint = false, selStart = 5, selEnd = 5))
    }

    @Test
    fun `field text of a field showing its hint is empty`() {
        assertEquals("", fieldText("Message", showingHint = true, selStart = 0, selEnd = 0))
    }

    @Test
    fun `text without a caret is a leaked placeholder`() {
        assertEquals("", fieldText("Message", showingHint = false, selStart = -1, selEnd = -1))
    }

    @Test
    fun `text equal to a hint still counts when it has a caret`() {
        assertEquals("Search", fieldText("Search", showingHint = false, selStart = 6, selEnd = 6))
    }

    @Test
    fun `missing text is empty`() {
        assertEquals("", fieldText(null, showingHint = false, selStart = 0, selEnd = 0))
    }
}
