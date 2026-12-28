package org.schabi.parakeetype.bubble

import kotlinx.coroutines.delay

/** The text of a field around its cursor. [before] and [after] may be cut off far from the cursor. */
class FieldState(
    val before: String,
    /** The selected text, with its styling where the field gives it. */
    val selected: CharSequence,
    val after: String,
    /** Characters in the field before the end of [before], or `null` when unknown. */
    val cursor: Int? = null,
)

/** One way to change the text of the field a dictation goes to. */
interface FieldEditor {
    /**
     * The field around its cursor, with at least [before] characters in front of it if there are
     * that many, or `null` while this way does not work for the field.
     */
    fun read(before: Int): FieldState?

    /**
     * Replaces the selection and the [deleteBefore] characters in front of it with [text], and
     * leaves the cursor behind it. [state] is what [read] just returned. `false` if the field
     * refused.
     */
    fun replace(state: FieldState, deleteBefore: Int, text: CharSequence): Boolean

    /**
     * Whether [replace] cannot tell if the field took the text, so the field has to be read
     * again to know.
     */
    val needsReadBack: Boolean get() = false
}

/** How much text in front of the cursor is compared to see what an insertion did. */
private const val CONTEXT = 1_000

/** How often, and how long apart, a field is read again before its silence counts as a refusal. */
private const val READ_BACK_TRIES = 6
private const val READ_BACK_DELAY_MS = 50L

/**
 * Writes the sentences of one dictation into its field, and can take them all back.
 *
 * [editors] are the ways to change the field, best first. A field that ignores one gets the
 * next. Taking back only happens while the text in front of the cursor is still exactly what
 * this dictation wrote. Not thread-safe: call it for one sentence at a time.
 */
class DictationWriter(private val editors: List<FieldEditor>) {

    private val refused = mutableSetOf<FieldEditor>()

    /** Everything written so far, as one run of text in the field. */
    private var written = ""

    /** The selections that [written] took the place of. */
    private val replaced = mutableListOf<CharSequence>()

    /** `false` once [written] is not one run of text any more, e.g. after typing in between. */
    private var traceable = true

    /** An insertion whose field got out of reach before it could be confirmed. */
    private var unconfirmed: Pair<FieldState, String>? = null

    var hasWritten = false
        private set

    /** Inserts [transcript] at the cursor. `false` if the field takes it in no way. */
    suspend fun insert(transcript: String): Boolean {
        if (transcript.isBlank()) return true
        unconfirmed = null
        return editors.any { it !in refused && insertWith(it, transcript) }
    }

    private suspend fun insertWith(editor: FieldEditor, transcript: String): Boolean {
        val old = editor.read(CONTEXT + written.length) ?: return false
        unconfirmed?.let { (state, piece) ->
            if (old.before.plainSpaces().endsWith((state.before + piece).plainSpaces())) {
                remember(state, piece)
                return true
            }
        }
        val piece = pieceFor(old.before, old.after, transcript)
        if (!editor.replace(old, 0, piece)) return false
        val actual = if (editor.needsReadBack) {
            when (val result = readBack(editor, old, piece)) {
                ReadBack.Ignored -> {
                    refused += editor
                    return false
                }
                ReadBack.OutOfReach -> {
                    unconfirmed = old to piece
                    return false
                }
                ReadBack.Unclear -> null
                is ReadBack.Inserted -> result.text
            }
        } else {
            piece
        }
        remember(old, actual)
        return true
    }

    private fun remember(old: FieldState, actual: String?) {
        if (actual == null || !old.before.plainSpaces().endsWith(written.plainSpaces())) traceable = false
        written += actual.orEmpty()
        if (old.selected.isNotEmpty()) replaced += old.selected
        hasWritten = true
    }

    private sealed class ReadBack {
        class Inserted(val text: String) : ReadBack()
        /** The field changed, but not in a way that shows what was inserted where. */
        data object Unclear : ReadBack()
        data object Ignored : ReadBack()
        /** The field could not be read any more, e.g. because the focus just moved on. */
        data object OutOfReach : ReadBack()
    }

    /** What an insertion of [piece] into [old] did, waiting a moment for a slow field. */
    private suspend fun readBack(editor: FieldEditor, old: FieldState, piece: String): ReadBack {
        val before = old.before.plainSpaces()
        val window = CONTEXT + written.length
        val whole = before.length < window
        var seen = false
        repeat(READ_BACK_TRIES) { attempt ->
            if (attempt > 0) delay(READ_BACK_DELAY_MS)
            val new = editor.read(window + piece.length) ?: return@repeat
            seen = true
            val now = new.before.plainSpaces()
            if (now.endsWith(before + piece.plainSpaces())) return ReadBack.Inserted(piece)
            val same = if (whole) now == before else now.endsWith(before)
            if (!same || new.selected.length != old.selected.length) {
                // A filter in the field (a length limit, capitals) changed the text.
                val filtered = whole && new.selected.isEmpty() && now.startsWith(before)
                return if (filtered) ReadBack.Inserted(new.before.substring(before.length)) else ReadBack.Unclear
            }
        }
        return if (seen) ReadBack.Ignored else ReadBack.OutOfReach
    }

    /**
     * Takes back everything [insert] wrote and puts back what it replaced. Leaves the field alone
     * and returns `false` when the text in front of the cursor is not exactly that any more.
     */
    fun undo(): Boolean {
        if (!hasWritten) return true
        if (!traceable) return false
        val editor = editors.firstOrNull { it !in refused && it.read(0) != null } ?: return false
        val state = editor.read(written.length) ?: return false
        if (state.selected.isNotEmpty() || !state.before.plainSpaces().endsWith(written.plainSpaces())) return false
        val original = replaced.singleOrNull() ?: replaced.joinToString("")
        if (!editor.replace(state, written.length, original)) return false
        written = ""
        replaced.clear()
        hasWritten = false
        return true
    }
}

/** Web pages turn a space at the end of a line into a non-breaking one. */
private fun String.plainSpaces(): String = replace('\u00A0', ' ')
