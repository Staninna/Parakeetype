package org.schabi.parakeetype.bubble

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Region
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.unit.Dp

private const val TAG = "BubbleWindow"

private const val PREFS = "bubble"
private const val PREF_RIGHT = "docked_right"
/** Legacy: the old keyboard-relative height, replaced by the single [PREF_Y]. */
private const val PREF_LIFT_LEGACY = "lift_px"
private const val PREF_Y = "free_y"

/** Minimum gap between the bubble and the keyboard's top edge when the keyboard pushes it. */
private const val KEYBOARD_GAP_DP = 8

/** Default height of the bubble's top edge, as a fraction of the screen: above most keyboards. */
private const val DEFAULT_Y_FRACTION = 0.35f

private const val MOVE_ANIMATION_MS = 180L

/** The bubble slides out faster than this; it only matters when no frames are drawn (screen off). */
private const val HIDE_LIMIT_MS = 1_000L

/**
 * The bubble's overlay window: a [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY], so no
 * "display over other apps" permission is needed.
 *
 * It docks to a screen side at a remembered height (a drag changes the side and the height; an
 * open keyboard only pushes it up when it would cover it, see [bubbleTop]). Height changes
 * slide instead of jumping.
 *
 * The window is only as large as the button, and as large as the whole recorder from [widen] to
 * [narrow]: it changes size once before and once after the shape inside it does. Touches beside
 * the shape go to the app beneath, see [setOutline].
 */
class BubbleWindow(
    context: Context,
    private val ui: BubbleUiState,
    content: @Composable () -> Unit,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val density = context.resources.displayMetrics.density
    private val owner = OverlayOwner()

    val view = BubbleComposeView(context, onDrag = ::moveBy, onDragEnd = ::drop, content = content)
        .also { owner.attachTo(it) }

    private val params = WindowManager.LayoutParams(
        dp(BUTTON_WINDOW_WIDTH),
        dp(BUBBLE_WINDOW_HEIGHT),
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        // Android would slide the window to its new left edge at every resize, and the shape along.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) setCanPlayMoveAnimation(false)
    }

    /** Whether the bubble is on screen. `false` from the moment it starts to slide out. */
    var attached = false
        private set

    /** The window exists: also while the bubble slides out. */
    private var added = false
    private val removeRunnable = Runnable { removeView() }

    /** Top edge of the visible keyboard in screen pixels, or `null` when none is seen. */
    var keyboardTop: Int? = null

    private var dragging = false
    private var moveAnimator: ValueAnimator? = null
    private var moveTarget = 0

    init {
        ui.dockedRight = prefs.getBoolean(PREF_RIGHT, true)
        prefs.edit().remove(PREF_LIFT_LEGACY).apply()
    }

    /**
     * Shows the bubble at its computed place, in the window that is still there if it was just
     * sliding out. `false` if the system refused the window.
     */
    fun attach(): Boolean {
        check(!attached) { "The bubble is already shown" }
        view.removeCallbacks(removeRunnable)
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        computePosition()
        try {
            if (added) windowManager.updateViewLayout(view, params) else windowManager.addView(view, params)
        } catch (e: Exception) {
            Log.e(TAG, "Could not add the bubble", e)
            return false
        }
        added = true
        attached = true
        ui.visible = true
        return true
    }

    /** Lets the bubble slide out; [onHidden] then removes the window. */
    fun remove() {
        moveAnimator?.cancel()
        // A drag in progress gets no end event once the window is gone.
        dragging = false
        if (!attached) return
        attached = false
        ui.visible = false
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        windowManager.updateViewLayout(view, params)
        view.postDelayed(removeRunnable, HIDE_LIMIT_MS)
    }

    /** The bubble has slid out of sight. */
    fun onHidden() {
        // Not right away: this comes from the content's own frame, which has to end first.
        if (!attached) view.post { if (!attached) removeView() }
    }

    private fun removeView() {
        view.removeCallbacks(removeRunnable)
        if (!added) return
        try {
            windowManager.removeViewImmediate(view)
        } catch (e: Exception) {
            Log.w(TAG, "Could not remove the bubble", e)
        }
        added = false
        params.width = dp(BUTTON_WINDOW_WIDTH)
    }

    /** Makes room for the recorder, before the button grows into it. */
    fun widen() = resize(dp(RECORDER_WINDOW_WIDTH))

    /** Goes back to the button's own size, after the shape has. */
    fun narrow() = resize(dp(BUTTON_WINDOW_WIDTH))

    private fun resize(width: Int) {
        if (params.width == width) return
        // Dragged, the window hangs from the left: keep the docked side where it is.
        val fromLeft = params.gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.LEFT
        if (fromLeft && ui.dockedRight) params.x += params.width - width
        params.width = width
        if (added) windowManager.updateViewLayout(view, params)
    }

    /**
     * Takes touches only inside [path] (window pixels). Before Android 13 the whole window
     * takes them.
     */
    fun setOutline(path: Path) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !added) return
        val window = Region(0, 0, params.width, params.height)
        view.rootSurfaceControl?.setTouchableRegion(Region().apply { setPath(path.asAndroidPath(), window) })
    }

    fun destroy() {
        remove()
        removeView()
        owner.destroy()
    }

    /**
     * Moves the bubble to its computed place (e.g. the keyboard opened or closed), unless the
     * user is dragging it.
     */
    fun place() {
        if (!attached || dragging) return
        val running = moveAnimator?.isRunning == true
        val fromY = if (running) moveAnimator?.animatedValue as Int else params.y
        val oldX = params.x
        val oldGravity = params.gravity
        computePosition()
        val toY = params.y
        val sameSide = params.x == oldX && params.gravity == oldGravity
        if (sameSide && (toY == fromY || (running && toY == moveTarget))) {
            // Already there, or already sliding there: let the running slide finish.
            if (running) params.y = fromY
            return
        }
        moveAnimator?.cancel()
        if (!sameSide || toY == fromY) {
            windowManager.updateViewLayout(view, params)
            return
        }
        params.y = fromY
        moveTarget = toY
        moveAnimator = ValueAnimator.ofInt(fromY, toY).apply {
            duration = MOVE_ANIMATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                if (!attached || dragging) return@addUpdateListener
                params.y = it.animatedValue as Int
                windowManager.updateViewLayout(view, params)
            }
            start()
        }
    }

    private fun computePosition() {
        val bounds = windowManager.currentWindowMetrics.bounds
        // Physical sides: START/END would flip in RTL locales and break the drag maths.
        params.gravity = Gravity.TOP or if (ui.dockedRight) Gravity.RIGHT else Gravity.LEFT
        params.x = 0
        params.y = bubbleTop(
            savedY = prefs.getInt(PREF_Y, (bounds.height() * DEFAULT_Y_FRACTION).toInt()),
            screenHeight = bounds.height(),
            windowSize = windowSizePx(),
            keyboardTop = keyboardTop,
            keyboardGap = dp(KEYBOARD_GAP_DP),
        )
    }

    private fun moveBy(dx: Int, dy: Int) {
        if (!attached) return
        val bounds = windowManager.currentWindowMetrics.bounds
        if (!dragging) {
            dragging = true
            moveAnimator?.cancel()
            // Switch to absolute left-based coordinates for the drag.
            if (params.gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.RIGHT) {
                params.x = bounds.width() - params.x - view.width
            }
            params.gravity = Gravity.TOP or Gravity.LEFT
        }
        params.x = (params.x + dx).coerceIn(0, (bounds.width() - view.width).coerceAtLeast(0))
        params.y = (params.y + dy).coerceIn(0, (bounds.height() - view.height).coerceAtLeast(0))
        windowManager.updateViewLayout(view, params)
    }

    /** Snaps to the nearer side and remembers the side and the height. */
    private fun drop() {
        dragging = false
        val width = windowManager.currentWindowMetrics.bounds.width()
        ui.dockedRight = docksRight(params.x, view.width, width)
        prefs.edit()
            .putBoolean(PREF_RIGHT, ui.dockedRight)
            .putInt(PREF_Y, droppedTop(params.y, windowSizePx(), keyboardTop, dp(KEYBOARD_GAP_DP)))
            .apply()
        view.performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
        computePosition()
        if (attached) windowManager.updateViewLayout(view, params)
    }

    /** Height of the overlay window: the bubble plus its shadow padding. */
    private fun windowSizePx(): Int = params.height

    private fun dp(value: Dp): Int = dp(value.value.toInt())

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()
}
