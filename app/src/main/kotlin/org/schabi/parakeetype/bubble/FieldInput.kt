package org.schabi.parakeetype.bubble

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.os.Build
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi

/**
 * The accessibility service's own small "keyboard": Android tells it when a text field starts
 * and stops taking input, and lets it type there beside the keyboard in use (Android 13+).
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class FieldInput(
    private val service: AccessibilityService,
    private val onChange: () -> Unit,
) : InputMethod(service) {

    /** Changes whenever another field, or none, takes the input. */
    var session = 0
        private set

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        session++
        onChange()
    }

    override fun onFinishInput() {
        session++
        onChange()
    }

    /** Whether a text field of another app takes input now, other than a password field. */
    fun isOnTextField(): Boolean {
        val field = currentInputEditorInfo?.takeIf { currentInputStarted } ?: return false
        return field.packageName != service.packageName &&
                field.inputType != InputType.TYPE_NULL &&
                !isPassword(field.inputType)
    }

    private fun isPassword(inputType: Int): Boolean {
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }
}
