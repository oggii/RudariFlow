package com.rudariflow.voice.text

/**
 * Tiny JSON encoder/decoder for the two list shapes we store (org.json is not
 * usable in JVM unit tests). Decoding is lenient: anything malformed gives an
 * empty list.
 */
object MiniJson {
    fun encodeStrings(list: List<String>): String = list.joinToString(",", "[", "]") { quote(it) }

    fun encodeReplacements(list: List<Replacement>): String =
        list.joinToString(",", "[", "]") { "{\"from\":${quote(it.from)},\"to\":${quote(it.to)}}" }

    fun decodeStrings(json: String?): List<String> =
        (parse(json) as? List<*>)?.filterIsInstance<String>() ?: emptyList()

    fun decodeReplacements(json: String?): List<Replacement> {
        val list = parse(json) as? List<*> ?: return emptyList()
        return list.mapNotNull { o ->
            val m = o as? Map<*, *> ?: return@mapNotNull null
            val from = m["from"] as? String ?: return@mapNotNull null
            val to = m["to"] as? String ?: return@mapNotNull null
            Replacement(from, to)
        }
    }

    private fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    /** Parses JSON into String / List / Map / Double / Boolean / null; null on any error. */
    fun parse(json: String?): Any? {
        if (json == null) return null
        return try {
            val p = Parser(json)
            val v = p.value()
            p.skipWs()
            if (p.i != json.length) null else v
        } catch (e: Exception) {
            null
        }
    }

    private class Parser(val s: String) {
        var i = 0

        fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun value(): Any? {
            skipWs()
            val c = s[i]
            return when {
                c == '[' -> array()
                c == '{' -> obj()
                c == '"' -> string()
                c == 't' -> literal("true", true)
                c == 'f' -> literal("false", false)
                c == 'n' -> literal("null", null)
                c == '-' || c.isDigit() -> number()
                else -> error("unexpected $c")
            }
        }

        fun array(): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            skipWs()
            if (s[i] == ']') { i++; return out }
            while (true) {
                out.add(value())
                skipWs()
                when (s[i++]) {
                    ',' -> continue
                    ']' -> return out
                    else -> error("bad array")
                }
            }
        }

        fun obj(): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            skipWs()
            if (s[i] == '}') { i++; return out }
            while (true) {
                skipWs()
                val k = string()
                skipWs()
                if (s[i++] != ':') error("bad object")
                out[k] = value()
                skipWs()
                when (s[i++]) {
                    ',' -> continue
                    '}' -> return out
                    else -> error("bad object")
                }
            }
        }

        fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) error("bad literal")
            i += word.length
            return v
        }

        fun number(): Double {
            val st = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            return s.substring(st, i).toDouble()
        }

        fun string(): String {
            if (s[i++] != '"') error("expected string")
            val sb = StringBuilder()
            while (true) {
                val c = s[i++]
                if (c == '"') return sb.toString()
                if (c != '\\') { sb.append(c); continue }
                when (val e = s[i++]) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    '/' -> sb.append('/')
                    '\\' -> sb.append('\\')
                    '"' -> sb.append('"')
                    'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                    else -> error("bad escape $e")
                }
            }
        }
    }
}
