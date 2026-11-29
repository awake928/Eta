package io.github.mangi.eta.ui.components.chat

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Text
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

/**
 * 后台任务状态条：贴在输入框正上方，只在有任务时出现。
 *
 * 数据来自 Runtime 每秒写出的快照文件；job 跑在 agent 进程，界面拿不到那个进程的内存。
 */
@Composable
internal fun BackgroundTaskStrip(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var tasks by remember { mutableStateOf(emptyList<BackgroundTaskUi>()) }

    LaunchedEffect(Unit) {
        while (true) {
            tasks = readBackgroundTasks(context)
            // 有任务时跟得紧一点，没任务时降频：读的只是一个小文件，但没必要一直踩。
            delay(if (tasks.isEmpty()) 5_000 else 2_000)
        }
    }

    AnimatedVisibility(
        visible = tasks.isNotEmpty(),
        enter = fadeIn(tween(180)) + expandVertically(tween(180)),
        exit = fadeOut(tween(140)) + shrinkVertically(tween(140)),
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
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(SurfaceFill)
                .border(1.dp, SurfaceBorder, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Spinner()
            Text(
                text = summary,
                style = MiuixTheme.textStyles.body2,
                color = SubText,
                fontSize = 12.sp,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            tasks.firstOrNull()?.label?.let { label ->
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.body2,
                    color = FaintText,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun Spinner() {
    val transition = rememberInfiniteTransition(label = "bg-task-spinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1_100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "bg-task-spinner-angle",
    )
    Box(
        modifier = Modifier
            .size(11.dp)
            .rotate(angle)
            .background(Accent, CircleShape)
            .padding(3.dp)
            .background(SurfaceFill, CircleShape),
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

private val SurfaceFill = androidx.compose.ui.graphics.Color(0xFF1C1C20)
private val SurfaceBorder = androidx.compose.ui.graphics.Color(0xFF2A2A31)
private val Accent = androidx.compose.ui.graphics.Color(0xFF4285F4)
private val SubText = androidx.compose.ui.graphics.Color(0xFF9A9AA3)
private val FaintText = androidx.compose.ui.graphics.Color(0xFF61616A)
