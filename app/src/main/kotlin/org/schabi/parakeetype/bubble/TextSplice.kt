package org.schabi.parakeetype.bubble

/** Punctuation that attaches to the previous word, so no space goes in front of it. */
private const val CLOSING_PUNCTUATION = ".,;:!?)]}…'\"%"

/** Characters after which a new word follows without a space. */
private const val OPENING_PUNCTUATION = "([{\"'/@#"

/**
 * The selection [selStart]..[selEnd] of a [length]-character text as an ordered range. A
 * missing or invalid selection (negative, as reported by fields without a cursor, or out of
 * range) is the end of the text.
 */
fun selectionRange(length: Int, selStart: Int, selEnd: Int): IntRange =
    if (selStart !in 0..length || selEnd !in 0..length) {
        length..length
    } else {
        minOf(selStart, selEnd)..maxOf(selStart, selEnd)
    }

/**
 * What to insert between [before] and [after] for [transcript]: the transcript with a space in
 * front of or behind it where it would otherwise run into the neighbouring word.
 */
fun pieceFor(before: CharSequence, after: CharSequence, transcript: String): String {
    val trimmed = transcript.trim()
    if (trimmed.isEmpty()) return ""
    val needsLeadingSpace = before.isNotEmpty() &&
            !before.last().isWhitespace() &&
            before.last() !in OPENING_PUNCTUATION &&
            trimmed.first() !in CLOSING_PUNCTUATION
    val needsTrailingSpace = after.isNotEmpty() &&
            !after.first().isWhitespace() &&
            after.first() !in CLOSING_PUNCTUATION
    return buildString {
        if (needsLeadingSpace) append(' ')
        append(trimmed)
        if (needsTrailingSpace) append(' ')
    }
}

/**
 * A field's real text, with a placeholder read as empty. Some apps surface their placeholder
 * through `AccessibilityNodeInfo.getText` while the field is empty, without setting
 * `isShowingHintText`, so it would otherwise be spliced in as existing text. WhatsApp's empty
 * compose box, for instance, reports `text="Message"` with no hint and no caret, and a
 * transcript came out as "Message hello".
 *
 * A focused editable field with real content always reports a caret, so non-empty text with no
 * text selection is a leaked placeholder, not content. Hint equality is deliberately not used:
 * a field may legitimately hold text equal to its hint (e.g. a typed "Search").
 */
fun fieldText(text: CharSequence?, showingHint: Boolean, selStart: Int, selEnd: Int): CharSequence =
    when {
        showingHint || text.isNullOrEmpty() -> ""
        selStart < 0 && selEnd < 0 -> ""
        else -> text
    }
