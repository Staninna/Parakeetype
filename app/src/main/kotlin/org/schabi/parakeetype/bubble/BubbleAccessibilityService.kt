package org.schabi.parakeetype.bubble

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.schabi.parakeetype.R
import org.schabi.parakeetype.audio.ClientAudioReader
import org.schabi.parakeetype.audio.PermissionHelper
import org.schabi.parakeetype.inference.InferenceService
import org.schabi.parakeetype.inference.WordTiming
import org.schabi.parakeetype.recognition.InferenceConnection
import org.schabi.parakeetype.recognition.LanguageDetection
import org.schabi.parakeetype.recognition.RecognitionOptions
import org.schabi.parakeetype.recognition.RecognitionSession
import org.schabi.parakeetype.settings.SettingsActivity
import org.schabi.parakeetype.settings.preferences.AppPreferences

private const val TAG = "BubbleService"

/**
 * Delay before re-checking the bubble after an accessibility event. Further events do not push
 * the check back (a plain debounce never ran while the user kept typing), so this is the
 * longest the bubble lags behind.
 */
private const val UPDATE_DELAY_MS = 100L

/**
 * A second check after the last event: window and focus changes (the keyboard sliding in, an
 * activity starting) often settle without a further event, and the first check saw them midway.
 */
private const val SETTLE_DELAY_MS = 450L

/**
 * How long "nothing to show on" must persist before the bubble is removed. A single check can
 * miss the focused field while windows change (the field's window is replaced, the focus moves
 * through a container, our own overlay is added); removing the bubble on it made it flash and
 * vanish while the keyboard stayed up.
 */
private const val HIDE_CONFIRM_MS = 300L

/** How long the tick stays before the bubble is the button again. */
private const val DONE_SHOWN_MS = 900L

/**
 * Shows a floating microphone bubble on focused text fields while another keyboard is in use,
 * so dictation works without switching to the Parakeetype keyboard.
 *
 * [FieldFinder] decides where the bubble belongs, [BubbleWindow] draws and places it. Tapping
 * it starts a segmented [RecognitionSession] (the same pipeline and loaded model as the
 * keyboard and the system recognizer) and turns it into a recorder with a cross, a line that
 * moves with the voice, and stop. A [DictationWriter] types each finished utterance into the
 * field that was focused when dictation started, and the cross takes them all back. Nothing
 * leaves the device.
 */
class BubbleAccessibilityService : AccessibilityService() {

    private val scope = MainScope()
    private val handler = Handler(Looper.getMainLooper())
    private val updateRunnable = Runnable { updateBubble() }
    private val settleRunnable = Runnable { updateBubble() }

    /** Since when the checks have said "hide" (uptime ms), or `null` while they say "show". */
    private var hideSince: Long? = null

    private val ui = BubbleUiState()
    private lateinit var finder: FieldFinder
    private lateinit var window: BubbleWindow
    private lateinit var clipboard: TranscriptClipboard
    private lateinit var inference: InferenceConnection
    private lateinit var mediaPause: MediaPause

    /** The field that takes input now ([FieldInput]), on Android 13 and up. */
    private var input: InputMethod? = null

    private var session: RecognitionSession? = null

    private var dictation: Dictation? = null

    /** Held while a sentence goes into the field or out of it, so they do so one by one. */
    private val writing = Mutex()

    private val doneRunnable = Runnable { if (ui.phase == BubblePhase.Done) ui.phase = BubblePhase.Idle }

    private var keepModelLoaded = true

    override fun onServiceConnected() {
        super.onServiceConnected()
        finder = FieldFinder(this)
        clipboard = TranscriptClipboard(this)
        inference = InferenceConnection(this)
        mediaPause = MediaPause(this)
        window = BubbleWindow(this, ui) { BubbleTheme { BubbleContent(ui, Actions()) } }
        scope.launch {
            AppPreferences(applicationContext).keepModelLoaded.collect {
                keepModelLoaded = it
                // Turned off while the bubble is hidden: release the model now, not on next hide.
                if (!it && !window.attached && session == null) inference.unbind()
            }
        }
        updateBubble()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onCreateInputMethod(): InputMethod =
        FieldInput(this, onChange = ::scheduleUpdate).also { input = it }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null) finder.remember(event)
        scheduleUpdate()
    }

    private fun scheduleUpdate() {
        if (!handler.hasCallbacks(updateRunnable)) handler.postDelayed(updateRunnable, UPDATE_DELAY_MS)
        handler.removeCallbacks(settleRunnable)
        handler.postDelayed(settleRunnable, SETTLE_DELAY_MS)
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        session?.cancel()
        session = null
        if (::window.isInitialized) window.destroy()
        if (::inference.isInitialized) inference.unbind()
        if (::mediaPause.isInitialized) mediaPause.resume()
        scope.cancel()
        super.onDestroy()
    }

    // ── Visibility ────────────────────────────────────────────────────────────────────────────

    private fun updateBubble() {
        // The input method can report a field just before the service is connected.
        if (!::window.isInitialized) return
        val keyboard = finder.keyboard()
        window.keyboardTop = keyboard.top
        if (session != null) {
            // Navigating away mid-dictation (no text field focused any more) would otherwise
            // leave this segmented session recording with no silence timeout; cancel it.
            // Otherwise keep the bubble and follow the keyboard (if any) while dictating.
            val stillThere = finder.editableFocus() != null || dictation?.let(::isStillThere) == true
            if (stillThere) {
                hideSince = null
                window.place()
            } else if (confirmHide()) {
                // Never touches the field: only a tap on the cross takes words back.
                cancelDictation()
            }
            return
        }
        val show = when {
            // Our own keyboard has its own talk button.
            keyboard.isOwn -> false
            // Never offer dictation into a password field, nor over Parakeetype itself.
            finder.focusIsPasswordOrOwn() -> false
            // Show on any focused field, also when no keyboard is up (e.g. after Back dismissed
            // it); without a keyboard the bubble sits at its remembered free height.
            finder.editableFocus() != null || inputOnTextField() -> true
            // Another keyboard is up, so the user is typing somewhere, even when the field
            // could not be found (yet): the bubble belongs there.
            else -> keyboard.top != null
        }
        if (show) {
            hideSince = null
            showBubble()
        } else if (!window.attached || keyboard.isOwn || confirmHide()) {
            hideSince = null
            hideBubble()
        }
    }

    /**
     * `true` once "hide" has been seen for [HIDE_CONFIRM_MS]; until then it keeps the bubble and
     * schedules the confirming check.
     */
    private fun confirmHide(): Boolean {
        val now = SystemClock.uptimeMillis()
        val since = hideSince ?: now.also { hideSince = it }
        if (now - since >= HIDE_CONFIRM_MS) {
            hideSince = null
            return true
        }
        handler.removeCallbacks(updateRunnable)
        handler.postDelayed(updateRunnable, HIDE_CONFIRM_MS - (now - since))
        return false
    }

    private fun isStillThere(dictation: Dictation): Boolean =
        dictation.field?.let { finder.isStillVisible(it) } ?: (dictation.inputSession == inputSession())

    private fun showBubble() {
        if (window.attached) {
            window.place()
        } else if (window.attach()) {
            // Start loading the model now, so it is ready (or nearly) by the time of the tap.
            inference.bind()
        }
    }

    private fun hideBubble() {
        if (!window.attached) return
        window.remove()
        // Without "keep model loaded" the model is released together with the bubble.
        if (!keepModelLoaded) inference.unbind()
    }

    // ── Dictation ─────────────────────────────────────────────────────────────────────────────

    private fun startDictation() {
        if (session != null) return
        if (!PermissionHelper.hasRecordPermission(this)) {
            toast(R.string.bubble_need_permission)
            startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        // Right after the keyboard opened, the last focused field is the best guess when the
        // focus query does not return it (virtual text fields).
        val field = finder.editableFocus()
            ?: if (window.keyboardTop != null) finder.recentEditable() else null
        if (field == null && !inputOnTextField()) {
            toast(R.string.bubble_no_field)
            return
        }
        dictation = Dictation(field)
        // Hold the microphone foreground-service state while dictating from the bubble (see
        // InferenceService.keepLoadedServiceTypes).
        if (keepModelLoaded) InferenceService.startKeepLoaded(this)

        window.view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        handler.removeCallbacks(doneRunnable)
        ui.resetLevels()
        ui.modelLoading = false
        window.widen()
        ui.phase = BubblePhase.Listening
        // Long dictations must not be cut off by the screen timeout locking the phone.
        window.view.keepScreenOn = true
        // Music playing meanwhile would be transcribed along with the user.
        mediaPause.pause()
        session = RecognitionSession(
            audioContext = this,
            inference = inference,
            options = RecognitionOptions(partialResults = false, segmented = true),
            listener = Listener(),
            scope = scope,
            clientAudio = testVoice?.invoke(),
        ).also { it.start() }
    }

    private fun finishDictation() {
        val running = session ?: return
        window.view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        ui.phase = BubblePhase.Finishing
        running.stop()
    }

    /** Drops the sentence being said. What is in the field already stays there. */
    private fun cancelDictation() {
        window.view.performHapticFeedback(HapticFeedbackConstants.REJECT)
        session?.cancel()
        endSession(done = false)
    }

    /** The cross: takes everything this dictation wrote out of the field again. */
    private fun takeBackDictation() {
        val taken = dictation ?: return
        taken.takenBack = true
        cancelDictation()
        scope.launch {
            writing.withLock {
                val undone = withContext(Dispatchers.IO) { taken.writer.undo() }
                if (!undone) Log.i(TAG, "The text changed since, so it stays")
            }
        }
    }

    private fun endSession(done: Boolean) {
        window.view.keepScreenOn = false
        mediaPause.resume()
        session = null
        dictation = null
        ui.phase = if (done) BubblePhase.Done else BubblePhase.Idle
        if (done) handler.postDelayed(doneRunnable, DONE_SHOWN_MS)
        ui.modelLoading = false
        updateBubble()
    }

    /** Ends the session once every sentence is in the field, with a tick if there is any. */
    private fun endSessionWhenWritten() {
        val ending = dictation
        scope.launch {
            writing.withLock { if (dictation === ending) endSession(done = ending?.writer?.hasWritten == true) }
        }
    }

    /** Inserts one finished utterance into the field the dictation started in. */
    private fun insert(transcript: String) {
        val into = dictation ?: return
        if (transcript.isBlank()) return
        scope.launch { writing.withLock { write(into, transcript) } }
    }

    private suspend fun write(into: Dictation, transcript: String) {
        if (into.takenBack) return
        if (into.leftOver.isEmpty()) {
            if (withContext(Dispatchers.IO) { into.writer.insert(transcript) }) return
            toast(R.string.bubble_copied)
        }
        // The field takes neither typing nor paste. Copy this sentence, with any that was on its
        // way too, and stop the session: later ones would only pile up on the clipboard.
        into.leftOver += transcript.trim()
        clipboard.copy(into.leftOver.joinToString(" "))
        if (dictation === into) {
            session?.cancel()
            endSession(done = false)
        }
    }

    private fun inputOnTextField(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && (input as? FieldInput)?.isOnTextField() == true

    private fun inputSession(): Int? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) (input as? FieldInput)?.session else null

    /**
     * One dictation: it goes to [field] even if the focus moves meanwhile. Where the field could
     * not be found on screen, it goes to whatever took the input at the start, while that lasts.
     */
    private inner class Dictation(val field: AccessibilityNodeInfo?) {
        val inputSession = inputSession()

        /** A copy for the writer, which works on another thread than the visibility checks. */
        private val writeField = field?.let { AccessibilityNodeInfo(it) }

        val writer = DictationWriter(
            listOfNotNull(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ConnectionEditor(::connection) else null,
                writeField?.let(::NodeEditor),
                writeField?.let { PasteEditor(it, clipboard) },
            ),
        )

        /** What the field would not take, and went to the clipboard. */
        val leftOver = mutableListOf<String>()

        /** The user tapped the cross: nothing more goes in. */
        var takenBack = false

        /** The connection to [field], only while typing goes there: never to another chat. */
        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun connection(): InputMethod.AccessibilityInputConnection? {
            val stillThere = if (writeField != null) finder.hasInputFocus(writeField) else inputSession == inputSession()
            return if (stillThere && inputOnTextField()) input?.currentInputConnection else null
        }
    }

    private inner class Actions : BubbleActions {
        override fun onStart() = startDictation()
        override fun onFinish() = finishDictation()
        override fun onCancel() = takeBackDictation()
        override fun onOutline(path: Path) = window.setOutline(path)
        override fun onButtonAtRest() {
            if (session == null) window.narrow()
        }
        override fun onHidden() = window.onHidden()
    }

    private inner class Listener : RecognitionSession.Listener {
        override fun onModelLoading(loading: Boolean) {
            ui.modelLoading = loading
        }

        override fun onReadyForSpeech() = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray) = Unit
        override fun onLanguageDetection(detection: LanguageDetection) = Unit
        override fun onPartialResult(text: String) = Unit
        override fun onEndOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) {
            ui.pushLevel((rmsdB + 2f) / 12f)
        }

        override fun onSegmentResult(text: String, confidence: Float, words: List<WordTiming>) {
            insert(text)
        }

        override fun onResult(text: String, confidence: Float, words: List<WordTiming>) {
            insert(text)
            endSessionWhenWritten()
        }

        override fun onEndOfSegmentedSession() = endSessionWhenWritten()

        override fun onError(error: Int, microphoneBusy: Boolean) {
            Log.w(TAG, "Recognition error $error" + if (microphoneBusy) " (microphone busy)" else "")
            when {
                microphoneBusy -> toast(R.string.status_error_mic_busy)
                error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Unit
                error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> toast(R.string.voice_input_error_no_model)
                error == SpeechRecognizer.ERROR_AUDIO -> toast(R.string.voice_input_error_audio)
                else -> toast(R.string.voice_input_error_generic)
            }
            endSession(done = false)
        }
    }

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    companion object {
        /** Speech for the next dictation instead of the microphone's. Set by debug builds only. */
        internal var testVoice: (() -> ClientAudioReader?)? = null

        /** Whether the user has switched the bubble's accessibility service on. */
        fun isEnabled(context: Context): Boolean {
            val component = ComponentName(context, BubbleAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == component }
        }
    }
}
