// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor.core

/** Small JSON reader: objects become Map, arrays List, numbers Long or Double. */
fun parseJson(text: String): Any? = JsonReader(text).value()

private class JsonReader(private val s: String) {
    private var i = 0

    private fun skip() {
        while (i < s.length && (s[i].isWhitespace() || s[i] == ',' || s[i] == ':')) i++
    }

    fun value(): Any? {
        skip()
        require(i < s.length) { "The server sent an incomplete reply." }
        return when (s[i]) {
            '{' -> {
                i++
                val map = LinkedHashMap<String, Any?>()
                while (true) {
                    skip()
                    require(i < s.length) { "The server sent an incomplete reply." }
                    if (s[i] == '}') break
                    val key = value() as? String ?: throw IllegalArgumentException("The server sent an unreadable reply.")
                    map[key] = value()
                }
                i++
                map
            }
            '[' -> {
                i++
                val list = ArrayList<Any?>()
                while (true) {
                    skip()
                    require(i < s.length) { "The server sent an incomplete reply." }
                    if (s[i] == ']') break
                    list.add(value())
                }
                i++
                list
            }
            '"' -> string()
            else -> {
                val start = i
                while (i < s.length && s[i] !in ",}] \n\r\t") i++
                when (val word = s.substring(start, i)) {
                    "true" -> true
                    "false" -> false
                    "null" -> null
                    else -> word.toLongOrNull() ?: word.toDoubleOrNull()
                        ?: throw IllegalArgumentException("The server sent an unreadable reply.")
                }
            }
        }
    }

    private fun string(): String {
        val out = StringBuilder()
        i++
        while (i < s.length && s[i] != '"') {
            if (s[i] == '\\' && i + 1 < s.length) {
                i++
                when (val c = s[i]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000C')
                    'u' -> {
                        out.append(s.substring(i + 1, i + 5).toInt(16).toChar())
                        i += 4
                    }
                    else -> out.append(c)
                }
            } else {
                out.append(s[i])
            }
            i++
        }
        i++
        return out.toString()
    }
}
