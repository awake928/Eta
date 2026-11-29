package io.github.mangi.eta.ui.components.chat

import android.content.Context
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

/** 一条后台任务在界面上的投影；只保留渲染要用的字段。 */
internal data class BackgroundTaskUi(
    val id: String,
    val label: String,
    val isService: Boolean,
)

private const val STATE_FILE = "background-tasks.json"

/** 超过这个时间没更新，说明 Runtime 已经没了，别把陈旧的快照当活的。 */
private const val STALE_MS = 90_000L

/** 与排队条同一个容器圆角，两条并排时不显突兀。 */
private val StripCornerRadius = 16.dp

/**
 * 后台任务状态条：贴在输入框正上方，只在有任务时出现。
 *
 * 容器与排版刻意对齐 `AgentChatQueueStrip`：同一套 squircle 表面、主题色和圆角，
 * 两条件同时出现时看起来是同一族元素，而不是外挂进来的一块。
 */
@Composable
internal fun BackgroundTaskStrip(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var tasks by remember { mutableStateOf(emptyList<BackgroundTaskUi>()) }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    DisposableEffect(context) {
        tasks = readBackgroundTasks(context)
        // 监听家目录下 background-tasks.json：Runtime 每次 publishState 写文件时 inotify 立即回调，
        // 不再按固定间隔轮询；监听父目录，文件尚未创建或被删后重建也能覆盖到。
        val observer = object : FileObserver(
            context.filesDir,
            FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.CREATE or FileObserver.DELETE,
        ) {
            override fun onEvent(event: Int, path: String?) {
                if (path == STATE_FILE) {
                    mainHandler.post { tasks = readBackgroundTasks(context) }
                }
            }
        }
        observer.startWatching()
        onDispose { observer.stopWatching() }
    }

    AnimatedVisibility(
        visible = tasks.isNotEmpty(),
        enter = fadeIn(tween(160)) + expandVertically(
            animationSpec = tween(180),
            expandFrom = Alignment.Bottom,
        ),
        exit = fadeOut(tween(100)) + shrinkVertically(tween(150)),
    ) {
        val jobCount = tasks.count { !it.isService }
        val serviceCount = tasks.count { it.isService }
        val summary = buildString {
            if (jobCount > 0) append("后台 $jobCount 个任务")
            if (jobCount > 0 && serviceCount > 0) append(" · ")
            if (serviceCount > 0) append("$serviceCount 个服务")
        }

        Row(
            modifier = modifier
                .squircleSurface(
                    color = MiuixTheme.colorScheme.surfaceContainer,
                    cornerRadius = StripCornerRadius,
                )
                .squircleBorder(
                    width = 0.5.dp,
                    color = MiuixTheme.colorScheme.outline.copy(alpha = 0.55f),
                    cornerRadius = StripCornerRadius,
                )
                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PulsingDot()
            Text(
                text = summary,
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.primary,
                maxLines = 1,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

/** 和排队条那个 6dp 小圆点同一个尺度，用呼吸代替转圈，避免两条动画互相抢。 */
@Composable
private fun PulsingDot() {
    val transition = rememberInfiniteTransition(label = "bg-task-dot")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1_000),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "bg-task-dot-alpha",
    )
    Box(
        modifier = Modifier
            .size(6.dp)
            .clip(CircleShape)
            .alpha(alpha)
            .background(MiuixTheme.colorScheme.primary),
    )
}

private fun readBackgroundTasks(context: Context): List<BackgroundTaskUi> {
    val file = File(context.filesDir, STATE_FILE)
    if (!file.exists()) return emptyList()
    return runCatching {
        val json = JSONObject(file.readText())
        if (System.currentTimeMillis() - json.optLong("updated_at") > STALE_MS) {
            return@runCatching emptyList()
        }
        val array = json.optJSONArray("tasks") ?: JSONArray()
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            if (!item.optBoolean("running")) return@mapNotNull null
            BackgroundTaskUi(
                id = item.optString("id"),
                label = item.optString("label").ifBlank { "后台任务" },
                isService = item.optString("kind") == "service",
            )
        }
    }.getOrDefault(emptyList())
}
