package io.github.mangi.eta.agent.subagent

import io.github.mangi.eta.data.model.SubagentSettings

/** One ledger per parent run. A resume is another dispatch, not a free retry. */
internal class SubagentBudget(private val settings: SubagentSettings) {
    private var dispatched = 0
    private var total = 0L
    private val spent = mutableMapOf<String, LongArray>()

    @Synchronized
    fun admit(): Boolean {
        if (dispatched >= settings.dispatchLimit || exhausted()) return false
        dispatched++
        return true
    }

    private fun exhausted() = settings.totalBudget > 0 && total >= settings.totalBudget

    // Providers report cumulative usage for this invocation; never sum successive snapshots.
    inner class Meter(private val id: String) {
        private var input = 0L
        private var output = 0L

        fun reached(usage: SubagentUsageSnapshot?): Boolean = synchronized(this@SubagentBudget) {
            val entry = spent.getOrPut(id) { LongArray(2) }
            if (usage != null) {
                val nextInput = maxOf(input, usage.uncachedInput.toLong())
                val nextOutput = maxOf(output, usage.outputTokens.toLong())
                entry[0] += nextInput - input
                entry[1] += nextOutput - output
                total += (nextInput - input) + (nextOutput - output)
                input = nextInput
                output = nextOutput
            }
            exhausted() || (settings.inputBudget > 0 && entry[0] >= settings.inputBudget) ||
                (settings.outputBudget > 0 && entry[1] >= settings.outputBudget)
        }
    }
}
