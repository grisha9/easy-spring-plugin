/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.openapi.generator

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator

/**
 * Serializes the tree produced by [OpenApiDocument.toTree] (ordered maps, lists, strings, numbers, booleans)
 * with the Jackson bundled in the IDE, like `Properties2YamlAction` does.
 */
object OpenApiWriter {

    fun write(document: OpenApiDocument, format: Format): String = when (format) {
        Format.YAML -> toYaml(document.toTree())
        Format.JSON -> toJson(document.toTree())
    }

    fun toYaml(root: Map<String, Any>): String = yamlMapper.writeValueAsString(root)

    fun toJson(root: Map<String, Any>): String = jsonMapper.writeValueAsString(root) + "\n"

    enum class Format(val extension: String) { YAML("yml"), JSON("json") }

    private val yamlMapper: ObjectMapper = ObjectMapper(
        YAMLFactory()
            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
            .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
            // Keeps number-like strings (enum values, versions, examples) as strings when read back.
            .enable(YAMLGenerator.Feature.ALWAYS_QUOTE_NUMBERS_AS_STRINGS)
            // Multi-line Javadoc/KDoc descriptions as `|` blocks.
            .enable(YAMLGenerator.Feature.LITERAL_BLOCK_STYLE)
            .enable(YAMLGenerator.Feature.INDENT_ARRAYS_WITH_INDICATOR)
    ).configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, false)

    private val jsonMapper: ObjectMapper = ObjectMapper()
        .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, false)
        .enable(SerializationFeature.INDENT_OUTPUT)
}
