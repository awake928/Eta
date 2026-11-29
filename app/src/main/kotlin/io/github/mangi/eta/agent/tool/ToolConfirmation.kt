package io.github.mangi.eta.agent.tool

/**
 * 工具执行前的用户确认结果。
 *
 * - [APPROVED]：用户点了允许，照常执行。
 * - [DENIED]：用户点了拒绝，不重试，把拒绝结果交回模型改道。
 * - [SUSPENDED]：没人处理（超时或界面已离开），本步挂起并把控制权还回去。
 *
 * 拒绝与挂起都作为工具结果回给模型，但语义不同：拒绝是终态，挂起是可恢复。
 */
internal enum class ToolConfirmationDecision {
    APPROVED,
    DENIED,
    SUSPENDED,
    ;

    /** 跨进程传递用的取值：approved／denied／suspended。 */
    val wireValue: String get() = name.lowercase()
}
