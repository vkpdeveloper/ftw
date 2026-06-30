package com.vkpdeveloper.ftw.helper

import com.vkpdeveloper.ftw.data.SearchResult

object Calculator {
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
            var left = parsePower()
            
            while (true) {
                skipWhitespace()
                if (pos >= expr.length) break
                
                when (expr[pos]) {
                    '*' -> {
                        pos++
                        left *= parsePower()
                    }
                    '/' -> {
                        pos++
                        val divisor = parsePower()
                        if (divisor == 0.0) throw ArithmeticException("Division by zero")
                        left /= divisor
                    }
                    '%' -> {
                        pos++
                        left %= parsePower()
                    }
                    else -> break
                }
            }
            return left
        }

        private fun parsePower(): Double {
            var left = parseUnary()
            
            while (true) {
                skipWhitespace()
                if (pos >= expr.length) break
                
                when (expr[pos]) {
                    '^' -> {
                        pos++
                        left = Math.pow(left, parseUnary())
                    }
                    else -> break
                }
            }
            return left
        }

        private fun parseUnary(): Double {
            skipWhitespace()
            if (pos >= expr.length) throw IllegalArgumentException("Unexpected end of expression")
            
            return when (expr[pos]) {
                '-' -> {
                    pos++
                    -parsePrimary()
                }
                '+' -> {
                    pos++
                    parsePrimary()
                }
                else -> parsePrimary()
            }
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
