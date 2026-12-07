/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.openapi.generator

/**
 * Typed, format-independent OpenAPI 3.1 model produced by [OpenApiSpecificationGenerator].
 *
 * Every node knows how to turn itself into an ordered tree of maps, lists and scalars ([toTree]),
 * which [OpenApiWriter] serializes to YAML or JSON. Building the model first and serializing once
 * guarantees escaping and structural validity, and keeps YAML and JSON output identical in content.
 */
class OpenApiDocument(
    var openapi: String = OPENAPI_VERSION,
    val info: OpenApiInfo = OpenApiInfo(),
) {
    val servers: MutableList<OpenApiServer> = mutableListOf()
    val tags: MutableSet<String> = linkedSetOf()
    val paths: MutableMap<String, OpenApiPathItem> = linkedMapOf()
    val components: OpenApiComponents = OpenApiComponents()

    fun toTree(): Map<String, Any> = tree {
        put("openapi", openapi)
        put("info", info.toTree())
        put("servers", servers.map { it.toTree() })
        put("tags", tags.map { mapOf("name" to it) })
        put("paths", paths.mapValues { it.value.toTree() })
        put("components", components.toTree())
    }

    companion object {
        const val OPENAPI_VERSION = "3.1.0"
    }
}

class OpenApiInfo(
    var title: String = "API",
    var version: String = "1.0.0",
    var description: String? = null,
) {
    fun toTree(): Map<String, Any> = tree {
        put("title", title)
        put("description", description)
        put("version", version)
    }
}

class OpenApiServer(var url: String, var description: String? = null) {
    fun toTree(): Map<String, Any> = tree {
        put("url", url)
        put("description", description)
    }
}

class OpenApiPathItem {
    /** Lower-case HTTP method -> operation. */
    val operations: MutableMap<String, OpenApiOperation> = linkedMapOf()

    fun toTree(): Map<String, Any> = tree {
        for ((method, operation) in operations) {
            put(method, operation.toTree())
        }
    }
}

class OpenApiOperation {
    val tags: MutableList<String> = mutableListOf()
    var summary: String? = null
    var description: String? = null
    var operationId: String? = null
    val parameters: MutableList<OpenApiParameter> = mutableListOf()
    var requestBody: OpenApiRequestBody? = null
    val responses: MutableMap<String, OpenApiResponse> = linkedMapOf()
    var deprecated: Boolean? = null

    fun toTree(): Map<String, Any> = tree {
        put("tags", tags)
        put("summary", summary)
        put("description", description)
        put("operationId", operationId)
        put("parameters", parameters.map { it.toTree() })
        put("requestBody", requestBody?.toTree())
        put("responses", responses.mapValues { it.value.toTree() }, keepEmpty = true)
        put("deprecated", deprecated?.takeIf { it })
    }
}

class OpenApiParameter(
    var name: String,
    /** `path`, `query`, `header` or `cookie`. */
    var location: String,
) {
    var description: String? = null
    var required: Boolean? = null
    var deprecated: Boolean? = null
    var style: String? = null
    var explode: Boolean? = null
    var schema: OpenApiSchema = OpenApiSchema()

    fun toTree(): Map<String, Any> = tree {
        put("name", name)
        put("in", location)
        put("description", description)
        put("required", required)
        put("deprecated", deprecated?.takeIf { it })
        put("style", style)
        put("explode", explode)
        put("schema", schema.toTree(), keepEmpty = true)
    }
}

class OpenApiRequestBody {
    var description: String? = null
    var required: Boolean? = null
    val content: MutableMap<String, OpenApiMediaType> = linkedMapOf()

    fun toTree(): Map<String, Any> = tree {
        put("description", description)
        put("content", content.mapValues { it.value.toTree() }, keepEmpty = true)
        put("required", required)
    }
}

class OpenApiResponse(var description: String) {
    val content: MutableMap<String, OpenApiMediaType> = linkedMapOf()

    fun toTree(): Map<String, Any> = tree {
        put("description", description)
        put("content", content.mapValues { it.value.toTree() })
    }
}

class OpenApiMediaType(var schema: OpenApiSchema) {
    fun toTree(): Map<String, Any> = tree {
        put("schema", schema.toTree(), keepEmpty = true)
    }
}

class OpenApiComponents {
    val schemas: MutableMap<String, OpenApiSchema> = linkedMapOf()

    fun toTree(): Map<String, Any> = tree {
        put("schemas", schemas.toSortedMap().mapValues { it.value.toTree() })
    }
}

class OpenApiDiscriminator(var propertyName: String) {
    /** Discriminator value -> `$ref` of the concrete schema. */
    val mapping: MutableMap<String, String> = linkedMapOf()

    fun toTree(): Map<String, Any> = tree {
        put("propertyName", propertyName)
        put("mapping", mapping)
    }
}

/**
 * JSON Schema (OpenAPI 3.1 dialect). An instance with no fields set serializes to `{}` and means "any value".
 * Instances are never shared between usages, so callers may freely decorate a resolved schema
 * (description, constraints, defaults) without affecting other places.
 */
class OpenApiSchema {
    var ref: String? = null
    var type: String? = null
    var format: String? = null
    var title: String? = null
    var description: String? = null
    var items: OpenApiSchema? = null
    val properties: MutableMap<String, OpenApiSchema> = linkedMapOf()
    var additionalProperties: OpenApiSchema? = null
    val required: MutableSet<String> = linkedSetOf()
    val enumValues: MutableList<String> = mutableListOf()
    var defaultValue: Any? = null
    var example: Any? = null
    var minimum: Number? = null
    var maximum: Number? = null
    var exclusiveMinimum: Number? = null
    var exclusiveMaximum: Number? = null
    var minLength: Int? = null
    var maxLength: Int? = null
    var minItems: Int? = null
    var maxItems: Int? = null
    var uniqueItems: Boolean? = null
    var pattern: String? = null
    var readOnly: Boolean? = null
    var writeOnly: Boolean? = null
    var deprecated: Boolean? = null
    val allOf: MutableList<OpenApiSchema> = mutableListOf()
    val oneOf: MutableList<OpenApiSchema> = mutableListOf()
    var discriminator: OpenApiDiscriminator? = null

    val isRef: Boolean get() = ref != null
    val isArray: Boolean get() = type == TYPE_ARRAY
    val isString: Boolean get() = type == TYPE_STRING
    val isNumeric: Boolean get() = type == TYPE_INTEGER || type == TYPE_NUMBER

    fun toTree(): Map<String, Any> = tree {
        put(REF_KEY, ref)
        put("title", title)
        put("type", type)
        put("format", format)
        put("description", description)
        put("enum", enumValues)
        put("default", defaultValue)
        put("example", example)
        put("minimum", minimum)
        put("maximum", maximum)
        put("exclusiveMinimum", exclusiveMinimum)
        put("exclusiveMaximum", exclusiveMaximum)
        put("minLength", minLength)
        put("maxLength", maxLength)
        put("pattern", pattern)
        put("items", items?.toTree(), keepEmpty = true)
        put("minItems", minItems)
        put("maxItems", maxItems)
        put("uniqueItems", uniqueItems)
        put("required", required.toList())
        put("properties", properties.mapValues { it.value.toTree() })
        put("additionalProperties", additionalProperties?.toTree(), keepEmpty = true)
        put("allOf", allOf.map { it.toTree() })
        put("oneOf", oneOf.map { it.toTree() })
        put("discriminator", discriminator?.toTree())
        put("readOnly", readOnly?.takeIf { it })
        put("writeOnly", writeOnly?.takeIf { it })
        put("deprecated", deprecated?.takeIf { it })
    }

    companion object {
        const val REF_KEY = "\$ref"
        const val COMPONENTS_SCHEMAS_PREFIX = "#/components/schemas/"

        const val TYPE_OBJECT = "object"
        const val TYPE_ARRAY = "array"
        const val TYPE_STRING = "string"
        const val TYPE_INTEGER = "integer"
        const val TYPE_NUMBER = "number"
        const val TYPE_BOOLEAN = "boolean"

        fun refTo(componentName: String): OpenApiSchema =
            OpenApiSchema().apply { ref = COMPONENTS_SCHEMAS_PREFIX + componentName }

        fun of(type: String, format: String? = null): OpenApiSchema =
            OpenApiSchema().apply {
                this.type = type
                this.format = format
            }

        fun arrayOf(items: OpenApiSchema): OpenApiSchema =
            of(TYPE_ARRAY).apply { this.items = items }
    }
}

/** Collects non-empty entries in insertion order; `null`, empty collections and empty maps are skipped. */
internal class OpenApiTreeBuilder {
    val result: LinkedHashMap<String, Any> = LinkedHashMap()

    fun put(key: String, value: Any?, keepEmpty: Boolean = false) {
        when (value) {
            null -> return
            is Collection<*> -> if (value.isNotEmpty() || keepEmpty) result[key] = value
            is Map<*, *> -> if (value.isNotEmpty() || keepEmpty) result[key] = value
            is String -> if (value.isNotEmpty() || keepEmpty) result[key] = value
            else -> result[key] = value
        }
    }
}

internal inline fun tree(block: OpenApiTreeBuilder.() -> Unit): Map<String, Any> =
    OpenApiTreeBuilder().apply(block).result
