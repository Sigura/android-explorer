package com.mediaviewer.data

/**
 * A small JSON reader for the AWS CLI's `--output json` and `docker ps --format '{{json .}}'`: objects become [Map], arrays [List], strings [String],
 * numbers [Double], true and false [Boolean], null null. [parse] returns null for text that isn't one JSON value.
 */
object Json {
    fun parse(s: String): Any? = try {
        Reader(s).run { value().also { if (peek() != null) fail() } }
    } catch (e: IllegalArgumentException) {
        null
    }

    fun obj(v: Any?): Map<*, *>? = v as? Map<*, *>

    fun list(v: Any?): List<*> = v as? List<*> ?: emptyList<Any?>()

    fun str(v: Any?): String? = v as? String

    private class Reader(val s: String) {
        var i = 0

        fun value(): Any? = when (peek()) {
            '{' -> obj()
            '[' -> array()
            '"' -> string()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> number()
        }

        private fun obj(): Map<String, Any?> {
            expect('{')
            val out = LinkedHashMap<String, Any?>()
            if (peek() == '}') return out.also { i++ }
            while (true) {
                if (peek() != '"') fail()
                val key = string()
                expect(':')
                out[key] = value()
                when (next()) {
                    ',' -> continue
                    '}' -> return out
                    else -> fail()
                }
            }
        }

        private fun array(): List<Any?> {
            expect('[')
            val out = ArrayList<Any?>()
            if (peek() == ']') return out.also { i++ }
            while (true) {
                out.add(value())
                when (next()) {
                    ',' -> continue
                    ']' -> return out
                    else -> fail()
                }
            }
        }

        private fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) fail()
            i += w.length
            return v
        }

        private fun number(): Double {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            return s.substring(start, i).toDoubleOrNull() ?: fail()
        }

        private fun string(): String {
            expect('"')
            val b = StringBuilder()
            while (i < s.length) {
                when (val c = s[i++]) {
                    '"' -> return b.toString()
                    '\\' -> {
                        if (i >= s.length) fail()
                        when (val e = s[i++]) {
                            'n' -> b.append('\n')
                            't' -> b.append('\t')
                            'r' -> b.append('\r')
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000C')
                            'u' -> {
                                if (i + 4 > s.length) fail()
                                b.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail())
                                i += 4
                            }
                            else -> b.append(e)
                        }
                    }
                    else -> b.append(c)
                }
            }
            fail()
        }

        fun peek(): Char? {
            while (i < s.length && s[i].isWhitespace()) i++
            return s.getOrNull(i)
        }

        private fun next(): Char? = peek().also { i++ }

        private fun expect(c: Char) {
            if (next() != c) fail()
        }

        fun fail(): Nothing = throw IllegalArgumentException("not JSON at $i")
    }
}
