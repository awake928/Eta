package io.github.mangi.eta.agent.voice.ui

import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.drawGlassShadow
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.getValue

@Immutable
internal data class EtaVoicePanelColors(
    val dark: Boolean,
    val accent: Color,
    val onAccent: Color,
    val error: Color,
    val content: Color,
    val input: Color,
    val focusedInput: Color,
    val chipBackground: Color,
    val controlSurface: Color,
    val inputPrimary: Color,
    val inputSecondary: Color,
    val inputTertiary: Color,
    val tertiary: Color,
    val panelSpecular: Color,
    val chipStroke: Color,
    val idleScrim: Color,
    val sheetScrim: Color,
    val voiceBottomCushion: Color,
    val textBottomCushion: Color,
)

@Composable
internal fun rememberEtaVoicePanelColors(): EtaVoicePanelColors {
    val dark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    val accent = MiuixTheme.colorScheme.primary
    val destructive = MiuixTheme.colorScheme.error
    // 助理浮层的面板与输入栏直接取本体对话页的同一套主题色，
    // 避免浮层自成一套色板、与本体会话页对不上。
    val pageBackground = MiuixTheme.colorScheme.background
    val composerSurface = MiuixTheme.colorScheme.surfaceContainer
    val composerSurfaceHigh = MiuixTheme.colorScheme.surfaceContainerHigh
    return remember(dark, accent, destructive, pageBackground, composerSurface, composerSurfaceHigh) {
        if (dark) {
            EtaVoicePanelColors(
                dark = true,
                accent = accent,
                onAccent = Color.White,
                error = destructive,
                // 回复面板底色保持完全不透明，确保向下连续覆盖导航栏区域时不透出桌面残影。
                // 面板压到 #212123，保持完全不透明，负责盖住导航栏与底下内容。
                content = Color(0xFF212123),
                // 输入框留在面板内部，透出来的只是面板同色系底色；0.84 起才压得住亮页面透出的正文。
                input = composerSurface.copy(alpha = 0.84f),
                focusedInput = composerSurfaceHigh.copy(alpha = 0.88f),
                chipBackground = composerSurface,
                controlSurface = Color(0x1CFFFFFF),
                inputPrimary = Color(0xF2FFFFFF),
                inputSecondary = Color(0xB8FFFFFF),
                inputTertiary = Color(0x5CFFFFFF),
                tertiary = Color(0x36FFFFFF),
                panelSpecular = Color(0x29FFFFFF),
                chipStroke = Color(0x1EFFFFFF),
                idleScrim = Color(0x18000000),
                sheetScrim = Color(0x59000000),
                voiceBottomCushion = Color(0xBA060810),
                textBottomCushion = Color(0x880D1017),
            )
        } else {
            EtaVoicePanelColors(
                dark = false,
                accent = accent,
                onAccent = Color.White,
                error = destructive,
                content = pageBackground,
                // 与暗色分支保持同一套不透明度，两个主题下透出的底一致。
                input = composerSurface.copy(alpha = 0.84f),
                focusedInput = composerSurfaceHigh.copy(alpha = 0.88f),
                chipBackground = composerSurface,
                controlSurface = Color(0x1CFFFFFF),
                inputPrimary = Color(0xEB11141A),
                inputSecondary = Color(0xA611141A),
                inputTertiary = Color(0x5411141A),
                tertiary = Color(0x2411141A),
                panelSpecular = Color(0xEBFFFFFF),
                chipStroke = Color(0x12000000),
                idleScrim = Color(0x0A000000),
                sheetScrim = Color(0x30000000),
                // 语音态底部以渐进暗调柔化桌面 Dock 高饱和图标，让底部流光与悬浮胶囊干净浮现。
                voiceBottomCushion = Color(0x98080B14),
                textBottomCushion = Color(0x7CF3F5F9),
            )
        }
    }
}

/** 为需要与录音或进入动画叠加的悬浮控件提供独立的按压缩放进度。 */
internal class AssistantPressMotion(private val scope: CoroutineScope, private val density: Float) {
    private val animation = Animatable(1f)
    private var motion: Job? = null
    val scale = animation.asState()

    fun press(size: IntSize) {
        if (size.width <= 0 || size.height <= 0) return
        val shortestSide = minOf(size.width, size.height) / density
        val progress = ((shortestSide - 20f) / 130f).coerceIn(0f, 1f)
        animate(0.85f + 0.12f * progress, dampingRatio = 1f, stiffness = PressStiffness)
    }

    fun release() = animate(1f, dampingRatio = 0.45f, stiffness = ReleaseStiffness)

    private fun animate(target: Float, dampingRatio: Float, stiffness: Float) {
        motion?.cancel()
        motion = scope.launch {
            animation.animateTo(
                targetValue = target,
                animationSpec = spring(dampingRatio = dampingRatio, stiffness = stiffness),
            )
        }
    }

    private companion object {
        // 等价于 response = 0.25s 与 response = 0.50s 的自然角频率平方 (2π / T)^2。
        const val PressStiffness = 631.6547f
        const val ReleaseStiffness = 157.9137f
    }
}

@Composable
internal fun rememberAssistantPressMotion(): AssistantPressMotion {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    return remember(scope, density) { AssistantPressMotion(scope, density) }
}

internal fun Modifier.assistantPressMotion(
    motion: AssistantPressMotion,
    enabled: Boolean = true,
    cancelOnConsumedMove: Boolean = false,
): Modifier {
    if (!enabled) return this
    return pointerInput(motion, cancelOnConsumedMove) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            motion.press(size)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val stolen = cancelOnConsumedMove && event.changes.any {
                        it.isConsumed && it.pressed && it.positionChangedIgnoreConsumed()
                    }
                } while (!stolen && event.changes.any { it.pressed })
            } finally {
                motion.release()
            }
        }
    }
}

@Composable
internal fun Modifier.assistantButtonFeedback(
    dark: Boolean,
    interactionSource: MutableInteractionSource,
    enabled: Boolean,
): Modifier {
    if (!enabled) return this
    val ink = if (dark) Color.White else Color.Black
    val indication = remember(dark, ink) {
        AssistantOverlayIndication(
            pressColor = ink.copy(alpha = if (dark) 0.16f else 0.08f),
            hoverColor = ink.copy(alpha = if (dark) 0.08f else 0.04f),
            focusColor = ink.copy(alpha = if (dark) 0.12f else 0.06f),
        )
    }
    return indication(interactionSource, indication)
}

private data class AssistantOverlayIndication(
    val pressColor: Color,
    val hoverColor: Color,
    val focusColor: Color,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        AssistantOverlayIndicationNode(interactionSource, pressColor, hoverColor, focusColor)
}

private class AssistantOverlayIndicationNode(
    private val interactionSource: InteractionSource,
    private val pressColor: Color,
    private val hoverColor: Color,
    private val focusColor: Color,
) : Modifier.Node(), DrawModifierNode {
    private var isPressed = false
    private var isHovered = false
    private var isFocused = false

    override fun onAttach() {
        coroutineScope.launch {
            var pressCount = 0
            var hoverCount = 0
            var focusCount = 0
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> pressCount++
                    is PressInteraction.Release, is PressInteraction.Cancel -> pressCount--
                    is HoverInteraction.Enter -> hoverCount++
                    is HoverInteraction.Exit -> hoverCount--
                    is FocusInteraction.Focus -> focusCount++
                    is FocusInteraction.Unfocus -> focusCount--
                }
                val pressedNow = pressCount > 0
                val hoveredNow = hoverCount > 0
                val focusedNow = focusCount > 0
                if (pressedNow != isPressed || hoveredNow != isHovered || focusedNow != isFocused) {
                    isPressed = pressedNow
                    isHovered = hoveredNow
                    isFocused = focusedNow
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val overlay = when {
            isPressed -> pressColor
            isHovered -> hoverColor
            isFocused -> focusColor
            else -> Color.Transparent
        }
        if (overlay.alpha > 0f) {
            drawRect(color = overlay, size = size)
        }
    }
}

/**
 * 顶部采用连续曲率超椭圆、底部保持直角的半屏面板轮廓，使面板底边能完整贴合屏幕与导航区。
 */
@Immutable
internal data class AssistantSheetShape(
    val topRadius: Dp,
    val cornerWeight: Float = 2.6f,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        if (size.width <= 0f || size.height <= 0f) {
            return Outline.Rectangle(Rect.Zero)
        }
        val radiusPx = (topRadius.value * density.density)
            .coerceIn(0f, minOf(size.width * 0.5f, size.height))
        if (radiusPx <= 0.5f) {
            return Outline.Rectangle(Rect(0f, 0f, size.width, size.height))
        }
        return Outline.Generic(buildAssistantSheetPath(size, radiusPx, cornerWeight))
    }
}

private data class SheetCornerKey(val radiusPx: Int, val weightBits: Int)

private val topSheetCornerSamples = LruCache<SheetCornerKey, FloatArray>(8)

internal fun buildAssistantSheetPath(
    size: Size,
    radiusPx: Float,
    cornerWeight: Float = 2.6f,
): Path {
    val r = radiusPx.coerceIn(0f, minOf(size.width * 0.5f, size.height))
    val path = Path()
    if (r <= 0.5f) {
        path.addRect(Rect(0f, 0f, size.width, size.height))
        return path
    }
    path.moveTo(0f, size.height)
    path.lineTo(0f, r)
    appendTopSheetRim(path, size.width, r, cornerWeight)
    path.lineTo(size.width, size.height)
    path.close()
    return path
}

internal fun buildAssistantRimPath(
    size: Size,
    radiusPx: Float,
    cornerWeight: Float = 2.6f,
): Path {
    val r = radiusPx.coerceIn(0f, minOf(size.width * 0.5f, size.height))
    val path = Path()
    if (r <= 0.5f) {
        path.moveTo(0f, 0f)
        path.lineTo(size.width, 0f)
        return path
    }
    path.moveTo(0f, r)
    appendTopSheetRim(path, size.width, r, cornerWeight)
    return path
}

private fun appendTopSheetRim(
    path: Path,
    width: Float,
    r: Float,
    cornerWeight: Float,
) {
    val key = SheetCornerKey((r * 10f).toInt(), cornerWeight.toRawBits())
    val points = topSheetCornerSamples[key] ?: sampleQuarterLpCorner(r, cornerWeight).also {
        topSheetCornerSamples.put(key, it)
    }
    val count = points.size / 2
    // 左上连续圆角：i 递增时 (r - y, r - x) 从 (0, r) 顺时针过渡到 (r, 0)。
    for (i in 0 until count) {
        val x = points[i * 2]
        val y = points[i * 2 + 1]
        path.lineTo(r - y, r - x)
    }
    path.lineTo(width - r, 0f)
    // 右上连续圆角：i 递增时 (width - r + x, r - y) 从 (width - r, 0) 顺时针过渡到 (width, r)。
    for (i in 0 until count) {
        val x = points[i * 2]
        val y = points[i * 2 + 1]
        path.lineTo(width - r + x, r - y)
    }
}

private fun sampleQuarterLpCorner(radiusPx: Float, cornerWeight: Float): FloatArray {
    val weight = cornerWeight.coerceAtLeast(2f).toDouble()
    val diagonal = 0.5.pow(1.0 / weight)
    val segments = ceil(sqrt(radiusPx * (weight - 1.0) * diagonal / (4.0 * 0.05)))
        .toInt()
        .coerceIn(4, 48)
    val halfCorner = DoubleArray(segments + 1) { index ->
        (1.0 - (diagonal * index / segments).pow(weight)).pow(1.0 / weight)
    }
    val total = segments * 2 + 1
    val coords = FloatArray(total * 2)
    for (index in 0..segments * 2) {
        val firstHalf = index <= segments
        val halfIndex = if (firstHalf) index else segments * 2 - index
        val a = diagonal * halfIndex / segments
        val b = halfCorner[halfIndex]
        coords[index * 2] = (radiusPx * if (firstHalf) a else b).toFloat()
        coords[index * 2 + 1] = (radiusPx * if (firstHalf) b else a).toFloat()
    }
    return coords
}

/**
 * 用低对比的框面渐变和上沿柔光表现磨砂，不采样浮窗背后的其他 App。
 * 渐变与细边在软件画布上也能绘制，只有玻璃投影依赖硬件。
 */
@Composable
internal fun Modifier.assistantComposerSurface(
    surfaceColor: () -> Color,
    dark: Boolean,
    recordingProgress: () -> Float,
    recordingColor: Color,
): Modifier {
    val corner = 24.dp
    val shape = remember { GlassShape(corner, smoothing = 0f) }
    val shadersSupported = isRuntimeShaderSupported()
    return this.drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val base = surfaceColor()
        val lightTint = if (dark) Color(0xFFC4CAD5) else Color.White
        val shadeTint = if (dark) Color(0xFF101116) else Color(0xFF9CA6B7)
        fun tone(tint: Color, mix: Float): Color = lerp(base, tint.copy(alpha = base.alpha), mix)
        val face = if (dark) {
            Brush.verticalGradient(
                0f to tone(lightTint, 0.08f),
                0.22f to tone(lightTint, 0.035f),
                0.58f to base,
                1f to tone(shadeTint, 0.15f),
            )
        } else {
            Brush.verticalGradient(
                0f to tone(lightTint, 0.20f),
                0.28f to base,
                0.60f to tone(shadeTint, 0.045f),
                1f to tone(shadeTint, 0.12f),
            )
        }
        val rimColor = if (dark) Color(0x1AF2F3F6) else Color(0x72FFFFFF)
        val rim = Brush.verticalGradient(
            0f to rimColor,
            0.19f to rimColor.copy(alpha = rimColor.alpha * 0.35f),
            0.43f to rimColor.copy(alpha = 0f),
        )
        val rimWidth = 0.8.dp.toPx()
        val rimOffset = Offset(rimWidth / 2f, rimWidth / 2f)
        val rimRadius = (corner.toPx().coerceAtMost(size.minDimension * 0.5f) - rimWidth / 2f)
            .coerceAtLeast(0f)
        val recordingWidth = Stroke(width = 1.15.dp.toPx())
        onDrawBehind {
            if (shadersSupported && drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                drawGlassShadow(shape, GlassShadows.Regular, alpha = 1f)
            }
            drawOutline(outline, face)
            if (size.minDimension > rimWidth) {
                drawRoundRect(
                    brush = rim,
                    topLeft = rimOffset,
                    size = Size(size.width - rimWidth, size.height - rimWidth),
                    cornerRadius = CornerRadius(rimRadius),
                    style = Stroke(width = rimWidth),
                )
            }
            val progress = recordingProgress()
            if (progress > 0.01f) {
                drawOutline(outline, recordingColor.copy(alpha = recordingColor.alpha * progress), style = recordingWidth)
            }
        }
    }.clip(shape)
}

internal enum class AssistantCapsuleElevation {
    Composer,
    Chip,
    InlineControl,
}

/**
 * 语音助手悬浮胶囊表面：硬件加速画布上启用投影，软件画布或窗口切换期回退为同轮廓纯色填充与细描边。
 */
@Composable
internal fun Modifier.assistantCapsule(
    surfaceColor: Color,
    strokeColor: Color,
    dark: Boolean,
    elevation: AssistantCapsuleElevation = AssistantCapsuleElevation.Composer,
    highlightProgress: Float = 0f,
    highlightColor: Color = Color.Unspecified,
    interactive: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
    pressMotion: AssistantPressMotion? = null,
    shape: Shape = CircleShape,
    strokeWidth: Dp = 0.75.dp,
): Modifier {
    val shadow = when (elevation) {
        AssistantCapsuleElevation.Composer -> Shadow(
            radius = 10.dp,
            color = Color.Black,
            alpha = 0.08f,
        )
        AssistantCapsuleElevation.Chip -> Shadow(
            radius = if (dark) 8.dp else 14.dp,
            color = Color.Black,
            alpha = if (dark) 0.28f else 0.10f,
        )
        AssistantCapsuleElevation.InlineControl -> null
    }
    val feedback = if (interactive && interactionSource != null) {
        Modifier.assistantButtonFeedback(dark, interactionSource, enabled = true)
    } else {
        Modifier
    }
    val shadowContext = LocalGraphicsContext.current.shadowContext
    val shadowPainter = remember(shadowContext, shadow, shape) {
        shadow?.let { shadowContext.createDropShadowPainter(shape, it) }
    }
    return this
        .then(if (pressMotion == null) Modifier else Modifier.graphicsLayer {
            scaleX = pressMotion.scale.value
            scaleY = pressMotion.scale.value
        })
        .drawBehind {
            if (shadowPainter != null && drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                with(shadowPainter) { draw(size) }
            }
            val outline = shape.createOutline(size, layoutDirection, this)
            drawOutline(outline, surfaceColor)
            if (strokeColor.alpha > 0f) {
                drawOutline(outline, strokeColor, style = Stroke(width = strokeWidth.toPx()))
            }
            if (highlightProgress > 0.01f && highlightColor != Color.Unspecified) {
                drawOutline(
                    outline = outline,
                    color = highlightColor.copy(alpha = highlightColor.alpha * highlightProgress),
                    style = Stroke(width = 1.15.dp.toPx()),
                )
            }
        }
        .clip(shape)
        .then(feedback)
}

internal enum class AssistantGlyphKind {
    Voice,
    Send,
    Stop,
    Keyboard,
}

/**
 * 助手胶囊内部动作图标，避免旧矢量自带实心外圈放进圆形按钮后形成双层套环。
 */
@Composable
internal fun AssistantActionGlyph(
    kind: AssistantGlyphKind,
    tint: Color,
    modifier: Modifier = Modifier.size(20.dp),
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val u = minOf(w, h) / 24f
        when (kind) {
            AssistantGlyphKind.Voice -> {
                val stroke = 2.15f * u
                val centerY = h * 0.5f
                val bars = floatArrayOf(
                    6.2f, 3.0f,
                    10.1f, 6.6f,
                    13.9f, 4.8f,
                    17.8f, 2.6f,
                )
                for (i in bars.indices step 2) {
                    val x = bars[i] * u
                    val halfSpan = bars[i + 1] * u
                    drawLine(
                        color = tint,
                        start = Offset(x, centerY - halfSpan),
                        end = Offset(x, centerY + halfSpan),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
            }
            AssistantGlyphKind.Send -> {
                val stroke = 2.25f * u
                val centerX = w * 0.5f
                val topY = 5.6f * u
                val bottomY = 18.4f * u
                drawLine(
                    color = tint,
                    start = Offset(centerX, bottomY),
                    end = Offset(centerX, topY + 0.6f * u),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                val wing = Path().apply {
                    moveTo(6.8f * u, 11.0f * u)
                    lineTo(centerX, topY)
                    lineTo(17.2f * u, 11.0f * u)
                }
                drawPath(
                    path = wing,
                    color = tint,
                    style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            AssistantGlyphKind.Stop -> {
                val side = 9.4f * u
                val topLeft = Offset((w - side) * 0.5f, (h - side) * 0.5f)
                drawRoundRect(
                    color = tint,
                    topLeft = topLeft,
                    size = Size(side, side),
                    cornerRadius = CornerRadius(2.5f * u, 2.5f * u),
                )
            }
            AssistantGlyphKind.Keyboard -> {
                val stroke = 1.75f * u
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(3.0f * u, 5.2f * u),
                    size = Size(18.0f * u, 13.6f * u),
                    cornerRadius = CornerRadius(3.4f * u, 3.4f * u),
                    style = Stroke(width = stroke),
                )
                val keyRadius = 1.05f * u
                for (rowY in floatArrayOf(9.2f, 12.2f)) {
                    for (colX in floatArrayOf(7.2f, 10.4f, 13.6f, 16.8f)) {
                        drawCircle(color = tint, radius = keyRadius, center = Offset(colX * u, rowY * u))
                    }
                }
                drawLine(
                    color = tint,
                    start = Offset(8.2f * u, 15.5f * u),
                    end = Offset(15.8f * u, 15.5f * u),
                    strokeWidth = 1.7f * u,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

private val AiOrbColors = listOf(
    Color(0xFF3B82F6),
    Color(0xFF8B5CF6),
    Color(0xFFEC4899),
    Color(0xFFF59E0B),
    Color(0xFF3B82F6),
)

/**
 * 语音胶囊前导流体律动指示器：在绘制阶段直接读取麦克风电平，聆听时驱动四根多彩声波柱，
 * 识别阶段平滑切入旋转光环，不叠加浑浊底圈。
 */
@Composable
internal fun AssistantVoiceOrb(
    phase: EtaSpeechPhase,
    level: () -> Float,
    modifier: Modifier = Modifier.size(22.dp),
) {
    val transition = rememberInfiniteTransition(label = "assistant_voice_orb")
    val orbitPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "assistant_voice_orb_phase",
    )
    val spinDegrees by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "assistant_voice_orb_spin",
    )
    Canvas(modifier = modifier) {
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        val radius = size.minDimension * 0.5f
        val gradient = Brush.linearGradient(
            colors = listOf(Color(0xFF3B82F6), Color(0xFF8B5CF6), Color(0xFFEC4899)),
            start = Offset(0f, size.height),
            end = Offset(size.width, 0f),
        )
        if (phase == EtaSpeechPhase.RECOGNIZING) {
            val arcRadius = radius * 0.72f
            drawCircle(
                color = Color(0xFF8B5CF6).copy(alpha = 0.18f),
                radius = arcRadius,
                center = center,
                style = Stroke(width = 2.0.dp.toPx()),
            )
            drawArc(
                brush = Brush.sweepGradient(AiOrbColors, center),
                startAngle = spinDegrees,
                sweepAngle = 250f,
                useCenter = false,
                topLeft = Offset(center.x - arcRadius, center.y - arcRadius),
                size = Size(arcRadius * 2f, arcRadius * 2f),
                style = Stroke(width = 2.1.dp.toPx(), cap = StrokeCap.Round),
            )
        } else {
            val energy = level().coerceIn(0f, 1f)
            val stroke = 2.2.dp.toPx()
            val spacing = 4.0.dp.toPx()
            val startX = center.x - spacing * 1.5f
            val baseSpans = floatArrayOf(0.24f, 0.44f, 0.34f, 0.22f)
            val phaseOffsets = floatArrayOf(0f, 1.15f, 2.35f, 3.6f)
            for (index in 0 until 4) {
                val idleWave = (sin(orbitPhase + phaseOffsets[index]) * 0.5f + 0.5f) * 0.16f
                val voiceBoost = energy * (if (index == 1 || index == 2) 0.46f else 0.30f)
                val halfSpan = (radius * (baseSpans[index] + idleWave + voiceBoost))
                    .coerceIn(stroke * 0.65f, radius * 0.86f)
                val x = startX + index * spacing
                drawLine(
                    brush = gradient,
                    start = Offset(x, center.y - halfSpan),
                    end = Offset(x, center.y + halfSpan),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}
