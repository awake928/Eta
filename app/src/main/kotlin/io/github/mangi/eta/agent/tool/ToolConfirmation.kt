package io.github.mangi.eta.agent.tool

/**
 * 工具执行前的用户确认结果。
 *
 * - [APPROVED]：用户点了允许，照常执行。
 * - [DENIED]：用户在场并点了拒绝，不重试，把拒绝结果交回模型改道。
 * - [SUSPENDED]：没人应答（超时、界面已离开、无人值守）。这不是拒绝，
 *   而是「没人做这个决定」——执行器据此终止整轮，不留重试窗口。
 *
 * 拒绝与无人应答都作为终态处理，区别在于模型能不能继续：拒绝后可以提替代方案，
 * 无人应答后本轮直接结束。
 */
internal enum class ToolConfirmationDecision {
    APPROVED,
    DENIED,
    SUSPENDED,
    ;

    /** 跨进程传递用的取值：approved／denied／suspended。 */
    val wireValue: String get() = name.lowercase()
}

/**
 * 危险动作没有得到用户应答。
 *
 * 抛出即表示本轮到此为止：既不复用等待，也不允许模型换个路径把同一动作再做一遍。
 */
internal class ToolConfirmationUnansweredException(
    val category: String,
) : RuntimeException("Tool confirmation unanswered: $category")

/** 风险规则和逐工具确认只产生一个决定；领域工具以真实子动作向用户说明。 */
internal data class ToolConfirmationAssessment(
    val name: String,
    val risk: ToolRisk?,
    val required: Boolean,
    val summary: String? = null,
)
