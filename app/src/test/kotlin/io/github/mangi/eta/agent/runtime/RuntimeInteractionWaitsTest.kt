package io.github.mangi.eta.agent.runtime

import io.github.mangi.eta.agent.tool.ChoiceAnswer
import io.github.mangi.eta.agent.tool.ToolConfirmationDecision
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeInteractionWaitsTest {
    @Test
    fun confirmationCanBeAnsweredDuringPublication() {
        val waits = RuntimeInteractionWaits(60_000, ToolConfirmationDecision.SUSPENDED)
        val result = waits.await("run", "call", AgentRunController()) {
            assertFalse(waits.resolve("other-run", "call", ToolConfirmationDecision.DENIED))
            assertTrue(waits.resolve("run", "call", ToolConfirmationDecision.APPROVED))
        }

        assertEquals(ToolConfirmationDecision.APPROVED, result)
        assertFalse(waits.resolve("run", "call", ToolConfirmationDecision.DENIED))
    }

    @Test
    fun choiceCanBeAnsweredDuringPublication() {
        val waits = RuntimeInteractionWaits(120_000, ChoiceAnswer.EMPTY)
        val answer = ChoiceAnswer("custom", "My answer")

        assertEquals(answer, waits.await("run", "call", AgentRunController()) {
            assertTrue(waits.resolve("run", "call", answer))
        })
        assertFalse(waits.resolve("run", "call", answer))
    }

    @Test
    fun cancellingRunReleasesBothInteractionWaitsWithoutWaitingForTimeout() {
        val confirmations = RuntimeInteractionWaits(60_000, ToolConfirmationDecision.SUSPENDED)
        val choices = RuntimeInteractionWaits(120_000, ChoiceAnswer.EMPTY)
        val controller = AgentRunController()
        val published = CountDownLatch(2)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val confirmation = workers.submit(Callable {
                confirmations.await("run", "confirm", controller) { published.countDown() }
            })
            val choice = workers.submit(Callable {
                choices.await("run", "choose", controller) { published.countDown() }
            })
            assertTrue(published.await(5, TimeUnit.SECONDS))

            controller.cancel()

            assertFalse(confirmations.resolve("run", "confirm", ToolConfirmationDecision.APPROVED))
            assertFalse(choices.resolve("run", "choose", ChoiceAnswer("option", "")))
            assertEquals(ToolConfirmationDecision.SUSPENDED, confirmation.get(5, TimeUnit.SECONDS))
            assertEquals(ChoiceAnswer.EMPTY, choice.get(5, TimeUnit.SECONDS))
        } finally {
            controller.cancel()
            workers.shutdownNow()
        }
    }

    @Test(expected = AgentRunCancelledException::class)
    fun alreadyCancelledRunDoesNotPublishOrRetainWait() {
        val waits = RuntimeInteractionWaits(120_000, ChoiceAnswer.EMPTY)
        val controller = AgentRunController().also { it.cancel() }
        try {
            waits.await("run", "call", controller) { error("Cancelled run published a card") }
        } finally {
            assertFalse(waits.resolve("run", "call", ChoiceAnswer("option", "")))
        }
    }
}
