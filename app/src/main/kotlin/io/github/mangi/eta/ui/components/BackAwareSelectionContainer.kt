package io.github.mangi.eta.ui.components

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState

/**
 * 与 [SelectionContainer] 行为一致，但选择处于激活状态时接管系统返回。
 *
 * Compose 的文本选择工具条以窗口级浮动 ActionMode 呈现，不进入 Activity 的“返回先取消
 * ActionMode”那条链路，因此返回手势会直接穿透到外层导航；在栈底的聊天页就会把 Activity
 * finish 掉。这里在选择非空时注册返回拦截：先清掉选择、收起工具条，不再向上传递。
 */
@Composable
fun BackAwareSelectionContainer(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val state = rememberSelectionState()
    val hasSelection by remember(state) {
        derivedStateOf { state.selectedTexts.any { it.isNotEmpty() } }
    }
    val backState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = backState,
        isBackEnabled = hasSelection,
        onBackCompleted = { state.clear() },
    )
    SelectionContainer(
        state = state,
        modifier = modifier,
        content = content,
    )
}
