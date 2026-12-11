package io.github.mangi.eta.agent.voice.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.AssistantAttachmentPick
import io.github.mangi.eta.ui.components.chat.AttachmentMenu
import io.github.mangi.eta.ui.components.chat.PendingFileReferenceStrip
import io.github.mangi.eta.ui.components.chat.decodeDataUrlBitmap
import io.github.mangi.eta.ui.model.PendingFileReferenceUi
import io.github.mangi.eta.ui.model.PendingImageUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

private val ComposerModeEasing = CubicBezierEasing(0.20f, 0f, 0f, 1f)
private val AssistantActionButtonSize = 38.dp
private const val AssistantNeutralActionIconAlpha = 0.42f
// Matches the ColorOS keyboard send key (RGB 97, 111, 242).
private val AssistantSendActionColor = Color(0xFF616FF2)

internal data class AssistantAttachmentsUi(
    val images: List<PendingImageUi> = emptyList(),
    val imeRestorePreviewIds: Set<String> = emptySet(),
    val files: List<PendingFileReferenceUi> = emptyList(),
    val busy: Boolean = false,
    val onPick: (AssistantAttachmentPick) -> Unit = {},
    val onPath: (String) -> Unit = {},
    val onRemoveImage: (String) -> Unit = {},
    val onRemoveFile: (String) -> Unit = {},
    val enabled: Boolean = false,
)

@Composable
internal fun AssistantComposer(
    state: EtaVoiceUiState,
    input: TextFieldState,
    speech: EtaSpeechState,
    speechLevel: () -> Float,
    recognitionEnabled: Boolean,
    inputFocusRequestKey: Int,
    onInputFocus: () -> Unit,
    onMicrophone: (holdToTalk: Boolean) -> Unit,
    onCancelSpeech: () -> Unit,
    onFinishSpeech: () -> Unit,
    onOpenSpeechSettings: () -> Unit,
    onKeyboard: () -> Unit,
    keyboardVisible: Boolean,
    colors: EtaVoicePanelColors,
    onInputEdited: () -> Unit,
    onSubmit: () -> Unit,
    onStop: () -> Unit,
    attachments: AssistantAttachmentsUi,
    onAttachmentDismissHandlerChanged: ((() -> Boolean)?) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 按住说话期间保持输入栏：切换布局会移除正被按住的按钮，松手事件随之丢失。
    val voiceMode = recognitionEnabled && speech.active && !speech.holdToTalk && state.messages.isEmpty()

    var inputContainerTopPx by remember { mutableFloatStateOf(0f) }
    Column(
        modifier = if (attachments.enabled) {
            modifier.onGloballyPositioned { inputContainerTopPx = it.boundsInWindow().top }
        } else {
            modifier
        },
    ) {
        if (recognitionEnabled) EtaSpeechFeedback(speech, colors, onOpenSpeechSettings)
        if (attachments.enabled && !voiceMode) {
            AssistantAttachmentPreviews(attachments, colors)
        }
        AnimatedContent(
            targetState = voiceMode,
            transitionSpec = {
                val enter = fadeIn(tween(200, easing = ComposerModeEasing)) +
                    scaleIn(tween(220, easing = ComposerModeEasing), initialScale = 0.96f)
                val exit = fadeOut(tween(130, easing = FastOutSlowInEasing)) +
                    scaleOut(tween(140, easing = FastOutSlowInEasing), targetScale = 0.96f)
                enter togetherWith exit using SizeTransform(
                    clip = false,
                    sizeAnimationSpec = { _, _ -> spring(dampingRatio = 0.92f, stiffness = 500f) },
                )
            },
            contentAlignment = Alignment.BottomCenter,
            label = "assistant_input_mode",
        ) { isVoiceMode ->
            if (isVoiceMode) {
                AssistantVoiceEntry(
                    speech = speech,
                    speechLevel = speechLevel,
                    input = input,
                    colors = colors,
                    onKeyboard = onKeyboard,
                    onFinishSpeech = onFinishSpeech,
                )
            } else {
                AssistantInputBar(
                    state = state,
                    input = input,
                    speech = speech,
                    speechLevel = speechLevel,
                    recognitionEnabled = recognitionEnabled,
                    inputFocusRequestKey = inputFocusRequestKey,
                    onInputFocus = onInputFocus,
                    keyboardVisible = keyboardVisible,
                    onMicrophone = onMicrophone,
                    onCancelSpeech = onCancelSpeech,
                    onFinishSpeech = onFinishSpeech,
                    colors = colors,
                    onInputEdited = onInputEdited,
                    onSubmit = onSubmit,
                    onStop = onStop,
                    attachments = attachments,
                    inputContainerTopPx = inputContainerTopPx,
                    onAttachmentDismissHandlerChanged = onAttachmentDismissHandlerChanged,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun AssistantInputBar(
    state: EtaVoiceUiState,
    input: TextFieldState,
    speech: EtaSpeechState,
    speechLevel: () -> Float,
    recognitionEnabled: Boolean,
    inputFocusRequestKey: Int,
    onInputFocus: () -> Unit,
    keyboardVisible: Boolean,
    onMicrophone: (holdToTalk: Boolean) -> Unit,
    onCancelSpeech: () -> Unit,
    onFinishSpeech: () -> Unit,
    colors: EtaVoicePanelColors,
    onInputEdited: () -> Unit,
    onSubmit: () -> Unit,
    onStop: () -> Unit,
    attachments: AssistantAttachmentsUi,
    inputContainerTopPx: Float,
    onAttachmentDismissHandlerChanged: ((() -> Boolean)?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!speech.active && speech.hasFeedback) {
        LaunchedEffect(input) {
            val previous = input.text.toString()
            snapshotFlow { input.text.toString() }.first { it != previous }
            onInputEdited()
        }
    }
    // Attachments never turn the microphone into Send. Only gate the text-send action.
    val canSubmit = input.text.isNotBlank() && state.phase != EtaVoicePhase.PROCESSING
    val textSendEnabled = canSubmit && !attachments.busy
    val textSendBlocked = canSubmit && !textSendEnabled && !speech.active
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val windowInfo = LocalWindowInfo.current
    val inputEnabled = state.phase != EtaVoicePhase.PROCESSING && !speech.active
    LaunchedEffect(inputFocusRequestKey, inputEnabled) {
        if (inputFocusRequestKey < 0 || !inputEnabled) return@LaunchedEffect
        // 输入栏挂载且浮窗取得焦点后再连接 IME，避免动画切换时请求落在尚不存在的输入框上。
        withFrameNanos { }
        snapshotFlow { windowInfo.isWindowFocused }.first { it }
        focusRequester.requestFocus()
        withFrameNanos { }
        keyboard?.show()
    }
    var textFocused by remember { mutableStateOf(false) }
    val inputHighlighted = textFocused || keyboardVisible || speech.holdToTalk
    val inputBackground by animateColorAsState(
        targetValue = if (inputHighlighted) colors.focusedInput else colors.input,
        animationSpec = tween(190, easing = LinearOutSlowInEasing),
        label = "assistant_input_background",
    )
    // 输入框获得焦点时不再画 accent 描边（真机上一圈蓝边很廉价），
    // 只在按住说话时用 accent 描边提示录音态。
    val highlightProgress by animateFloatAsState(
        targetValue = if (speech.holdToTalk) 1f else 0f,
        animationSpec = tween(210, easing = FastOutSlowInEasing),
        label = "assistant_input_highlight",
    )
    val composerShape = remember { RoundedCornerShape(24.dp) }
    val contentColor = colors.inputPrimary
    val hintColor = if (speech.holdToTalk) colors.accent else colors.inputTertiary
    val glyphKind = when {
        speech.active && !speech.holdToTalk -> AssistantGlyphKind.Stop
        state.phase == EtaVoicePhase.PROCESSING -> AssistantGlyphKind.Stop
        speech.holdToTalk -> AssistantGlyphKind.Voice
        canSubmit || !recognitionEnabled -> AssistantGlyphKind.Send
        else -> AssistantGlyphKind.Voice
    }
    val trailingDescription = when {
        speech.active -> R.string.voice_finish_speech
        state.phase == EtaVoicePhase.PROCESSING -> R.string.action_stop
        canSubmit || !recognitionEnabled -> R.string.voice_send
        else -> R.string.voice_tap_to_speak
    }
    val trailingAction = when {
        speech.active -> onFinishSpeech
        state.phase == EtaVoicePhase.PROCESSING -> onStop
        canSubmit || !recognitionEnabled -> { { if (textSendEnabled) onSubmit() } }
        else -> { { onMicrophone(false) } }
    }
    val trailingEnabled = speech.phase != EtaSpeechPhase.RECOGNIZING &&
        (recognitionEnabled || canSubmit || state.phase == EtaVoicePhase.PROCESSING) &&
        !textSendBlocked
    val trailingContainerColor by animateColorAsState(
        targetValue = when {
            speech.holdToTalk -> AssistantSendActionColor
            speech.active || state.phase == EtaVoicePhase.PROCESSING -> colors.inputPrimary
            canSubmit && !textSendBlocked -> AssistantSendActionColor
            else -> colors.controlSurface
        },
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "assistant_trailing_bg",
    )
    val trailingIconTint by animateColorAsState(
        targetValue = when {
            speech.holdToTalk || (canSubmit && !textSendBlocked) -> colors.onAccent
            speech.active || state.phase == EtaVoicePhase.PROCESSING ->
                if (colors.dark) Color(0xFF17191E) else Color.White
            !trailingEnabled -> colors.inputTertiary.copy(alpha = AssistantNeutralActionIconAlpha)
            else -> colors.inputPrimary
        },
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "assistant_trailing_tint",
    )

    Row(
        modifier = modifier
            .heightIn(min = 56.dp)
            .assistantCapsule(
                surfaceColor = inputBackground,
                strokeColor = if (colors.inputStrokeTop.alpha > 0f) colors.inputStrokeTop else colors.chipStroke,
                strokeColorBottom = colors.inputStrokeBottom,
                strokeWidth = 0.75.dp,
                dark = colors.dark,
                elevation = AssistantCapsuleElevation.Composer,
                highlightProgress = highlightProgress,
                highlightColor = colors.accent.copy(alpha = if (colors.dark) 0.44f else 0.30f),
                interactive = true,
                // 与本体对话页输入栏同形：24dp 圆角矩形，不再用整圆胶囊。
                shape = composerShape,
            )
            // 顶部一道极淡的高光，补上面板纯黑时缺少的玻璃层次。
            .background(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0f to Color.White.copy(alpha = if (colors.dark) 0.05f else 0.62f),
                        0.5f to Color.Transparent,
                    ),
                ),
                shape = composerShape,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .padding(start = if (attachments.enabled) 6.dp else 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (attachments.enabled) {
            AssistantAttachmentButton(
                attachments = attachments,
                enabled = inputEnabled && !attachments.busy,
                inputContainerTopPx = inputContainerTopPx,
                colors = colors,
                onDismissHandlerChanged = onAttachmentDismissHandlerChanged,
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        BasicTextField(
            state = input,
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp, top = 9.dp, bottom = 9.dp)
                .onFocusChanged {
                    if (it.isFocused && !textFocused) onInputFocus()
                    textFocused = it.isFocused
                }
                .focusRequester(focusRequester),
            enabled = inputEnabled,
            textStyle = TextStyle(
                color = contentColor,
                fontSize = 15.5.sp,
                lineHeight = 22.sp,
            ),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            onKeyboardAction = { if (textSendEnabled) onSubmit() },
            decorator = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (input.text.isEmpty() && speech.holdToTalk) {
                        // 空态不再显示占位文案，仅在按住说话时提示松手发送。
                        Text(
                            text = stringResource(R.string.voice_release_to_send),
                            color = hintColor,
                            fontSize = 15.5.sp,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            },
        )
        AssistantTrailingButton(
            contentDescription = stringResource(trailingDescription),
            containerColor = trailingContainerColor,
            accentColor = colors.accent,
            holdingSpeech = speech.holdToTalk,
            speechLevel = speechLevel,
            enabled = trailingEnabled,
            holdToTalkAvailable = recognitionEnabled && !speech.active && !canSubmit && state.phase != EtaVoicePhase.PROCESSING,
            onClick = trailingAction,
            onHoldStart = { onMicrophone(true) },
            onHoldEnd = onFinishSpeech,
            onHoldCancel = onCancelSpeech,
        ) {
            AssistantTrailingGlyph(glyphKind, trailingIconTint)
        }
    }
}

@Composable
private fun AssistantAttachmentButton(
    attachments: AssistantAttachmentsUi,
    enabled: Boolean,
    inputContainerTopPx: Float,
    colors: EtaVoicePanelColors,
    onDismissHandlerChanged: ((() -> Boolean)?) -> Unit,
) {
    val hasAttachments = attachments.images.isNotEmpty() || attachments.files.isNotEmpty()
    val highlighted = enabled && hasAttachments
    val containerColor by animateColorAsState(
        targetValue = if (highlighted) AssistantSendActionColor else colors.controlSurface,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "assistant_attachment_bg",
    )
    val iconTint by animateColorAsState(
        targetValue = when {
            highlighted -> colors.onAccent
            enabled -> colors.inputTertiary.copy(alpha = AssistantNeutralActionIconAlpha)
            else -> colors.inputTertiary.copy(alpha = 0.26f)
        },
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "assistant_attachment_tint",
    )
    AttachmentMenu(
        inputContainerTopPx = inputContainerTopPx,
        anchorCornerRadius = AssistantActionButtonSize / 2,
        enabled = enabled,
        horizontalAlignment = Alignment.Start,
        onPick = attachments.onPick,
        onPath = attachments.onPath,
        onDismissHandlerChanged = onDismissHandlerChanged,
        anchorContent = { AssistantAttachmentAddGlyph(iconTint) },
    ) { anchorModifier, iconModifier, openMenu ->
        AssistantTrailingButton(
            contentDescription = stringResource(
                if (attachments.busy) R.string.page_busy_0212cc else R.string.ui_add_attachment_dba9e8,
            ),
            containerColor = containerColor,
            enabled = enabled,
            onClick = openMenu,
            modifier = anchorModifier,
        ) {
            if (attachments.busy) {
                CircularProgressIndicator(size = 19.dp, strokeWidth = 1.8.dp, modifier = iconModifier)
            } else {
                AssistantAttachmentAddGlyph(iconTint, iconModifier)
            }
        }
    }
}

@Composable
private fun AssistantAttachmentAddGlyph(tint: Color, modifier: Modifier = Modifier) {
    Icon(
        painter = rememberSymbolPainter(MiuixIcons.Symbol.Add),
        contentDescription = null,
        modifier = Modifier.size(19.dp).then(modifier),
        tint = tint,
    )
}

@Composable
private fun AssistantAttachmentPreviews(attachments: AssistantAttachmentsUi, colors: EtaVoicePanelColors) {
    if (attachments.images.isNotEmpty()) {
        val deferredIds = attachments.imeRestorePreviewIds
        var imeSettled by remember(deferredIds) { mutableStateOf(deferredIds.isEmpty()) }
        val density = LocalDensity.current
        val tileSizePx = with(density) { 56.dp.roundToPx() }
        if (!imeSettled) {
            val windowInfo = LocalWindowInfo.current
            val ime = WindowInsets.ime
            val target = WindowInsets.imeAnimationTarget
            LaunchedEffect(deferredIds, windowInfo, density, ime, target) {
                // Some IMEs never report animated insets (including hardware keyboard mode).
                // The timeout still reveals the previews when that happens.
                withTimeoutOrNull(750L) {
                    snapshotFlow { windowInfo.isWindowFocused }.first { it }
                    snapshotFlow {
                        val end = target.getBottom(density)
                        end > 0 && ime.getBottom(density) == end
                    }.first { it }
                    withFrameNanos { }
                }
                imeSettled = true
            }
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(attachments.images, key = { it.id }) { image ->
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.controlSurface),
                ) {
                    // Reserve the tile before the IME animates, but don't upload newly
                    // imported bitmaps during that transition. Existing tiles stay visible.
                    if (imeSettled || image.id !in deferredIds) {
                        val preview by produceState<ImageBitmap?>(null, image.id, tileSizePx) {
                            value = withContext(Dispatchers.Default) {
                                decodeDataUrlBitmap(image.dataUrl, maxDimensionPx = tileSizePx)
                            }
                        }
                        preview?.let { bitmap ->
                            Image(
                                bitmap = bitmap,
                                contentDescription = stringResource(R.string.chat_image_attachment),
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(32.dp)
                            .clickable(role = Role.Button) { attachments.onRemoveImage(image.id) },
                        contentAlignment = Alignment.TopEnd,
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                            contentDescription = stringResource(R.string.ui_remove_image_089db3),
                            tint = Color.White,
                            modifier = Modifier
                                .padding(4.dp)
                                .size(18.dp)
                                .background(Color.Black.copy(alpha = 0.58f), CircleShape)
                                .padding(3.dp),
                        )
                    }
                }
            }
        }
    }
    if (attachments.files.isNotEmpty()) {
        PendingFileReferenceStrip(
            references = attachments.files,
            onRemoveReference = attachments.onRemoveFile,
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
}

/**
 * 输入栏尾部按钮。空闲时长按进入按住说话：松手发送，手指移出按钮取消；
 * 长按触发后不再派发点击，避免松手时又按旧状态开始一次新的录音。
 */
@Composable
private fun AssistantTrailingButton(
    contentDescription: String,
    containerColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = Color.Unspecified,
    holdingSpeech: Boolean = false,
    speechLevel: () -> Float = { 0f },
    holdToTalkAvailable: Boolean = false,
    onHoldStart: () -> Unit = {},
    onHoldEnd: () -> Unit = {},
    onHoldCancel: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val press = rememberAssistantPressMotion()
    val currentClick by rememberUpdatedState(onClick)
    val currentHoldAvailable by rememberUpdatedState(holdToTalkAvailable)
    val currentHoldStart by rememberUpdatedState(onHoldStart)
    val currentHoldEnd by rememberUpdatedState(onHoldEnd)
    val currentHoldCancel by rememberUpdatedState(onHoldCancel)

    Box(
        modifier = modifier
            .size(AssistantActionButtonSize)
            .graphicsLayer {
                val scale = press.scale.value * if (holdingSpeech) 1.06f else 1f
                scaleX = scale
                scaleY = scale
            }
            .drawBehind {
                if (holdingSpeech) {
                    val pulse = speechLevel().coerceIn(0f, 1f)
                    drawCircle(
                        color = accentColor.copy(alpha = 0.22f + 0.22f * pulse),
                        radius = size.minDimension * (0.56f + 0.16f * pulse),
                    )
                }
            }
            .clip(CircleShape)
            .background(containerColor, CircleShape)
            // 键盘按键那种"凸起"感：顶部镜面 + 上亮下暗的内描边。两个主题共用同一套数值。
            .drawBehind {
                val radius = size.minDimension / 2f
                drawCircle(
                    brush = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.06f),
                        0.55f to Color.Transparent,
                    ),
                    radius = radius,
                )
                val keyStroke = 0.75.dp.toPx()
                drawCircle(
                    brush = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.22f),
                        1f to Color.White.copy(alpha = 0.06f),
                    ),
                    radius = radius - keyStroke / 2f,
                    style = Stroke(width = keyStroke),
                )
            }
            // 手势检测不产生无障碍动作；读屏用户只需要点击语义，按住说话依赖触摸时长不适合读屏。
            .semantics(mergeDescendants = true) {
                this.contentDescription = contentDescription
                role = Role.Button
                if (!enabled) disabled()
                onClick {
                    if (enabled) currentClick()
                    enabled
                }
            }
            .pointerInput(enabled, press) {
                if (!enabled) return@pointerInput
                var holding = false
                detectTapGestures(
                    onPress = {
                        press.press(size)
                        val released = tryAwaitRelease()
                        press.release()
                        if (holding) {
                            holding = false
                            if (released) currentHoldEnd() else currentHoldCancel()
                        }
                    },
                    onLongPress = {
                        if (currentHoldAvailable) {
                            holding = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentHoldStart()
                        }
                    },
                    onTap = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentClick()
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun AssistantTrailingGlyph(glyphKind: AssistantGlyphKind, iconTint: Color) {
    AnimatedContent(
        targetState = glyphKind,
        transitionSpec = {
            (fadeIn(tween(140)) + scaleIn(tween(170, easing = ComposerModeEasing), initialScale = 0.72f))
                .togetherWith(
                    fadeOut(tween(90)) + scaleOut(tween(110), targetScale = 0.72f),
                )
        },
        label = "assistant_trailing_glyph",
    ) { targetGlyph ->
        AssistantActionGlyph(
            kind = targetGlyph,
            tint = iconTint,
            modifier = Modifier.size(if (targetGlyph == AssistantGlyphKind.Stop) 18.dp else 19.dp),
        )
    }
}

/**
 * 语音聆听态采用“左侧自适应紧凑状态胶囊 + 右侧双独立圆形悬浮按钮”布局：
 * 空闲聆听时留出中部视野供底部多彩声波舒展，识别出实时文字时胶囊随内容自然向右生长。
 */
@Composable
private fun AssistantVoiceEntry(
    speech: EtaSpeechState,
    speechLevel: () -> Float,
    input: TextFieldState,
    colors: EtaVoicePanelColors,
    onKeyboard: () -> Unit,
    onFinishSpeech: () -> Unit,
) {
    val pillProgress = remember { Animatable(0f) }
    val keyboardProgress = remember { Animatable(0f) }
    val stopProgress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch {
            pillProgress.animateTo(1f, tween(220, easing = ComposerModeEasing))
        }
        launch {
            delay(55)
            keyboardProgress.animateTo(1f, tween(210, easing = ComposerModeEasing))
        }
        launch {
            delay(100)
            stopProgress.animateTo(1f, tween(220, easing = ComposerModeEasing))
        }
    }

    val hasTranscript = input.text.isNotBlank()
    val statusLabel = stringResource(
        if (speech.phase == EtaSpeechPhase.RECOGNIZING) {
            R.string.voice_recognizing
        } else {
            R.string.voice_listening
        },
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .graphicsLayer {
                        val p = pillProgress.value
                        alpha = p
                        val s = 0.92f + 0.08f * p
                        scaleX = s
                        scaleY = s
                    }
                    .animateContentSize(
                        animationSpec = spring(dampingRatio = 0.92f, stiffness = 480f),
                    )
                    .assistantCapsule(
                        surfaceColor = colors.chipBackground,
                        strokeColor = colors.chipStroke,
                        dark = colors.dark,
                        elevation = AssistantCapsuleElevation.Chip,
                        interactive = false,
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(start = 13.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AssistantVoiceOrb(
                    phase = speech.phase,
                    level = speechLevel,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                if (hasTranscript) {
                    Text(
                        text = input.text.toString(),
                        fontSize = 14.5.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.Normal,
                        color = colors.inputPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    AnimatedContent(
                        targetState = statusLabel,
                        transitionSpec = {
                            (fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 3 })
                                .togetherWith(fadeOut(tween(120)) + slideOutVertically(tween(120)) { -it / 3 })
                        },
                        label = "assistant_voice_status_label",
                    ) { text ->
                        Text(
                            text = text,
                            fontSize = 14.5.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.inputPrimary.copy(alpha = 0.88f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        AssistantFloatingRoundButton(
            glyphKind = AssistantGlyphKind.Keyboard,
            contentDescription = stringResource(R.string.voice_use_keyboard),
            surfaceColor = colors.chipBackground,
            strokeColor = colors.chipStroke,
            iconTint = colors.inputPrimary,
            dark = colors.dark,
            progress = keyboardProgress.value,
            enabled = keyboardProgress.value >= 0.4f,
            onClick = onKeyboard,
        )
        Spacer(Modifier.width(10.dp))
        AssistantFloatingRoundButton(
            glyphKind = AssistantGlyphKind.Stop,
            contentDescription = stringResource(R.string.voice_finish_speech),
            surfaceColor = colors.accent,
            strokeColor = Color.Transparent,
            iconTint = colors.onAccent,
            dark = colors.dark,
            progress = stopProgress.value,
            enabled = stopProgress.value >= 0.4f && speech.phase != EtaSpeechPhase.RECOGNIZING,
            onClick = onFinishSpeech,
        )
    }
}

@Composable
private fun AssistantFloatingRoundButton(
    glyphKind: AssistantGlyphKind,
    contentDescription: String,
    surfaceColor: Color,
    strokeColor: Color,
    iconTint: Color,
    dark: Boolean,
    progress: Float,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val press = rememberAssistantPressMotion()
    Box(
        modifier = Modifier
            .size(44.dp)
            .graphicsLayer {
                val entryScale = 0.84f + progress * 0.16f
                val totalScale = entryScale * press.scale.value
                alpha = progress
                scaleX = totalScale
                scaleY = totalScale
            }
            .assistantPressMotion(press, enabled = enabled)
            .assistantCapsule(
                surfaceColor = surfaceColor,
                strokeColor = strokeColor,
                dark = dark,
                elevation = AssistantCapsuleElevation.Chip,
                interactive = enabled,
                interactionSource = interactionSource,
            )
            .semantics(mergeDescendants = true) {
                this.contentDescription = contentDescription
                role = Role.Button
                if (!enabled) disabled()
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        AssistantActionGlyph(
            kind = glyphKind,
            tint = if (enabled) iconTint else iconTint.copy(alpha = 0.42f),
            modifier = Modifier.size(if (glyphKind == AssistantGlyphKind.Stop) 19.dp else 20.dp),
        )
    }
}
