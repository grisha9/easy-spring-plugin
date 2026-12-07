/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.openapi.generator

data class OpenApiGeneratorOptions(
    val title: String = "API",
    val version: String = "1.0.0",
    val description: String? = null,
    val format: OpenApiWriter.Format = OpenApiWriter.Format.YAML,
    /** Media type used when an endpoint declares no `produces` / `consumes`. */
    val defaultMediaType: String = "application/json",
    /** HTTP method used for `@RequestMapping` methods that do not restrict the method. */
    val defaultHttpMethod: String = "get",
    /** Adds `http://localhost:<server.port>` servers resolved from the module configuration. */
    val resolveServerPorts: Boolean = true,
    /** Safety limit for the number of generated component schemas (deep third-party type graphs). */
    val maxComponents: Int = 500,
)
