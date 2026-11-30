package io.github.mangi.eta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 贴在对话底部、浮在内容上方的确认条。
 *
 * 材质沿用 Eta 的玻璃体系（[glassPanel] + 页面 Backdrop），和弹窗、底部工具栏是同一套；
 * 与 GlassDialog 的唯一区别在手势：这里只有卡片自身接收触摸，卡片外的空白不注册指针输入，
 * 事件会落到底下的消息列表，所以卡片挂着的时候对话照样能滑动、能读上面的清单。
 *
 * @param title 一句话说明，最多两行。
 * @param confirmText 动作按钮文案。
 * @param onConfirm 动作回调。
 * @param onCancel 取消回调。
 * @param modifier 根修饰符，由调用方决定底边距。
 * @param summary 命令摘要等次要信息，单行省略。
 * @param cancelText 取消按钮文案，为空时用默认「取消」。
 * @param destructive 破坏性动作：红色按钮并左置防误触。
 * @param backdrop 采样用的 Backdrop，传对话区的那个就能糊住底下的消息；为空时退回实心底色。
 */
@Composable
internal fun PendingConfirmBar(
    title: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    cancelText: String? = null,
    destructive: Boolean = false,
    backdrop: LayerBackdrop? = null,
) {
    val scheme = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val isDark = scheme.background.luminance() < 0.5f
    val shape = GlassShape(18.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            // 卡片范围内的点击就地消费，不再穿透到下面的消息；空白区域没有指针输入，手势照常下沉。
            .pointerInput(Unit) { detectTapGestures { } }
            .glassPanel(
                backdrop = backdrop,
                shape = shape,
                style = GlassDefaults.style(isDark),
                material = GlassMaterials.puredThinGlass(isDark),
                stroke = GlassEdgeStrokes.forTheme(
                    isDark = isDark,
                    light = GlassEdgeStrokes.SmallLight,
                    dark = GlassEdgeStrokes.SmallDark,
                ),
                shadow = GlassShadows.Float,
                shading = false,
                fallback = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(scheme.surfaceContainer),
            )
            .padding(horizontal = 15.dp, vertical = 13.dp),
    ) {
        Text(
            text = title,
            style = styles.body1,
            color = scheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!summary.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = summary,
                style = styles.footnote1,
                color = scheme.onSurfaceSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(11.dp))
        DialogActions(
            confirmText = confirmText,
            onCancel = onCancel,
            onConfirm = onConfirm,
            cancelText = cancelText,
            destructive = destructive,
            actionsFirst = destructive,
        )
    }
}
