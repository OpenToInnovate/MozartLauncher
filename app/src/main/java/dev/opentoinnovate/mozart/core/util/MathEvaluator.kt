package dev.opentoinnovate.mozart.core.util

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Safe recursive-descent arithmetic evaluator for Niagara-style instant search math.
 * Returns `null` unless the query contains an arithmetic operator and parses cleanly.
 */
object MathEvaluator {

    fun evaluate(query: String): String? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null

        var hasOperator = false
        for (ch in trimmed) {
            when {
                ch.isDigit() || ch == '.' || ch == ' ' -> Unit
                ch == '+' || ch == '-' || ch == '*' || ch == '/' || ch == '×' || ch == '÷' -> hasOperator = true
                ch == '(' || ch == ')' -> Unit
                else -> return null
            }
        }
        if (!hasOperator) return null

        val normalized = trimmed.replace('×', '*').replace('÷', '/')
        val parser = Parser(normalized)
        val value = parser.parseExpression() ?: return null
        parser.skipSpaces()
        if (!parser.isAtEnd()) return null
        if (!value.isFinite()) return null

        return formatNumber(value)
    }

    private fun formatNumber(value: Double): String {
        val roundedLong = value.roundToLong()
        if (abs(value - roundedLong.toDouble()) < 1e-9 && abs(value) < 1e15) {
            return roundedLong.toString()
        }
        val formatted = String.format(java.util.Locale.US, "%.6f", value)
            .trimEnd('0')
            .trimEnd('.')
        return if (formatted == "-0") "0" else formatted
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipSpaces() {
            while (pos < src.length && src[pos] == ' ') pos++
        }

        fun parseExpression(): Double? {
            var left = parseTerm() ?: return null
            while (true) {
                skipSpaces()
                if (pos >= src.length) break
                val op = src[pos]
                if (op != '+' && op != '-') break
                pos++
                val right = parseTerm() ?: return null
                left = if (op == '+') left + right else left - right
            }
            return left
        }

        private fun parseTerm(): Double? {
            var left = parseFactor() ?: return null
            while (true) {
                skipSpaces()
                if (pos >= src.length) break
                val op = src[pos]
                if (op != '*' && op != '/') break
                pos++
                val right = parseFactor() ?: return null
                if (op == '/') {
                    if (abs(right) < 1e-12) return null
                    left /= right
                } else {
                    left *= right
                }
            }
            return left
        }

        private fun parseFactor(): Double? {
            skipSpaces()
            if (pos >= src.length) return null
            val ch = src[pos]
            if (ch == '+') {
                pos++
                return parseFactor()
            }
            if (ch == '-') {
                pos++
                val v = parseFactor() ?: return null
                return -v
            }
            if (ch == '(') {
                pos++
                val inner = parseExpression() ?: return null
                skipSpaces()
                if (pos >= src.length || src[pos] != ')') return null
                pos++
                return inner
            }
            val start = pos
            var seenDot = false
            var seenDigit = false
            while (pos < src.length) {
                val c = src[pos]
                if (c.isDigit()) {
                    seenDigit = true
                    pos++
                } else if (c == '.' && !seenDot) {
                    seenDot = true
                    pos++
                } else {
                    break
                }
            }
            if (!seenDigit) return null
            return src.substring(start, pos).toDoubleOrNull()
        }
    }
}
