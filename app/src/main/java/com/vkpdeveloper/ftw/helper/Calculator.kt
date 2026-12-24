package com.vkpdeveloper.ftw.helper

import com.vkpdeveloper.ftw.data.SearchResult

object Calculator {
    /** Far more than anyone writes, and far less than overflows the stack. */
    private const val MAX_DEPTH = 100

    private val mathPattern = Regex("^[\\d\\s\\+\\-\\*\\/\\(\\)\\^\\.%]+$")

    fun evaluate(input: String): SearchResult.Calculator? {
        val trimmed = input.trim()

        if (!mathPattern.matches(trimmed)) {
            return null
        }

        // A lone number (e.g. a phone number) is not a calculation; echoing it
        // back is useless and shadows phone-number detection. Require at least
        // one operator that isn't just a leading sign.
        if (!hasRealOperator(trimmed)) {
            return null
        }

        return try {
            val result = evaluateExpression(trimmed)
            val resultStr = formatResult(result)
            SearchResult.Calculator(trimmed, resultStr)
        } catch (e: Exception) {
            null
        }
    }

    private fun evaluateExpression(expr: String): Double {
        return ExpressionParser(expr).parse()
    }

    /**
     * Evaluates a numeric expression. Throws on syntax errors. Reused by
     * [CurrencyHelper] so users can type things like "10+5 USD in INR".
     */
    fun evaluateMath(expression: String): Double = ExpressionParser(expression).parse()

    private fun formatResult(result: Double): String {
        return if (result == result.toLong().toDouble()) {
            result.toLong().toString()
        } else {
            String.format("%.4f", result).trimEnd('0').trimEnd('.')
        }
    }

    fun isMathExpression(input: String): Boolean {
        val trimmed = input.trim()
        return mathPattern.matches(trimmed) && trimmed.isNotEmpty() && hasRealOperator(trimmed)
    }

    /**
     * True when [expr] contains a binary operator (not just a leading +/- sign).
     * Filters out bare numbers like "8318056454" or "+91..." which are values,
     * not calculations.
     */
    private fun hasRealOperator(expr: String): Boolean {
        val body = expr.trimStart().dropWhile { it == '+' || it == '-' || it.isWhitespace() }
        return body.any { it == '+' || it == '-' || it == '*' || it == '/' || it == '^' || it == '%' }
    }

    private class ExpressionParser(private val expr: String) {
        private var pos = 0
        private var depth = 0

        fun parse(): Double {
            val result = parseExpression()
            skipWhitespace()
            if (pos < expr.length) {
                throw IllegalArgumentException("Unexpected character at position $pos")
            }
            return result
        }

        private fun parseExpression(): Double {
            return parseAddSub()
        }

        private fun parseAddSub(): Double {
            var left = parseMulDiv()
            
            while (true) {
                skipWhitespace()
                if (pos >= expr.length) break
                
                when (expr[pos]) {
                    '+' -> {
                        pos++
                        left += parseMulDiv()
                    }
                    '-' -> {
                        pos++
                        left -= parseMulDiv()
                    }
                    else -> break
                }
            }
            return left
        }

        private fun parseMulDiv(): Double {
            var left = parseUnary()
            
            while (true) {
                skipWhitespace()
                if (pos >= expr.length) break
                
                when (expr[pos]) {
                    '*' -> {
                        pos++
                        left *= parseUnary()
                    }
                    '/' -> {
                        pos++
                        val divisor = parseUnary()
                        if (divisor == 0.0) throw ArithmeticException("Division by zero")
                        left /= divisor
                    }
                    '%' -> {
                        pos++
                        left %= parseUnary()
                    }
                    else -> break
                }
            }
            return left
        }

        /** Powers go from the right: 2^3^2 is 2^9. */
        private fun parsePower(): Double {
            val base = parsePrimary()
            skipWhitespace()
            if (pos >= expr.length || expr[pos] != '^') return base
            pos++
            return Math.pow(base, parseUnary())
        }

        /**
         * A sign comes after the power: -2^2 is -4. Every bracket and power
         * comes through here again, so this is where too many are refused.
         */
        private fun parseUnary(): Double {
            if (++depth > MAX_DEPTH) throw IllegalArgumentException("Nested too deep")
            skipWhitespace()
            if (pos >= expr.length) throw IllegalArgumentException("Unexpected end of expression")
            
            return when (expr[pos]) {
                '-' -> {
                    pos++
                    -parsePower()
                }
                '+' -> {
                    pos++
                    parsePower()
                }
                else -> parsePower()
            }.also { depth-- }
        }

        private fun parsePrimary(): Double {
            skipWhitespace()
            if (pos >= expr.length) throw IllegalArgumentException("Unexpected end of expression")
            
            return when (expr[pos]) {
                '(' -> {
                    pos++
                    val result = parseExpression()
                    skipWhitespace()
                    if (pos >= expr.length || expr[pos] != ')') {
                        throw IllegalArgumentException("Missing closing parenthesis")
                    }
                    pos++
                    result
                }
                else -> parseNumber()
            }
        }

        private fun parseNumber(): Double {
            skipWhitespace()
            
            val start = pos
            if (pos < expr.length && (expr[pos] == '.' || expr[pos].isDigit())) {
                if (expr[pos] == '.') {
                    pos++
                    while (pos < expr.length && expr[pos].isDigit()) {
                        pos++
                    }
                } else {
                    while (pos < expr.length && (expr[pos].isDigit() || expr[pos] == '.')) {
                        pos++
                    }
                }
            }
            
            if (start == pos) {
                throw IllegalArgumentException("Expected number at position $pos")
            }
            
            return expr.substring(start, pos).toDouble()
        }

        private fun skipWhitespace() {
            while (pos < expr.length && expr[pos].isWhitespace()) {
                pos++
            }
        }
    }
}
