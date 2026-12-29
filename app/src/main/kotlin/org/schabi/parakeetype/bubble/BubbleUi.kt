@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package org.schabi.parakeetype.bubble

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.schabi.parakeetype.R
import org.schabi.parakeetype.ui.theme.ParakeetypeKeyboardTheme
import kotlin.math.roundToInt

val BUBBLE_SIZE = 56.dp

/** Space above and below the bubble inside the overlay window, for its shadow. */
val BUBBLE_WINDOW_PADDING = 8.dp

/** Space beside the bubble: its distance to the screen edge, and room for its bounce. */
private val SIDE_PADDING = 12.dp

private val CROSS_SIZE = 44.dp
private val LINE_WIDTH = 84.dp
private val GAP = 6.dp

/** The recorder's bounce goes further than the button's. */
private val RECORDER_BOUNCE = 12.dp

private val TRANSCRIBING_WIDTH = GAP + CROSS_SIZE + BUBBLE_SIZE
private val RECORDER_WIDTH = TRANSCRIBING_WIDTH + LINE_WIDTH + GAP

/** The overlay window's size around the button, and around the recorder at its widest. */
val BUTTON_WINDOW_WIDTH = BUBBLE_SIZE + SIDE_PADDING * 2
val RECORDER_WINDOW_WIDTH = RECORDER_WIDTH + SIDE_PADDING * 2 + RECORDER_BOUNCE
val BUBBLE_WINDOW_HEIGHT = BUBBLE_SIZE + BUBBLE_WINDOW_PADDING * 2

/** What the bubble is doing, and how wide it is meanwhile. */
enum class BubblePhase(val width: Dp) {
    Idle(BUBBLE_SIZE),
    Listening(RECORDER_WIDTH),
    Finishing(TRANSCRIBING_WIDTH),
    /** The words are in the field: a tick, just before it is the button again. */
    Done(BUBBLE_SIZE);

    val isRecorder get() = this == Listening || this == Finishing
}

/** Observable state of the bubble overlay, owned by [BubbleAccessibilityService]. */
class BubbleUiState {
    var phase by mutableStateOf(BubblePhase.Idle)

    /** The model is still loading; audio is buffered meanwhile. */
    var modelLoading by mutableStateOf(false)

    /** The bubble sits at the right screen edge (expands leftwards) or the left one. */
    var dockedRight by mutableStateOf(true)

    /** Slides in from the screen edge when this turns true, and out when it turns false. */
    var visible by mutableStateOf(false)

    /** The last microphone level, 0..1. */
    var level by mutableFloatStateOf(0f)
        private set

    fun pushLevel(level: Float) {
        this.level = level.coerceIn(0f, 1f)
    }

    fun resetLevels() {
        level = 0f
    }
}

/** What the bubble tells its service and its window. */
interface BubbleActions {
    fun onStart()
    fun onFinish()
    fun onCancel()

    /** The outline moved: only what is inside [path] (window pixels) belongs to the bubble. */
    fun onOutline(path: Path)

    /** The shape came to rest as the button, so its window needs no more room than that. */
    fun onButtonAtRest()

    /** The bubble has slid out of sight. */
    fun onHidden()
}

@Composable
fun BubbleTheme(content: @Composable () -> Unit) {
    ParakeetypeKeyboardTheme {
        MaterialExpressiveTheme(
            colorScheme = MaterialTheme.colorScheme,
            motionScheme = MotionScheme.expressive(),
            content = content,
        )
    }
}

/**
 * The overlay content: one shape at the docked side of the window. A scalloped button while
 * idle, it stretches into the recorder (cross, voice line, stop), pulls back while
 * transcribing, shows a tick and is the button again.
 *
 * Every animation ends when the bubble rests, so it draws no frames then.
 */
@Composable
fun BubbleContent(state: BubbleUiState, actions: BubbleActions) {
    // The bubble works with physical sides, also in RTL locales.
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Ltr,
        LocalContentColor provides MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Bubble(state, actions)
    }
}

@Composable
private fun Bubble(state: BubbleUiState, actions: BubbleActions) {
    val motion = MaterialTheme.motionScheme
    val colors = MaterialTheme.colorScheme
    val dockedRight = state.dockedRight

    val phases = updateTransition(state.phase, label = "phase")
    val width = phases.animateDp({ motion.fastSpatialSpec() }, label = "width") { it.width }
    val round = phases.animateFloat({ motion.fastSpatialSpec() }, label = "round") { if (it.isRecorder) 1f else 0f }
    val container = phases.animateColor({ motion.fastEffectsSpec() }, label = "container") {
        if (it == BubblePhase.Done) colors.primary else colors.primaryContainer
    }
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val press = animateFloatAsState(if (pressed) 1f else 0f, motion.fastSpatialSpec(), label = "press")
    val shown = remember { Animatable(0f) }
    var window by remember { mutableStateOf(IntSize.Zero) }

    val currentActions by rememberUpdatedState(actions)
    LaunchedEffect(state.visible) {
        shown.animateTo(if (state.visible) 1f else 0f, motion.fastSpatialSpec())
        if (!state.visible) currentActions.onHidden()
    }
    LaunchedEffect(phases) {
        snapshotFlow { !phases.isRunning && !phases.currentState.isRecorder }
            .collect { if (it) currentActions.onButtonAtRest() }
    }

    val shapes = remember { BubbleShapes() }
    fun Density.outline(): BubbleOutline {
        val visibleWidth = width.value.toPx().coerceAtLeast(BUBBLE_SIZE.toPx() * 0.8f)
        val side = SIDE_PADDING.toPx()
        // Hidden, the bubble and its shadow are just past the screen edge.
        val away = (1 - shown.value) * (visibleWidth + side * 2)
        return BubbleOutline(
            left = if (dockedRight) window.width - side - visibleWidth + away else side - away,
            top = BUBBLE_WINDOW_PADDING.toPx(),
            width = visibleWidth,
            height = BUBBLE_SIZE.toPx(),
            round = round.value,
            press = press.value,
        )
    }

    val density = LocalDensity.current
    LaunchedEffect(density, dockedRight) {
        snapshotFlow { with(density) { outline() } }.collect { currentActions.onOutline(shapes.path(it)) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                shape = ShadowShape(shapes.core(outline()))
                shadowElevation = 3.dp.toPx()
            }
    )
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { window = it }
            .graphicsLayer {
                shape = PathShape(shapes, outline())
                clip = true
            }
            .drawBehind { drawRect(container.value) }
    ) {
        // Everything inside moves along with the edge it belongs to.
        fun Density.atThumb(): IntOffset {
            val outline = outline()
            val x = if (dockedRight) outline.left + outline.width - BUBBLE_SIZE.toPx() else outline.left
            return IntOffset(x.roundToInt(), outline.top.roundToInt())
        }
        fun Density.atFarEnd(size: Dp): IntOffset {
            val outline = outline()
            val gap = GAP.toPx()
            val x = if (dockedRight) outline.left + gap else outline.left + outline.width - gap - size.toPx()
            return IntOffset(x.roundToInt(), (outline.top + (outline.height - size.toPx()) / 2).roundToInt())
        }

        phases.AnimatedVisibility(
            visible = { it.isRecorder },
            enter = fadeIn(motion.defaultEffectsSpec()),
            exit = fadeOut(motion.fastEffectsSpec()),
            modifier = Modifier.offset { atFarEnd(CROSS_SIZE) },
        ) {
            Cross(enabled = state.phase.isRecorder, onClick = actions::onCancel)
        }
        val animated = remember(state.phase, state.visible) { ValueAnimator.areAnimatorsEnabled() }
        val strength = animateFloatAsState(
            if (state.phase == BubblePhase.Listening) voiceStrength(state.level) else 0f,
            motion.defaultSpatialSpec(),
            label = "voice",
        )
        phases.AnimatedVisibility(
            visible = { it == BubblePhase.Listening },
            enter = fadeIn(motion.defaultEffectsSpec()),
            exit = fadeOut(motion.fastEffectsSpec()),
            modifier = Modifier.offset {
                val thumb = atThumb()
                val x = if (dockedRight) thumb.x - LINE_WIDTH.roundToPx() else thumb.x + BUBBLE_SIZE.roundToPx()
                IntOffset(x, thumb.y + ((BUBBLE_SIZE - LINE_HEIGHT) / 2).roundToPx())
            },
        ) {
            VoiceLine(
                strength = { strength.value.coerceIn(0f, 1f) },
                color = colors.onPrimaryContainer,
                rolling = animated,
                modifier = Modifier.size(LINE_WIDTH, LINE_HEIGHT),
            )
        }
        phases.AnimatedContent(
            transitionSpec = {
                (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = 0.5f)) togetherWith
                    (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.5f))
            },
            contentAlignment = Alignment.Center,
            modifier = Modifier.offset { atThumb() }.size(BUBBLE_SIZE),
        ) { phase ->
            when (phase) {
                BubblePhase.Idle -> StartButton(Icons.Rounded.Mic, touch, actions::onStart)
                BubblePhase.Done -> CompositionLocalProvider(LocalContentColor provides colors.onPrimary) {
                    StartButton(Icons.Rounded.Check, touch, actions::onStart)
                }
                BubblePhase.Listening -> StopButton(swell = { strength.value }, onClick = actions::onFinish)
                BubblePhase.Finishing -> Transcribing(state.modelLoading, animated)
            }
        }
    }
}

private val LINE_HEIGHT = 32.dp

@Composable
private fun StartButton(
    icon: ImageVector,
    touch: MutableInteractionSource,
    onClick: () -> Unit,
) {
    val label = stringResource(R.string.bubble_start_dictation)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .clickable(touch, ripple(), onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
    ) { Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp)) }
}

/** Sits where the button's icon was, under the thumb, and swells with the voice. */
@Composable
private fun StopButton(swell: () -> Float, onClick: () -> Unit) {
    val label = stringResource(R.string.bubble_done)
    val colors = MaterialTheme.colorScheme
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .graphicsLayer {
                    scaleX = 1 + 0.18f * swell()
                    scaleY = scaleX
                }
                .size(42.dp)
                .clip(CircleShape)
                .background(colors.primary)
                .clickable(onClickLabel = label, onClick = onClick)
                .semantics { contentDescription = label },
        ) { Icon(Icons.Rounded.Stop, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(26.dp)) }
    }
}

@Composable
private fun Transcribing(modelLoading: Boolean, animated: Boolean) {
    val label = stringResource(if (modelLoading) R.string.bubble_model_loading else R.string.bubble_transcribing)
    val color = MaterialTheme.colorScheme.primary
    val modifier = Modifier.size(44.dp).semantics { contentDescription = label }
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
        if (animated) LoadingIndicator(modifier, color) else LoadingIndicator({ 0.5f }, modifier, color)
    }
}

@Composable
private fun Cross(enabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.bubble_cancel)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(CROSS_SIZE)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
    ) { Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(22.dp)) }
}

private class BubbleShapes {
    private val scallop = Silhouette.of(MaterialShapes.Cookie9Sided)
    private val square = Silhouette.of(MaterialShapes.Square)

    fun path(outline: BubbleOutline) = Path().also { outline.addTo(it, scallop, square) }

    /** The largest pill that stays inside the outline, also between two scallops. */
    fun core(outline: BubbleOutline): RoundRect {
        val round = outline.round.coerceIn(0f, 1f)
        val inset = outline.height / 2 * (1 - scallop.narrowest) * (1 - round) + 0.5f
        val rect = Rect(Offset(outline.left, outline.top), Size(outline.width, outline.height)).deflate(inset)
        return RoundRect(rect, CornerRadius(rect.minDimension / 2))
    }
}

/**
 * What casts the shadow. Not the scalloped outline itself: with that as the shadow's shape the
 * render thread spun without end on Android 17 and the bubble never appeared.
 */
private data class ShadowShape(private val core: RoundRect) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(core)
}

/** The bubble's shape at one moment. Compares by [outline], so a layer at rest stays as it is. */
private data class PathShape(private val shapes: BubbleShapes, private val outline: BubbleOutline) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(shapes.path(outline))
}
