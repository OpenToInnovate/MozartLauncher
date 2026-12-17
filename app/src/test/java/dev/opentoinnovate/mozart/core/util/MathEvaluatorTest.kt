package dev.opentoinnovate.mozart.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MathEvaluatorTest {

    @Test
    fun evaluatesArithmeticWithOperatorPrecedence() {
        assertEquals("14", MathEvaluator.evaluate("2 + 3 * 4"))
        assertEquals("20", MathEvaluator.evaluate("(2 + 3) * 4"))
        assertEquals("126", MathEvaluator.evaluate("42 * 3"))
        assertEquals("2.5", MathEvaluator.evaluate("10 / 4"))
        assertEquals("-5", MathEvaluator.evaluate("-8 + 3"))
    }

    @Test
    fun rejectsPlainTextAndSingleNumbersWithoutOperators() {
        assertNull(MathEvaluator.evaluate("maps"))
        assertNull(MathEvaluator.evaluate("42"))
        assertNull(MathEvaluator.evaluate("10 / 0"))
        assertNull(MathEvaluator.evaluate(""))
        assertNull(MathEvaluator.evaluate("12 + "))
    }
}
