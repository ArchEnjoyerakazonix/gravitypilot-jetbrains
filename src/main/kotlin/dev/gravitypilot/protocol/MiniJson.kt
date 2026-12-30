package dev.gravitypilot.protocol

/**
 * Pure-Kotlin RFC-8259 JSON parser and serializer.
 * Avoids bundling Gson/Jackson/kotlinx-serialization runtime JARs that can conflict
 * with IntelliJ Platform classloaders across IDE versions.
 */
object MiniJson {

    class JsonException(message: String) : IllegalArgumentException(message)

    fun parse(input: String): Any? {
        val parser = Parser(input)
        val value = parser.parseValue()
        parser.skipWhitespace()
        if (!parser.isAtEnd()) {
            throw JsonException("Unexpected trailing character '${parser.peek()}' at index ${parser.index}")
        }
        return value
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(input: String): Map<String, Any?> {
        val value = parse(input)
        return value as? Map<String, Any?>
            ?: throw JsonException("Expected JSON object at root, got ${value?.javaClass?.simpleName ?: "null"}")
    }

    fun stringify(value: Any?): String {
        val sb = StringBuilder()
        writeValue(value, sb)
        return sb.toString()
    }

    private fun writeValue(value: Any?, sb: StringBuilder) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Number -> {
                val d = value.toDouble()
                if (d.isNaN() || d.isInfinite()) {
                    throw JsonException("Cannot serialize non-finite number: $value")
                }
                sb.append(value.toString())
            }
            is String -> writeString(value, sb)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(k?.toString() ?: "null", sb)
                    sb.append(':')
                    writeValue(v, sb)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeValue(item, sb)
                }
                sb.append(']')
            }
            is Array<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeValue(item, sb)
                }
                sb.append(']')
            }
            else -> writeString(value.toString(), sb)
        }
    }

    private fun writeString(s: String, sb: StringBuilder) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u")
                        sb.append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val src: String) {
        var index: Int = 0
            private set

        fun isAtEnd(): Boolean = index >= src.length

        fun peek(): Char {
            if (isAtEnd()) throw JsonException("Unexpected end of JSON input at index $index")
            return src[index]
        }

        private fun next(): Char {
            val ch = peek()
            index++
            return ch
        }

        fun skipWhitespace() {
            while (index < src.length) {
                when (src[index]) {
                    ' ', '\t', '\r', '\n' -> index++
                    else -> return
                }
            }
        }

        fun parseValue(): Any? {
            skipWhitespace()
            if (isAtEnd()) throw JsonException("Unexpected end of JSON input at index $index")
            return when (val ch = peek()) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw JsonException("Unexpected character '$ch' at index $index")
            }
        }

        private fun parseLiteral(literal: String, value: Any?): Any? {
            if (!src.startsWith(literal, index)) {
                throw JsonException("Invalid literal at index $index, expected '$literal'")
            }
            index += literal.length
            return value
        }

        private fun parseObject(): Map<String, Any?> {
            expect('{')
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (peek() == '}') {
                index++
                return map
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') {
                    throw JsonException("Expected string key at index $index")
                }
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when (val delim = next()) {
                    ',' -> continue
                    '}' -> return map
                    else -> throw JsonException("Expected ',' or '}' at index ${index - 1}, got '$delim'")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (peek() == ']') {
                index++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                when (val delim = next()) {
                    ',' -> continue
                    ']' -> return list
                    else -> throw JsonException("Expected ',' or ']' at index ${index - 1}, got '$delim'")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                val ch = next()
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        val esc = next()
                        when (esc) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> sb.append(parseUnicodeEscape())
                            else -> throw JsonException("Invalid escape sequence '\\$esc' at index ${index - 1}")
                        }
                    }
                    else -> {
                        if (ch.code < 0x20) {
                            throw JsonException("Unescaped control character U+${ch.code.toString(16)} at index ${index - 1}")
                        }
                        sb.append(ch)
                    }
                }
            }
        }

        private fun parseUnicodeEscape(): Char {
            if (index + 4 > src.length) {
                throw JsonException("Incomplete unicode escape at index $index")
            }
            val hex = src.substring(index, index + 4)
            index += 4
            val code = hex.toIntOrNull(16)
                ?: throw JsonException("Invalid unicode escape '\\u$hex' at index ${index - 4}")
            return code.toChar()
        }

        private fun parseNumber(): Number {
            val start = index
            if (peek() == '-') index++
            if (isAtEnd()) throw JsonException("Incomplete number at index $index")

            if (peek() == '0') {
                index++
            } else if (peek() in '1'..'9') {
                while (!isAtEnd() && src[index] in '0'..'9') index++
            } else {
                throw JsonException("Invalid number at index $index")
            }

            var isFloat = false
            if (!isAtEnd() && src[index] == '.') {
                isFloat = true
                index++
                if (isAtEnd() || src[index] !in '0'..'9') {
                    throw JsonException("Invalid fraction in number at index $index")
                }
                while (!isAtEnd() && src[index] in '0'..'9') index++
            }

            if (!isAtEnd() && (src[index] == 'e' || src[index] == 'E')) {
                isFloat = true
                index++
                if (!isAtEnd() && (src[index] == '+' || src[index] == '-')) index++
                if (isAtEnd() || src[index] !in '0'..'9') {
                    throw JsonException("Invalid exponent in number at index $index")
                }
                while (!isAtEnd() && src[index] in '0'..'9') index++
            }

            val raw = src.substring(start, index)
            return if (isFloat) {
                raw.toDoubleOrNull() ?: throw JsonException("Invalid floating-point number '$raw'")
            } else {
                raw.toLongOrNull() ?: raw.toDoubleOrNull()
                    ?: throw JsonException("Invalid integer number '$raw'")
            }
        }

        private fun expect(expected: Char) {
            val actual = next()
            if (actual != expected) {
                throw JsonException("Expected '$expected' at index ${index - 1}, got '$actual'")
            }
        }
    }
}
