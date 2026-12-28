package org.schabi.parakeetype.bubble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A text field as another app has it: text, a selection, and a word the keyboard is still typing. */
private class FakeField(text: String, var start: Int = text.length, var end: Int = start) {
    var text = text
    /** The half-typed word's range, which a keyboard replaces with every letter. */
    var composing: IntRange? = null
    /** Reports its placeholder as text without a cursor to screen readers. */
    var leakedHint: String? = null
    var ignoresTyping = false
    var hasFocus = true
    var takesSetText = true
    var filter: (String) -> String = { it }
    val howWritten = mutableListOf<String>()

    fun put(insert: CharSequence) {
        text = text.substring(0, start) + insert + text.substring(end)
        start += insert.length
        end = start
    }

    /** The user types or taps meanwhile. */
    fun type(letters: String) = put(letters)
    fun moveCursor(to: Int) { start = to; end = to }
}

/** Behaves like Android's input connection of an accessibility service. */
private class FakeTyping(private val field: FakeField, private val knowsCursor: Boolean = true) : FieldEditor {
    override val needsReadBack get() = true

    override fun read(before: Int): FieldState? = with(field) {
        if (!hasFocus) return null
        FieldState(text.substring(0, start).takeLast(before), text.substring(start, end), text.substring(end).take(50),
            start.takeIf { knowsCursor })
    }

    override fun replace(state: FieldState, deleteBefore: Int, text: CharSequence): Boolean {
        if (field.ignoresTyping) return true
        field.composing = null
        if (deleteBefore > 0) field.start -= deleteBefore
        field.put(field.filter(text.toString()))
        field.howWritten += "typed"
        return true
    }
}

/** Behaves like ACTION_SET_TEXT on an accessibility node. */
private class FakeSetText(private val field: FakeField) : FieldEditor {
    override fun read(before: Int): FieldState? = with(field) {
        if (!takesSetText) return null
        val shown = if (text.isEmpty() && leakedHint != null) leakedHint else text
        val caret = if (text.isEmpty() && leakedHint != null) -1 else start
        val real = fieldText(shown, false, caret, if (caret < 0) -1 else end).toString()
        val selection = selectionRange(real.length, caret, if (caret < 0) -1 else end)
        FieldState(real.substring(0, selection.first), real.substring(selection.first, selection.last), real.substring(selection.last))
    }

    override fun replace(state: FieldState, deleteBefore: Int, text: CharSequence): Boolean {
        val start = state.before.dropLast(deleteBefore) + text
        field.text = start + state.after
        field.moveCursor(start.length)
        field.composing = null
        field.howWritten += "set"
        return true
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DictationWriterTest {

    private fun writer(field: FakeField) = DictationWriter(listOf(FakeTyping(field), FakeSetText(field)))

    /** Dictates [sentences] into [field], expects [result], then taps the cross. */
    private fun dictateAndTakeBack(field: FakeField, vararg sentences: String, result: String) = runTest {
        val before = field.text
        val writer = writer(field)
        for (sentence in sentences) assertTrue(writer.insert(sentence))
        assertEquals(result, field.text)
        assertTrue(writer.undo())
        assertEquals(before, field.text)
    }

    @Test
    fun `an empty field`() {
        val field = FakeField("")
        dictateAndTakeBack(field, "Hello there.", "How are you?", result = "Hello there. How are you?")
        assertEquals(0, field.start)
    }

    @Test
    fun `text before and after the cursor`() {
        val field = FakeField("Dear Ann, see you soon.", start = 9)
        dictateAndTakeBack(field, "thanks.", "It was fun.", result = "Dear Ann, thanks. It was fun. see you soon.")
        assertEquals(9, field.start)
    }

    @Test
    fun `right in front of a word`() =
        dictateAndTakeBack(FakeField("one three", 4), "two", "and a half", result = "one two and a half three")

    @Test
    fun `a selection that is replaced comes back`() =
        dictateAndTakeBack(FakeField("one XXX three", 4, 7), "two", "and more", result = "one two and more three")

    @Test
    fun `a word half typed in the keyboard is finished, not replaced`() {
        val field = FakeField("I am hun").apply { composing = 5..8 }
        dictateAndTakeBack(field, "or so.", result = "I am hun or so.")
        assertEquals(null, field.composing)
    }

    @Test
    fun `a placeholder that is reported as text`() {
        val typed = FakeField("").apply { leakedHint = "Message" }
        dictateAndTakeBack(typed, "Hello.", result = "Hello.")
        val set = FakeField("").apply { leakedHint = "Message"; ignoresTyping = true }
        dictateAndTakeBack(set, "Hello.", "Bye.", result = "Hello. Bye.")
    }

    @Test
    fun `a web page that turns spaces into non-breaking ones`() {
        val field = FakeField("one\u00A0three", 4).apply { filter = { it.replace(' ', '\u00A0') } }
        dictateAndTakeBack(field, "two", "and more", result = "one\u00A0two\u00A0and\u00A0more\u00A0three")
    }

    @Test
    fun `a field that does not say where its cursor is`() = runTest {
        val field = FakeField("one three", 3)
        val writer = DictationWriter(listOf(FakeTyping(field, knowsCursor = false)))
        assertTrue(writer.insert("two"))
        assertEquals("one two three", field.text)
        assertTrue(writer.undo())
        assertEquals("one three", field.text)
    }

    @Test
    fun `a field that ignores typing gets its whole text set`() {
        val field = FakeField("Hi Ann.").apply { ignoresTyping = true }
        dictateAndTakeBack(field, "Hello.", "Bye.", result = "Hi Ann. Hello. Bye.")
        assertEquals(listOf("set", "set", "set"), field.howWritten)
    }

    @Test
    fun `normal fields never get their whole text set`() {
        val field = FakeField("Hi Ann.")
        dictateAndTakeBack(field, "Hello.", "Bye.", result = "Hi Ann. Hello. Bye.")
        assertEquals(listOf("typed", "typed", "typed"), field.howWritten)
    }

    @Test
    fun `a field that takes nothing says so and stays as it is`() = runTest {
        val field = FakeField("Hi").apply { ignoresTyping = true; takesSetText = false }
        val writer = writer(field)
        assertFalse(writer.insert("Hello."))
        assertFalse(writer.hasWritten)
        assertTrue(writer.undo())
        assertEquals("Hi", field.text)
    }

    @Test
    fun `a sentence still reaches the field after the focus has moved on`() = runTest {
        val field = FakeField("")
        val writer = writer(field)
        writer.insert("Hello.")
        field.hasFocus = false
        assertTrue(writer.insert("Bye."))
        assertEquals("Hello. Bye.", field.text)
        assertTrue(writer.undo())
        assertEquals("", field.text)
    }

    @Test
    fun `a sentence is not written twice when the focus moves right after it`() = runTest {
        val field = FakeField("Hi.")
        val typing = object : FieldEditor by FakeTyping(field) {
            override val needsReadBack get() = true
            override fun replace(state: FieldState, deleteBefore: Int, text: CharSequence): Boolean =
                FakeTyping(field).replace(state, deleteBefore, text).also { field.hasFocus = false }
        }
        val writer = DictationWriter(listOf(typing, FakeSetText(field)))
        assertTrue(writer.insert("Hello."))
        assertEquals("Hi. Hello.", field.text)
        assertTrue(writer.undo())
        assertEquals("Hi.", field.text)
    }

    @Test
    fun `a slow field is waited for`() = runTest {
        val field = FakeField("Hi.")
        val scope: TestScope = this
        val slow = object : FieldEditor by FakeTyping(field) {
            override val needsReadBack get() = true
            var arrives = Long.MAX_VALUE
            var late = ""
            override fun replace(state: FieldState, deleteBefore: Int, text: CharSequence): Boolean {
                arrives = scope.testScheduler.currentTime + 120
                late = text.toString()
                return true
            }
            override fun read(before: Int): FieldState? {
                if (scope.testScheduler.currentTime >= arrives) {
                    field.put(late)
                    arrives = Long.MAX_VALUE
                }
                return FakeTyping(field).read(before)
            }
        }
        assertTrue(DictationWriter(listOf(slow, FakeSetText(field))).insert("Hello."))
        assertEquals("Hi. Hello.", field.text)
    }

    @Test
    fun `the cross leaves the field alone after typing`() = runTest {
        val field = FakeField("")
        val writer = writer(field)
        writer.insert("Hello.")
        field.type(" ok")
        assertFalse(writer.undo())
        assertEquals("Hello. ok", field.text)
    }

    @Test
    fun `the cross leaves the field alone after typing between two sentences`() = runTest {
        val field = FakeField("")
        val writer = writer(field)
        writer.insert("Hello.")
        field.type(" ok")
        writer.insert("Bye.")
        assertFalse(writer.undo())
        assertEquals("Hello. ok Bye.", field.text)
    }

    @Test
    fun `the cross leaves the field alone when the cursor or a selection is elsewhere`() = runTest {
        val field = FakeField("")
        val writer = writer(field)
        writer.insert("Hello.")
        field.moveCursor(2)
        assertFalse(writer.undo())
        field.start = 6
        field.end = 6
        field.text += "x"
        field.end = 7
        assertFalse(writer.undo())
        assertEquals("Hello.x", field.text)
    }

    @Test
    fun `a length limit in the field is respected both ways`() {
        val field = FakeField("Hi").apply { filter = { it.take(7) } }
        dictateAndTakeBack(field, "Hello there.", result = "Hi Hello ")
    }

    @Test
    fun `a long text`() {
        val long = "word ".repeat(2_000)
        dictateAndTakeBack(FakeField(long), "one", "two", "three", result = long + "one two three")
    }

    @Test
    fun `the cross without any words changes nothing`() = runTest {
        val field = FakeField("abc", 1, 2)
        assertTrue(writer(field).undo())
        assertEquals("abc", field.text)
        assertEquals(1..2, field.start..field.end)
    }
}
