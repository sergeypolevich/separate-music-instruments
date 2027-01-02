// org.json as Android has it: keys in the order they were put, put(key, null) removes, optString gives any value's text.
package org.json

class JSONException(message: String) : RuntimeException(message)

private fun wrap(value: Any?): Any = when (value) {
    null -> JSONObject.NULL
    is JSONObject, is JSONArray, is String, is Boolean, JSONObject.NULL -> value
    is Double -> value.also { if (it.isNaN() || it.isInfinite()) throw JSONException("Forbidden numeric value: $it") }
    is Float -> wrap(value.toDouble())
    is Number -> value
    is Map<*, *> -> JSONObject(value)
    is Collection<*> -> JSONArray(value)
    is Array<*> -> JSONArray(value.asList())
    is DoubleArray -> JSONArray(value)
    else -> value.toString()
}

private fun unwrap(value: Any): Any? = when (value) {
    is JSONObject -> value.toMap()
    is JSONArray -> value.toList()
    JSONObject.NULL -> null
    else -> value
}

private fun StringBuilder.quote(text: String) {
    append('"')
    for (c in text) when {
        c == '"' || c == '\\' -> append('\\').append(c)
        c == '\n' -> append("\\n")
        c == '\r' -> append("\\r")
        c == '\t' -> append("\\t")
        c < ' ' || c == ' ' || c == ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
        else -> append(c)
    }
    append('"')
}

private fun StringBuilder.value(value: Any, indent: Int, depth: Int) {
    fun line(at: Int) { if (indent > 0) append('\n').append(" ".repeat(indent * at)) }
    when (value) {
        is JSONObject -> {
            append('{')
            for ((i, key) in value.keys().asSequence().withIndex()) {
                if (i > 0) append(',')
                line(depth + 1)
                quote(key)
                append(if (indent > 0) ": " else ":")
                value(value.get(key), indent, depth + 1)
            }
            if (value.length() > 0) line(depth)
            append('}')
        }
        is JSONArray -> {
            append('[')
            for (i in 0 until value.length()) {
                if (i > 0) append(',')
                line(depth + 1)
                value(value.get(i), indent, depth + 1)
            }
            if (value.length() > 0) line(depth)
            append(']')
        }
        is String -> quote(value)
        is Double -> if (value == value.toLong().toDouble()) append(value.toLong()) else append(value)
        else -> append(value.toString())
    }
}

class JSONTokener(private val text: String) {
    fun nextValue(): Any = Reader(text).whole()
}

private class Reader(private val text: String) {
    private var at = 0

    fun whole(): Any = value().also { space(); if (at < text.length) fail() }

    private fun fail(): Nothing = throw JSONException("Not JSON at character $at")
    private fun space() { while (at < text.length && text[at] in " \t\r\n") at++ }
    private fun next(c: Char): Boolean { space(); return (at < text.length && text[at] == c).also { if (it) at++ } }

    private fun value(): Any {
        space()
        if (at >= text.length) fail()
        return when (text[at]) {
            '{' -> {
                at++
                val result = JSONObject()
                if (next('}')) return result
                do {
                    space()
                    val key = string()
                    if (!next(':')) fail()
                    result.put(key, value())
                } while (next(','))
                if (!next('}')) fail()
                result
            }
            '[' -> {
                at++
                val result = JSONArray()
                if (next(']')) return result
                do result.put(value()) while (next(','))
                if (!next(']')) fail()
                result
            }
            '"' -> string()
            else -> {
                val from = at
                while (at < text.length && text[at] !in ",]} \t\r\n:") at++
                when (val word = text.substring(from, at)) {
                    "true" -> true
                    "false" -> false
                    "null" -> JSONObject.NULL
                    else -> word.toIntOrNull() ?: word.toLongOrNull()
                        ?: word.takeIf { it.isNotEmpty() && (it[0] == '-' || it[0] in '0'..'9') }?.toDoubleOrNull() ?: fail()
                }
            }
        }
    }

    private fun string(): String {
        if (at >= text.length || text[at] != '"') fail()
        at++
        val out = StringBuilder()
        while (true) {
            if (at >= text.length) fail()
            when (val c = text[at++]) {
                '"' -> return out.toString()
                '\\' -> {
                    if (at >= text.length) fail()
                    when (val escaped = text[at++]) {
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000c')
                        'u' -> {
                            out.append((text.substring(at, minOf(at + 4, text.length)).takeIf { it.length == 4 }?.toIntOrNull(16) ?: fail()).toChar())
                            at += 4
                        }
                        else -> out.append(escaped)
                    }
                }
                else -> out.append(c)
            }
        }
    }
}

private fun wrong(name: Any, value: Any?, type: String): Nothing =
    throw JSONException(if (value == null) "No value for $name" else "Value at $name is not $type")

private fun number(value: Any?): Number? = value as? Number ?: (value as? String)?.let { it.toLongOrNull() ?: it.toDoubleOrNull() }

class JSONObject() {
    private val values = LinkedHashMap<String, Any>()

    constructor(text: String) : this() {
        values.putAll((Reader(text).whole() as? JSONObject ?: throw JSONException("Not a JSON object")).values)
    }

    constructor(map: Map<*, *>) : this() { for ((key, value) in map) values[key.toString()] = wrap(value) }

    fun put(key: String, value: Any?): JSONObject = apply { if (value == null) values.remove(key) else values[key] = wrap(value) }
    fun remove(key: String): Any? = values.remove(key)
    fun has(key: String) = key in values
    fun isNull(key: String) = values[key].let { it == null || it === NULL }
    fun keys(): Iterator<String> = values.keys.iterator()
    fun length() = values.size
    fun toMap(): Map<String, Any?> = values.mapValues { unwrap(it.value) }

    fun opt(key: String): Any? = values[key]
    fun get(key: String): Any = values[key] ?: wrong(key, null, "")
    fun getString(key: String): String = get(key).toString()
    fun getInt(key: String): Int = number(values[key])?.toInt() ?: wrong(key, values[key], "a number")
    fun getLong(key: String): Long = number(values[key])?.toLong() ?: wrong(key, values[key], "a number")
    fun getDouble(key: String): Double = number(values[key])?.toDouble() ?: wrong(key, values[key], "a number")
    fun getBoolean(key: String): Boolean = values[key] as? Boolean ?: wrong(key, values[key], "true or false")
    fun getJSONObject(key: String): JSONObject = optJSONObject(key) ?: wrong(key, values[key], "an object")
    fun getJSONArray(key: String): JSONArray = optJSONArray(key) ?: wrong(key, values[key], "an array")
    fun optString(key: String, other: String = ""): String = values[key]?.toString() ?: other
    fun optInt(key: String, other: Int = 0): Int = number(values[key])?.toInt() ?: other
    fun optLong(key: String, other: Long = 0): Long = number(values[key])?.toLong() ?: other
    fun optDouble(key: String, other: Double = Double.NaN): Double = number(values[key])?.toDouble() ?: other
    fun optBoolean(key: String, other: Boolean = false): Boolean = values[key] as? Boolean ?: other
    fun optJSONObject(key: String): JSONObject? = values[key] as? JSONObject
    fun optJSONArray(key: String): JSONArray? = values[key] as? JSONArray

    override fun toString() = toString(0)
    fun toString(indent: Int): String = buildString { value(this@JSONObject, indent, 0) }

    object NULL {
        override fun equals(other: Any?) = other == null || other === this
        override fun hashCode() = 0
        override fun toString() = "null"
    }
}

class JSONArray() {
    private val values = ArrayList<Any>()

    constructor(text: String) : this() {
        values.addAll((Reader(text).whole() as? JSONArray ?: throw JSONException("Not a JSON array")).values)
    }

    constructor(items: Collection<*>) : this() { items.mapTo(values) { wrap(it) } }
    constructor(items: DoubleArray) : this() { items.mapTo(values) { wrap(it) } }

    fun put(value: Any?): JSONArray = apply { values.add(wrap(value)) }
    fun remove(index: Int): Any? = if (index in values.indices) values.removeAt(index) else null
    fun length() = values.size
    fun toList(): List<Any?> = values.map(::unwrap)

    fun opt(index: Int): Any? = values.getOrNull(index)
    fun get(index: Int): Any = opt(index) ?: wrong(index, null, "")
    fun getString(index: Int): String = get(index).toString()
    fun getInt(index: Int): Int = number(opt(index))?.toInt() ?: wrong(index, opt(index), "a number")
    fun getLong(index: Int): Long = number(opt(index))?.toLong() ?: wrong(index, opt(index), "a number")
    fun getDouble(index: Int): Double = number(opt(index))?.toDouble() ?: wrong(index, opt(index), "a number")
    fun getJSONObject(index: Int): JSONObject = optJSONObject(index) ?: wrong(index, opt(index), "an object")
    fun getJSONArray(index: Int): JSONArray = opt(index) as? JSONArray ?: wrong(index, opt(index), "an array")
    fun optString(index: Int, other: String = ""): String = opt(index)?.toString() ?: other
    fun optJSONObject(index: Int): JSONObject? = opt(index) as? JSONObject

    override fun toString(): String = buildString { value(this@JSONArray, 0, 0) }
}
