/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.openapi.generator

/**
 * Serializes the tree produced by [OpenApiDocument.toTree] (ordered maps, lists, strings, numbers, booleans).
 *
 * A single serializer per format replaces the hand-indented string templates: all quoting/escaping is
 * centralised here, so user-provided text (javadoc, names, default values, patterns) cannot break the document.
 */
object OpenApiWriter {

    enum class Format(val extension: String) { YAML("yml"), JSON("json") }

    fun write(document: OpenApiDocument, format: Format): String = when (format) {
        Format.YAML -> toYaml(document.toTree())
        Format.JSON -> toJson(document.toTree())
    }

    // ------------------------------------------------------------------ YAML

    fun toYaml(root: Map<String, Any>): String {
        val sb = StringBuilder()
        sb.yamlMap(root, 0, inlineFirst = true)
        sb.append('\n')
        return sb.toString()
    }

    private fun StringBuilder.yamlMap(map: Map<*, *>, indent: Int, inlineFirst: Boolean) {
        var first = true
        for ((key, value) in map) {
            if (!(first && inlineFirst)) {
                append('\n')
                indent(indent)
            }
            first = false
            append(yamlScalarString(key.toString()))
            append(':')
            yamlValueAfterIndicator(value, indent)
        }
    }

    private fun StringBuilder.yamlList(list: Collection<*>, indent: Int) {
        for (item in list) {
            append('\n')
            indent(indent)
            append('-')
            when {
                item is Map<*, *> && item.isNotEmpty() -> {
                    append(' ')
                    yamlMap(item, indent + 2, inlineFirst = true)
                }

                else -> yamlValueAfterIndicator(item, indent)
            }
        }
    }

    /** Writes the value that follows `key:` or `-`; nested blocks are indented relative to [indent]. */
    private fun StringBuilder.yamlValueAfterIndicator(value: Any?, indent: Int) {
        when (value) {
            null -> append(" null")
            is Map<*, *> -> if (value.isEmpty()) append(" {}") else yamlMap(value, indent + 2, inlineFirst = false)
            is Collection<*> -> if (value.isEmpty()) append(" []") else yamlList(value, indent + 2)
            is String -> yamlString(value, indent + 2)
            is Boolean, is Int, is Long, is Short, is Byte -> append(' ').append(value.toString())
            is Number -> append(' ').append(formatNumber(value))
            else -> yamlString(value.toString(), indent + 2)
        }
    }

    private fun StringBuilder.yamlString(value: String, blockIndent: Int) {
        if (value.contains('\n') && canUseLiteralBlock(value)) {
            val keepTrailingNewline = value.endsWith('\n')
            append(if (keepTrailingNewline) " |" else " |-")
            val body = if (keepTrailingNewline) value.dropLast(1) else value
            for (line in body.split('\n')) {
                append('\n')
                if (line.isNotEmpty()) {
                    indent(blockIndent)
                    append(line)
                }
            }
            return
        }
        append(' ').append(yamlScalarString(value))
    }

    private fun canUseLiteralBlock(value: String): Boolean {
        if (value.startsWith(' ') || value.startsWith('\n')) return false
        if (value.endsWith("\n\n")) return false
        return value.none { it != '\n' && (it < ' ' || it == '\u007F') }
    }

    private fun yamlScalarString(value: String): String {
        if (!needsYamlQuoting(value)) return value
        if (value.any { it < ' ' || it == '\u007F' }) return jsonString(value)
        return "'" + value.replace("'", "''") + "'"
    }

    private fun needsYamlQuoting(value: String): Boolean {
        if (value.isEmpty()) return true
        if (value != value.trim()) return true
        if (value.first() in YAML_INDICATORS) return true
        if (value.endsWith(':')) return true
        if (value.contains(": ") || value.contains(" #")) return true
        if (value.any { it < ' ' || it == '\u007F' }) return true
        if (value.lowercase() in YAML_RESERVED_WORDS) return true
        if (YAML_NUMBER_LIKE.matches(value)) return true
        return false
    }

    // ------------------------------------------------------------------ JSON

    fun toJson(root: Map<String, Any>): String {
        val sb = StringBuilder()
        sb.jsonValue(root, 0)
        sb.append('\n')
        return sb.toString()
    }

    private fun StringBuilder.jsonValue(value: Any?, indent: Int) {
        when (value) {
            null -> append("null")
            is Map<*, *> -> jsonObject(value, indent)
            is Collection<*> -> jsonArray(value, indent)
            is String -> append(jsonString(value))
            is Boolean, is Int, is Long, is Short, is Byte -> append(value.toString())
            is Number -> append(formatNumber(value))
            else -> append(jsonString(value.toString()))
        }
    }

    private fun StringBuilder.jsonObject(map: Map<*, *>, indent: Int) {
        if (map.isEmpty()) {
            append("{}")
            return
        }
        append('{')
        var first = true
        for ((key, value) in map) {
            if (!first) append(',')
            first = false
            append('\n')
            indent(indent + 2)
            append(jsonString(key.toString()))
            append(": ")
            jsonValue(value, indent + 2)
        }
        append('\n')
        indent(indent)
        append('}')
    }

    private fun StringBuilder.jsonArray(list: Collection<*>, indent: Int) {
        if (list.isEmpty()) {
            append("[]")
            return
        }
        append('[')
        var first = true
        for (item in list) {
            if (!first) append(',')
            first = false
            append('\n')
            indent(indent + 2)
            jsonValue(item, indent + 2)
        }
        append('\n')
        indent(indent)
        append(']')
    }

    private fun jsonString(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch < ' ' || ch == '\u007F') {
                    sb.append(String.format("\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    // ------------------------------------------------------------------ common

    private fun formatNumber(value: Number): String {
        val asDouble = value.toDouble()
        if (asDouble.isNaN() || asDouble.isInfinite()) return "null"
        if (asDouble == kotlin.math.round(asDouble) && kotlin.math.abs(asDouble) < 1e15) {
            return asDouble.toLong().toString()
        }
        return value.toString()
    }

    private fun StringBuilder.indent(count: Int) {
        repeat(count) { append(' ') }
    }

    private const val YAML_INDICATORS = "-?:,[]{}#&*!|>'\"%@`"
    private val YAML_RESERVED_WORDS = setOf(
        "true", "false", "yes", "no", "on", "off", "y", "n", "null", "~", ".nan", ".inf", "-.inf", "+.inf"
    )
    private val YAML_NUMBER_LIKE = Regex("""^[-+]?(\d[\d_]*)?(\.\d*)?([eE][-+]?\d+)?$|^0[xXoObB][\da-fA-F_]+$""")
}
