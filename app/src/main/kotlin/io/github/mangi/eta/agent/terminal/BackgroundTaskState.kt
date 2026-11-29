package io.github.mangi.eta.agent.terminal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 后台任务快照的进程内共享点。
 *
 * Runtime 与 UI 跑在同一进程：Runtime 每次 publishState 把快照推到 [snapshot]，
 * UI 直接订阅这块内存，不再靠文件 + inotify（Android 14+ 对应用私有目录的 inotify 有限制，
 * 实测 FileObserver 在这台机器上收不到事件）。
 */
internal object BackgroundTaskState {
    private val _snapshot = MutableStateFlow<String?>(null)
    val snapshot: StateFlow<String?> = _snapshot

    fun publish(json: String) {
        if (_snapshot.value != json) _snapshot.value = json
    }
}
