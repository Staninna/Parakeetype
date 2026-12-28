package org.schabi.parakeetype.bubble

import android.accessibilityservice.InputMethod.AccessibilityInputConnection
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.inputmethod.InputConnection
import androidx.annotation.RequiresApi
import org.schabi.parakeetype.R

/** Characters read behind the cursor: enough to see whether a space is needed there. */
private const val PEEK_AFTER = 50

/**
 * Types like a keyboard does, through the field's own input connection. The rest of the text,
 * its styling and the field's undo history stay as they are, and a word that is half typed in
 * the keyboard is finished first ([AccessibilityInputConnection.commitText] does that).
 *
 * [connection] returns `null` while the field has no input focus.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class ConnectionEditor(private val connection: () -> AccessibilityInputConnection?) : FieldEditor {

    override val needsReadBack get() = true

    override fun read(before: Int): FieldState? {
        val around = connection()?.getSurroundingText(before, PEEK_AFTER, InputConnection.GET_TEXT_WITH_STYLES)
            ?: return null
        val text = around.text
        val selection = selectionRange(text.length, around.selectionStart, around.selectionEnd)
        return FieldState(
            before = text.substring(0, selection.first),
            selected = text.subSequence(selection.first, selection.last),
            after = text.substring(selection.last),
            cursor = (around.offset + selection.first).takeIf { around.offset >= 0 },
        )
    }

    override fun replace(state: FieldState, deleteBefore: Int, text: CharSequence): Boolean {
        val connection = connection() ?: return false
        if (deleteBefore > 0) {
            if (state.cursor != null) {
                connection.setSelection(state.cursor - deleteBefore, state.cursor + state.selected.length)
            } else {
                // Deleting skips a word the keyboard marked as being typed, so end that first.
                connection.commitText("", 1, null)
                connection.deleteSurroundingText(deleteBefore, 0)
            }
        }
        connection.commitText(text, 1, null)
        return true
    }
}

/** Replaces the whole text of the field [node] with [AccessibilityNodeInfo.ACTION_SET_TEXT]. */
class NodeEditor(private val node: AccessibilityNodeInfo) : FieldEditor {

    override fun read(before: Int): FieldState? =
        node.takeIf { it.refresh() && it.actionList.contains(AccessibilityAction.ACTION_SET_TEXT) }?.state()

    override fun replace(state: FieldState, deleteBefore: Int, text: CharSequence): Boolean {
        val start = state.before.dropLast(deleteBefore) + text
        val textArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, start + state.after)
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, textArgs)) return false
        val selectionArgs = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start.length)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start.length)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectionArgs)
        return true
    }
}

/**
 * Pastes through the clipboard with [AccessibilityNodeInfo.ACTION_PASTE], for a field that takes
 * nothing else. It cannot delete, so nothing pasted is taken back.
 */
class PasteEditor(private val node: AccessibilityNodeInfo, private val clipboard: TranscriptClipboard) : FieldEditor {

    override fun read(before: Int): FieldState? =
        node.takeIf { it.refresh() && it.actionList.contains(AccessibilityAction.ACTION_PASTE) }?.state()

    override fun replace(state: FieldState, deleteBefore: Int, text: CharSequence): Boolean {
        if (deleteBefore > 0) return false
        clipboard.copy(text)
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }
}

class TranscriptClipboard(private val context: Context) {
    fun copy(text: CharSequence) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.app_name), text))
    }
}

private fun AccessibilityNodeInfo.state(): FieldState {
    val text = fieldText(text, isShowingHintText, textSelectionStart, textSelectionEnd).toString()
    val selection = selectionRange(text.length, textSelectionStart, textSelectionEnd)
    return FieldState(
        before = text.substring(0, selection.first),
        selected = text.substring(selection.first, selection.last),
        after = text.substring(selection.last),
        cursor = selection.first,
    )
}
