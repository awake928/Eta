package io.github.mangi.eta.ui.components

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState

/**
 * 与 [SelectionContainer] 行为一致；窗口提供导航事件分发器时，优先用系统返回清除选区。
 *
 * Compose 的文本选择工具条以窗口级浮动 ActionMode 呈现，不进入 Activity 的“返回先取消
 * ActionMode”那条链路，因此返回手势会直接穿透到外层导航；在栈底的聊天页就会把 Activity
 * finish 掉。系统助理的 Service 浮窗没有 Compose 导航事件分发器，继续使用普通选字和复制。
 */
@Composable
fun BackAwareSelectionContainer(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val state = rememberSelectionState()
    if (LocalNavigationEventDispatcherOwner.current != null) {
        val hasSelection by remember(state) {
            derivedStateOf { state.selectedTexts.any { it.isNotEmpty() } }
        }
        val backState = rememberNavigationEventState(NavigationEventInfo.None)
        NavigationBackHandler(
            state = backState,
            isBackEnabled = hasSelection,
            onBackCompleted = { state.clear() },
        )
    }
    SelectionContainer(
        state = state,
        modifier = modifier,
        content = content,
    )
}
