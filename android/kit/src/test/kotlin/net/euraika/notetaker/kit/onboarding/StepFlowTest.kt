package net.euraika.notetaker.kit.onboarding

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StepFlowTest {
    @Test fun aStepAdvancesOnceHoweverManyTimesItIsFinished() {
        // the permission prompt makes the app pause then resume: the return and the button both say "done"
        val flow = StepFlow(listOf("welcome", "mic", "speech", "ready"))
        assertTrue(flow.advance("welcome"))
        assertEquals("mic", flow.current)
        assertTrue(flow.advance("mic"))
        assertFalse(flow.advance("mic"))
        assertEquals("speech", flow.current)
    }

    @Test fun theLastStepFinishesTheFlow() {
        val flow = StepFlow(listOf("welcome", "ready"))
        assertTrue(flow.advance("welcome"))
        assertFalse(flow.finished)
        assertTrue(flow.advance("ready"))
        assertTrue(flow.finished)
        assertNull(flow.current)
        assertFalse(flow.advance("ready"))
        assertEquals(1, flow.index)
    }

    @Test fun itCanStartPartWay() {
        val flow = StepFlow(listOf("welcome", "mic", "ready"), startingAt = "mic")
        assertEquals("mic", flow.current)
        assertEquals(1, flow.index)
        assertEquals(3, flow.count)
    }
}
