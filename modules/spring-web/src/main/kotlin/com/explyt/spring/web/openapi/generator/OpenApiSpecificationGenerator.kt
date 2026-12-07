/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.openapi.generator

import com.explyt.spring.web.SpringWebClasses
import com.explyt.spring.web.inspections.quickfix.AddEndpointToOpenApiIntention.EndpointInfo
import com.explyt.spring.web.openapi.OpenApiEndpointBuilder
import com.explyt.spring.web.openapi.OpenApiEndpointBuilder.EndpointWithServer
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.annotationAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.annotationsAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.attribute
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.booleanAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.classAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.enumAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.findAnnotation
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.hasAnnotation
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.stringAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.stringsAttr
import com.explyt.spring.web.openapi.generator.OpenApiSchema.Companion.TYPE_BOOLEAN
import com.explyt.spring.web.openapi.generator.OpenApiSchema.Companion.TYPE_INTEGER
import com.explyt.spring.web.openapi.generator.OpenApiSchema.Companion.TYPE_NUMBER
import com.explyt.spring.web.openapi.generator.OpenApiSchema.Companion.TYPE_OBJECT
import com.explyt.spring.web.openapi.generator.OpenApiSchema.Companion.TYPE_STRING
import com.explyt.spring.web.providers.EndpointRunLineMarkerProvider
import com.explyt.spring.web.util.OpenApiFileUtil
import com.explyt.spring.web.util.SpringWebUtil
import com.explyt.spring.web.util.SpringWebUtil.PathArgumentInfo
import com.explyt.util.ExplytPsiUtil.isMetaAnnotatedBy
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.*
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiUtil
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UParameter
import org.jetbrains.uast.toUElement

/**
 * New OpenAPI back-end.
 *
 * The front-end stays the same: [OpenApiEndpointBuilder] (and the `SpringWebUtil.collect*` functions it uses)
 * reads `UClass` / `UMethod` PSI and produces [EndpointInfo]s. This class turns them into a typed
 * [OpenApiDocument]: operations are enriched directly from the endpoint's `PsiMethod` (Javadoc/KDoc, swagger
 * annotations, `@ResponseStatus`, cookies, multipart parts, `@ModelAttribute` objects, `Pageable`), and every
 * Java/Kotlin type is converted into a full JSON schema by [OpenApiSchemaResolver].
 *
 * All methods require a read action (PSI, indexes and module configuration are accessed).
 * A generator instance accumulates one document; create a new instance for each specification.
 */
class OpenApiSpecificationGenerator(private val options: OpenApiGeneratorOptions = OpenApiGeneratorOptions()) {

    private val document = OpenApiDocument(
        info = OpenApiInfo(options.title, options.version, options.description)
    )
    private val schemaResolver = OpenApiSchemaResolver(document.components, options)
    private val operationIds = HashSet<String>()

    // ------------------------------------------------------------------ entry points (UAST)

    /** Adds all endpoints of a controller / Feign client. */
    fun addClass(uClass: UClass): OpenApiSpecificationGenerator {
        OpenApiEndpointBuilder.getEndpointInfo(uClass)?.let { addEndpoints(it) }
        return this
    }

    fun addClasses(uClasses: Collection<UClass>): OpenApiSpecificationGenerator {
        uClasses.forEach { addClass(it) }
        return this
    }

    /** Adds a single endpoint method (including methods with an absolute URL). */
    fun addMethod(uMethod: UMethod): OpenApiSpecificationGenerator {
        OpenApiEndpointBuilder.getSingleEndpointInfo(uMethod)?.let { addEndpoints(it) }
        return this
    }

    // ------------------------------------------------------------------ entry points (front-end model)

    fun addEndpoints(endpoints: EndpointWithServer): OpenApiSpecificationGenerator =
        addEndpoints(endpoints.endpointInfo, endpoints.server)

    fun addEndpoints(endpointInfos: List<EndpointInfo>, servers: List<String>): OpenApiSpecificationGenerator {
        addServers(endpointInfos, servers)
        for (info in endpointInfos) {
            ProgressManager.checkCanceled()
            addEndpoint(info)
        }
        return this
    }

    fun build(): OpenApiDocument {
        if (document.servers.isEmpty()) document.servers += OpenApiServer(OpenApiFileUtil.DEFAULT_SERVER)
        return document
    }

    fun buildText(format: OpenApiWriter.Format = options.format): String = OpenApiWriter.write(build(), format)

    // ------------------------------------------------------------------ servers

    private fun addServers(endpointInfos: List<EndpointInfo>, servers: List<String>) {
        val urls = LinkedHashSet<String>()
        if (options.resolveServerPorts) {
            endpointInfos.firstOrNull()?.let { urls += EndpointRunLineMarkerProvider.applyServerPortSettings(it.psiElement) }
        }
        urls += servers
        val existing = document.servers.mapTo(HashSet()) { it.url }
        for (url in urls) {
            if (url.isNotBlank() && existing.add(url)) document.servers += OpenApiServer(url)
        }
    }

    // ------------------------------------------------------------------ operations

    private fun addEndpoint(info: EndpointInfo) {
        val psiMethod = info.psiElement as? PsiMethod ?: return
        if (isHidden(psiMethod)) return

        val path = normalizePath(info.path)
        val pathItem = document.paths.getOrPut(path) { OpenApiPathItem() }
        val httpMethods = info.requestMethods.map { it.lowercase() }
            .filter { it in HTTP_METHODS }
            .ifEmpty { listOf(options.defaultHttpMethod) }

        for (httpMethod in httpMethods) {
            if (pathItem.operations.containsKey(httpMethod)) continue // same path+method mapped twice (params/headers conditions)
            pathItem.operations[httpMethod] = buildOperation(info, psiMethod, path)
        }
        if (pathItem.operations.isEmpty()) document.paths.remove(path)
    }

    private fun buildOperation(info: EndpointInfo, psiMethod: PsiMethod, path: String): OpenApiOperation {
        val operation = OpenApiOperation()
        val doc = OpenApiPsiUtil.docOf(psiMethod)
        val operationAnnotation = psiMethod.findAnnotation(OpenApiPsiUtil.SWAGGER_OPERATION)

        operation.tags += tagsOf(psiMethod, info.tag)
        document.tags += operation.tags
        operation.operationId = uniqueOperationId(operationAnnotation?.stringAttr("operationId") ?: info.methodName)
        operation.summary = operationAnnotation?.stringAttr("summary") ?: doc?.summary
        operation.description = operationAnnotation?.stringAttr("description")
            ?: doc?.description
            ?: info.description.takeIf { it.isNotBlank() }
        if (operation.summary == operation.description) operation.description = null
        if (psiMethod.hasAnnotation(OpenApiPsiUtil.DEPRECATED) || operationAnnotation?.booleanAttr("deprecated") == true) {
            operation.deprecated = true
        }

        val context = ParameterContext(psiMethod, doc)
        addPathParameters(operation, context, info.pathVariables, path)
        addQueryParameters(operation, context, info.requestParameters)
        addHeaderParameters(operation, context, info.requestHeaders)
        addCookieParameters(operation, context)
        addImplicitParameters(operation, context)
        operation.requestBody = buildRequestBody(info, context)
        addResponses(operation, info, psiMethod, doc, operationAnnotation)
        return operation
    }

    private fun isHidden(psiMethod: PsiMethod): Boolean {
        if (psiMethod.hasAnnotation(OpenApiPsiUtil.SWAGGER_HIDDEN)) return true
        if (psiMethod.containingClass?.hasAnnotation(OpenApiPsiUtil.SWAGGER_HIDDEN) == true) return true
        return psiMethod.findAnnotation(OpenApiPsiUtil.SWAGGER_OPERATION)?.booleanAttr("hidden") == true
    }

    private fun tagsOf(psiMethod: PsiMethod, defaultTag: String): List<String> {
        fun tagsOn(owner: PsiModifierListOwner): List<String> {
            val tags = owner.findAnnotation(OpenApiPsiUtil.SWAGGER_TAGS)?.annotationsAttr("value")
                ?: listOfNotNull(owner.findAnnotation(OpenApiPsiUtil.SWAGGER_TAG))
            return tags.mapNotNull { it.stringAttr("name")?.takeIf { name -> name.isNotBlank() } }
        }
        val operationTags = psiMethod.findAnnotation(OpenApiPsiUtil.SWAGGER_OPERATION)?.stringsAttr("tags").orEmpty()
        return (operationTags + tagsOn(psiMethod)).ifEmpty { psiMethod.containingClass?.let { tagsOn(it) }.orEmpty() }
            .ifEmpty { listOf(defaultTag) }
            .distinct()
    }

    private fun uniqueOperationId(base: String): String {
        if (operationIds.add(base)) return base
        return generateSequence(1) { it + 1 }.map { "${base}_$it" }.first { operationIds.add(it) }
    }

    // ------------------------------------------------------------------ parameters

    private class ParameterContext(val method: PsiMethod, val doc: OpenApiPsiUtil.DocInfo?) {
        /** Multipart parts collected from `@RequestPart`, `@RequestParam MultipartFile`, unannotated files. */
        val multipartParts: MutableList<MultipartPart> = mutableListOf()
    }

    private class MultipartPart(val name: String, val parameter: PsiParameter, val required: Boolean)

    private fun addPathParameters(
        operation: OpenApiOperation,
        context: ParameterContext,
        pathVariables: Collection<PathArgumentInfo>,
        path: String
    ) {
        val declared = HashSet<String>()
        for (argument in pathVariables) {
            if (argument.isMap) continue
            val parameter = parameterOf(argument, context.method)
            // OpenAPI: path parameters are always required.
            operation.addParameter(buildParameter(argument.name, "path", parameter, true, argument.defaultValue, context))
            declared += argument.name
        }
        // Every template variable must be described, even when it is not bound to a method parameter.
        for (match in PATH_TEMPLATE_VARIABLE.findAll(path)) {
            val name = match.groupValues[1]
            if (declared.add(name)) {
                operation.addParameter(OpenApiParameter(name, "path").apply {
                    required = true
                    schema = OpenApiSchema.of(TYPE_STRING)
                })
            }
        }
    }

    private fun addQueryParameters(
        operation: OpenApiOperation,
        context: ParameterContext,
        requestParameters: Collection<PathArgumentInfo>
    ) {
        for (argument in requestParameters) {
            val parameter = parameterOf(argument, context.method)
            if (parameter != null && schemaResolver.isBinaryType(parameter.type)) {
                context.multipartParts += MultipartPart(argument.name, parameter, argument.isRequired)
                continue
            }
            if (argument.isMap) {
                operation.addParameter(freeFormQueryParameter(argument.name, parameter, context))
                continue
            }
            operation.addParameter(
                buildParameter(argument.name, "query", parameter, argument.isRequired, argument.defaultValue, context)
            )
        }
    }

    private fun addHeaderParameters(
        operation: OpenApiOperation,
        context: ParameterContext,
        requestHeaders: Collection<PathArgumentInfo>
    ) {
        for (argument in requestHeaders) {
            if (argument.isMap) continue
            if (argument.name.lowercase() in OpenApiPsiUtil.IGNORED_HEADERS) continue
            val parameter = parameterOf(argument, context.method)
            operation.addParameter(
                buildParameter(argument.name, "header", parameter, argument.isRequired, argument.defaultValue, context)
            )
        }
    }

    private fun addCookieParameters(operation: OpenApiOperation, context: ParameterContext) {
        for (parameter in context.method.parameterList.parameters) {
            val annotation = parameter.findAnnotation(COOKIE_VALUE) ?: continue
            val name = annotation.stringAttr("value", "name") ?: parameter.name
            val defaultValue = annotation.stringAttr("defaultValue")?.takeIf { it != DEFAULT_NONE }
            val required = annotation.booleanAttr("required") != false && defaultValue == null && !isOptionalType(parameter)
            operation.addParameter(buildParameter(name, "cookie", parameter, required, defaultValue, context))
        }
    }

    /**
     * Parameters not covered by the front-end collectors: `Pageable`, `@ModelAttribute` / unannotated objects
     * (bound from query parameters), unannotated simple values (implicit `@RequestParam(required = false)`),
     * `@RequestPart` and unannotated files (multipart).
     */
    private fun addImplicitParameters(operation: OpenApiOperation, context: ParameterContext) {
        for (parameter in context.method.parameterList.parameters) {
            ProgressManager.checkCanceled()
            val type = parameter.type

            val part = parameter.findAnnotation(OpenApiPsiUtil.REQUEST_PART)
            if (part != null) {
                val name = part.stringAttr("value", "name") ?: parameter.name
                val required = part.booleanAttr("required") != false && !isOptionalType(parameter)
                context.multipartParts += MultipartPart(name, parameter, required)
                continue
            }
            if (isSpringBound(parameter) && !parameter.hasAnnotation(OpenApiPsiUtil.MODEL_ATTRIBUTE)) continue
            if (isFrameworkType(type)) continue

            when {
                isPageable(type) -> addPageableParameters(operation)
                isSort(type) -> operation.addParameter(sortParameter())
                schemaResolver.isBinaryType(type) -> context.multipartParts += MultipartPart(parameter.name, parameter, false)
                schemaResolver.isSimpleValue(type) ->
                    operation.addParameter(buildParameter(parameter.name, "query", parameter, false, null, context))

                else -> addObjectQueryParameters(operation, parameter)
            }
        }
    }

    private fun addObjectQueryParameters(operation: OpenApiOperation, parameter: PsiParameter) {
        for (property in schemaResolver.properties(parameter.type)) {
            if (operation.parameters.any { it.name == property.name && it.location == "query" }) continue
            operation.addParameter(OpenApiParameter(property.name, "query").apply {
                schema = property.schema
                description = property.schema.description
                property.schema.description = null
                required = property.required.takeIf { it }
            })
        }
    }

    private fun addPageableParameters(operation: OpenApiOperation) {
        operation.addParameter(OpenApiParameter("page", "query").apply {
            description = "Zero-based page index (0..N)"
            schema = OpenApiSchema.of(TYPE_INTEGER, "int32").apply { minimum = 0; defaultValue = 0 }
        })
        operation.addParameter(OpenApiParameter("size", "query").apply {
            description = "The size of the page to be returned"
            schema = OpenApiSchema.of(TYPE_INTEGER, "int32").apply { minimum = 1; defaultValue = 20 }
        })
        operation.addParameter(sortParameter())
    }

    private fun sortParameter() = OpenApiParameter("sort", "query").apply {
        description = "Sorting criteria in the format: property,(asc|desc). Multiple sort criteria are supported."
        schema = OpenApiSchema.arrayOf(OpenApiSchema.of(TYPE_STRING))
    }

    private fun freeFormQueryParameter(name: String, parameter: PsiParameter?, context: ParameterContext) =
        OpenApiParameter(name, "query").apply {
            required = true
            style = "form"
            explode = true
            description = parameterDescription(name, parameter, context)
            schema = OpenApiSchema.of(TYPE_OBJECT).apply {
                additionalProperties = (parameter?.type as? PsiClassType)
                    ?.let { PsiUtil.substituteTypeParameter(it, CommonClassNames.JAVA_UTIL_MAP, 1, false) }
                    ?.let { schemaResolver.resolveOrAny(it) }
                    ?: OpenApiSchema.of(TYPE_STRING)
            }
        }

    private fun buildParameter(
        name: String,
        location: String,
        parameter: PsiParameter?,
        required: Boolean,
        defaultValue: String?,
        context: ParameterContext
    ): OpenApiParameter {
        val result = OpenApiParameter(name, location)
        result.required = required
        val schemaAnnotation = parameter?.findAnnotation(OpenApiPsiUtil.SWAGGER_PARAMETER)?.annotationAttr("schema")
            ?: parameter?.findAnnotation(OpenApiPsiUtil.SWAGGER_SCHEMA)
        result.schema = parameter?.let { schemaResolver.resolveOrAny(it.type) } ?: OpenApiSchema.of(TYPE_STRING)
        schemaResolver.applySchemaAnnotation(result.schema, schemaAnnotation)
        parameter?.let { schemaResolver.applyConstraints(result.schema, listOf(it)) }
        if (!defaultValue.isNullOrEmpty() && defaultValue != DEFAULT_NONE) {
            result.schema.defaultValue = typedValue(defaultValue, result.schema)
        }
        result.description = result.schema.description?.also { result.schema.description = null }
            ?: parameterDescription(name, parameter, context)
        if (parameter?.hasAnnotation(OpenApiPsiUtil.DEPRECATED) == true) result.deprecated = true
        return result
    }

    private fun parameterDescription(name: String, parameter: PsiParameter?, context: ParameterContext): String? {
        parameter?.findAnnotation(OpenApiPsiUtil.SWAGGER_PARAMETER)?.stringAttr("description")
            ?.takeIf { it.isNotBlank() }?.let { return it }
        val params = context.doc?.params ?: return null
        return parameter?.name?.let { params[it] } ?: params[name]
    }

    private fun OpenApiOperation.addParameter(parameter: OpenApiParameter) {
        if (parameters.any { it.name == parameter.name && it.location == parameter.location }) return
        parameters += parameter
    }

    // ------------------------------------------------------------------ request body

    /**
     * Combines the `@RequestBody` (or `HttpEntity` / `RequestEntity`) payload and multipart parts into one
     * request body: each source contributes its own media types, so neither hides the other.
     */
    private fun buildRequestBody(info: EndpointInfo, context: ParameterContext): OpenApiRequestBody? {
        val body = buildPayloadBody(info, context)
        if (context.multipartParts.isEmpty()) return body
        val multipart = buildMultipartBody(info, context)
        if (body == null) return multipart
        multipart.content.forEach { (mediaType, content) -> body.content.putIfAbsent(mediaType, content) }
        body.required = (body.required == true || multipart.required == true).takeIf { it }
        return body
    }

    private fun buildPayloadBody(info: EndpointInfo, context: ParameterContext): OpenApiRequestBody? {
        val bodyInfo = info.requestBodyInfo
        val parameter: PsiParameter
        val required: Boolean
        val name: String
        if (bodyInfo != null) {
            parameter = parameterOf(bodyInfo, context.method) ?: return null
            required = bodyInfo.isRequired
            name = bodyInfo.name
        } else {
            // Spring reads an `HttpEntity<T>` / `RequestEntity<T>` argument as the body without `@RequestBody`.
            parameter = context.method.parameterList.parameters.firstOrNull { isHttpEntity(it.type) } ?: return null
            required = true
            name = parameter.name
        }

        val schema = schemaResolver.resolve(parameter.type) ?: return null
        val schemaAnnotation = parameter.findAnnotation(OpenApiPsiUtil.SWAGGER_SCHEMA)
        schemaResolver.applySchemaAnnotation(schema, schemaAnnotation)
        schemaResolver.applyConstraints(schema, listOf(parameter))

        val body = OpenApiRequestBody()
        body.required = required
        body.description = schema.description?.takeIf { !schema.isRef }?.also { schema.description = null }
            ?: parameterDescription(name, parameter, context)
        val mediaTypes = info.consumes.filterNot { isMultipartMediaType(it) }.ifEmpty { listOf(options.defaultMediaType) }
        for (mediaType in mediaTypes) {
            body.content[mediaType] = OpenApiMediaType(copyOf(schema))
        }
        return body
    }

    private fun buildMultipartBody(info: EndpointInfo, context: ParameterContext): OpenApiRequestBody {
        val schema = OpenApiSchema.of(TYPE_OBJECT)
        for (part in context.multipartParts) {
            if (part.name in schema.properties) continue
            val partSchema = schemaResolver.resolveOrAny(part.parameter.type)
            parameterDescription(part.name, part.parameter, context)?.let { if (!partSchema.isRef) partSchema.description = it }
            schema.properties[part.name] = partSchema
            if (part.required) schema.required += part.name
        }
        val body = OpenApiRequestBody()
        body.required = schema.required.isNotEmpty().takeIf { it }
        val mediaTypes = info.consumes.filter { isMultipartMediaType(it) }.ifEmpty { listOf(MULTIPART_FORM_DATA) }
        for (mediaType in mediaTypes) {
            body.content[mediaType] = OpenApiMediaType(copyOf(schema))
        }
        return body
    }

    // ------------------------------------------------------------------ responses

    private fun addResponses(
        operation: OpenApiOperation,
        info: EndpointInfo,
        psiMethod: PsiMethod,
        doc: OpenApiPsiUtil.DocInfo?,
        operationAnnotation: PsiAnnotation?
    ) {
        val returnType = effectiveReturnType(psiMethod)
        val returnSchema = schemaResolver.resolve(returnType)
        val produces = info.produces.toList().ifEmpty {
            when {
                returnSchema == null -> emptyList()
                schemaResolver.isBinary(returnSchema) -> listOf("application/octet-stream")
                else -> listOf(options.defaultMediaType)
            }
        }

        val apiResponses = (psiMethod.findAnnotation(OpenApiPsiUtil.SWAGGER_API_RESPONSES)?.annotationsAttr("value")
            .orEmpty() + listOfNotNull(psiMethod.findAnnotation(OpenApiPsiUtil.SWAGGER_API_RESPONSE)) +
                operationAnnotation?.annotationsAttr("responses").orEmpty())
            .filter { it.stringAttr("responseCode") != null }

        if (apiResponses.isNotEmpty()) {
            for (annotation in apiResponses) {
                val code = annotation.stringAttr("responseCode") ?: continue
                val response = OpenApiResponse(
                    annotation.stringAttr("description")?.takeIf { it.isNotBlank() } ?: defaultDescription(code)
                )
                val contents = annotation.annotationsAttr("content")
                if (contents.isNotEmpty()) {
                    for (content in contents) {
                        val mediaTypes = listOfNotNull(content.stringAttr("mediaType")?.takeIf { it.isNotBlank() })
                            .ifEmpty { produces.ifEmpty { listOf(options.defaultMediaType) } }
                        val schema = contentSchema(content) ?: if (code.startsWith("2")) returnSchema else null
                        if (schema != null) mediaTypes.forEach { response.content[it] = OpenApiMediaType(copyOf(schema)) }
                    }
                } else if (code.startsWith("2") && returnSchema != null && annotation.attribute("content") == null) {
                    produces.forEach { response.content[it] = OpenApiMediaType(copyOf(returnSchema)) }
                }
                operation.responses[code] = response
            }
            return
        }

        val code = responseStatus(psiMethod) ?: "200"
        val response = OpenApiResponse(doc?.returns ?: defaultDescription(code))
        if (returnSchema != null && code != "204") {
            produces.forEach { response.content[it] = OpenApiMediaType(copyOf(returnSchema)) }
        }
        operation.responses[code] = response
    }

    private fun contentSchema(content: PsiAnnotation): OpenApiSchema? {
        content.annotationAttr("array")?.let { array ->
            val items = array.annotationAttr("schema")?.classAttr("implementation")
                ?.takeIf { it.canonicalText != VOID } ?: return@let
            return OpenApiSchema.arrayOf(schemaResolver.resolveOrAny(items))
        }
        val schemaAnnotation = content.annotationAttr("schema") ?: return null
        val implementation = schemaAnnotation.classAttr("implementation")?.takeIf { it.canonicalText != VOID }
            ?: return null
        return schemaResolver.resolveOrAny(implementation).also { schemaResolver.applySchemaAnnotation(it, schemaAnnotation) }
    }

    /** Kotlin `suspend fun foo(): T` compiles to `Object foo(Continuation<? super T>)`. */
    private fun effectiveReturnType(psiMethod: PsiMethod): PsiType? {
        val lastParameter = psiMethod.parameterList.parameters.lastOrNull()
        val lastType = lastParameter?.type as? PsiClassType
        if (lastType != null && lastType.resolve()?.qualifiedName == OpenApiPsiUtil.KOTLIN_CONTINUATION) {
            val argument = lastType.parameters.firstOrNull()
            return if (argument is PsiWildcardType) argument.bound else argument
        }
        return psiMethod.returnType
    }

    private fun responseStatus(psiMethod: PsiMethod): String? {
        val annotation = psiMethod.findAnnotation(OpenApiPsiUtil.RESPONSE_STATUS)
            ?: psiMethod.containingClass?.findAnnotation(OpenApiPsiUtil.RESPONSE_STATUS)
            ?: return null
        val status = annotation.enumAttr("code") ?: annotation.enumAttr("value") ?: return null
        return HTTP_STATUS_CODES[status] ?: status.takeIf { it.all(Char::isDigit) }
    }

    private fun defaultDescription(code: String): String = when (code) {
        "200" -> "OK"
        "201" -> "Created"
        "202" -> "Accepted"
        "204" -> "No Content"
        "400" -> "Bad Request"
        "401" -> "Unauthorized"
        "403" -> "Forbidden"
        "404" -> "Not Found"
        "409" -> "Conflict"
        "500" -> "Internal Server Error"
        "default" -> "Default response"
        else -> code
    }

    // ------------------------------------------------------------------ helpers

    /** Maps a front-end argument (whose element may be the parameter or its annotation value) back to the parameter. */
    private fun parameterOf(argument: PathArgumentInfo, method: PsiMethod): PsiParameter? {
        val element = argument.psiElement
        (element as? PsiParameter)?.let { return it }
        PsiTreeUtil.getParentOfType(element, PsiParameter::class.java, false)?.let { return it }
        var uElement = element.toUElement()
        while (uElement != null) {
            if (uElement is UParameter) return uElement.javaPsi as? PsiParameter
            uElement = uElement.uastParent
        }
        val parameters = method.parameterList.parameters
        return parameters.firstOrNull { parameter ->
            parameter.annotations.any { annotation -> PsiTreeUtil.isAncestor(annotation, element, false) }
        } ?: parameters.firstOrNull { it.name == argument.name }
    }

    private fun isSpringBound(parameter: PsiParameter): Boolean =
        parameter.annotations.any { it.qualifiedName?.startsWith(SPRING_BIND_PACKAGE) == true }
                || parameter.isMetaAnnotatedBy(SPRING_BINDING_ANNOTATIONS)

    private fun isFrameworkType(type: PsiType): Boolean {
        if (type is PsiPrimitiveType) return false
        val psiClass = (type as? PsiClassType)?.resolve() ?: return type !is PsiArrayType
        val qualifiedName = psiClass.qualifiedName ?: return false
        if (qualifiedName in NON_REQUEST_TYPES) return true
        if (NON_REQUEST_SUPER_TYPES.any { InheritanceUtil.isInheritor(psiClass, it) }) return true
        if (isPageable(type) || isSort(type)) return false
        if (schemaResolver.isBinaryType(type) || schemaResolver.isSimpleValue(type)) return false
        return FRAMEWORK_PACKAGES.any { qualifiedName.startsWith(it) }
    }

    private fun isPageable(type: PsiType) =
        (type as? PsiClassType)?.resolve()?.let { InheritanceUtil.isInheritor(it, OpenApiPsiUtil.PAGEABLE) } == true

    private fun isSort(type: PsiType) = (type as? PsiClassType)?.resolve()?.qualifiedName == SORT

    private fun isHttpEntity(type: PsiType): Boolean =
        (type as? PsiClassType)?.resolve()?.let { InheritanceUtil.isInheritor(it, HTTP_ENTITY) } == true

    private fun isMultipartMediaType(mediaType: String): Boolean =
        mediaType.startsWith("multipart/") || mediaType == "application/x-www-form-urlencoded"

    private fun isOptionalType(parameter: PsiParameter): Boolean =
        (parameter.type as? PsiClassType)?.resolve()?.qualifiedName == CommonClassNames.JAVA_UTIL_OPTIONAL

    private fun normalizePath(path: String): String =
        SpringWebUtil.QueryParamRx.replace(path) { "{${it.groupValues[1].trim()}}" }.ifEmpty { "/" }

    private fun typedValue(value: String, schema: OpenApiSchema): Any = when (schema.type) {
        TYPE_INTEGER -> value.toLongOrNull() ?: value
        TYPE_NUMBER -> value.toBigDecimalOrNull() ?: value
        TYPE_BOOLEAN -> value.toBooleanStrictOrNull() ?: value
        else -> value
    }

    /** Media types must not share a mutable schema instance with other places of the document. */
    private fun copyOf(schema: OpenApiSchema): OpenApiSchema = OpenApiSchema().also { copy ->
        copy.ref = schema.ref
        copy.type = schema.type
        copy.format = schema.format
        copy.title = schema.title
        copy.description = schema.description
        copy.items = schema.items?.let { copyOf(it) }
        schema.properties.forEach { (name, value) -> copy.properties[name] = copyOf(value) }
        copy.additionalProperties = schema.additionalProperties?.let { copyOf(it) }
        copy.required += schema.required
        copy.enumValues += schema.enumValues
        copy.defaultValue = schema.defaultValue
        copy.example = schema.example
        copy.minimum = schema.minimum
        copy.maximum = schema.maximum
        copy.exclusiveMinimum = schema.exclusiveMinimum
        copy.exclusiveMaximum = schema.exclusiveMaximum
        copy.minLength = schema.minLength
        copy.maxLength = schema.maxLength
        copy.minItems = schema.minItems
        copy.maxItems = schema.maxItems
        copy.uniqueItems = schema.uniqueItems
        copy.pattern = schema.pattern
        copy.readOnly = schema.readOnly
        copy.writeOnly = schema.writeOnly
        copy.deprecated = schema.deprecated
        schema.allOf.forEach { copy.allOf += copyOf(it) }
        schema.oneOf.forEach { copy.oneOf += copyOf(it) }
        copy.discriminator = schema.discriminator
    }

    companion object {
        /**
         * Drop-in replacement for `OpenApiFileUtil.buildSpecificationText`: same input (front-end model), new back-end.
         * Requires a read action.
         */
        fun buildSpecificationText(
            endpointInfos: List<EndpointInfo>,
            servers: List<String>,
            options: OpenApiGeneratorOptions = OpenApiGeneratorOptions()
        ): String = OpenApiSpecificationGenerator(options).addEndpoints(endpointInfos, servers).buildText()

        /** Specification of all endpoints of the given controllers / Feign clients. Requires a read action. */
        fun generate(uClasses: Collection<UClass>, options: OpenApiGeneratorOptions = OpenApiGeneratorOptions()): String =
            OpenApiSpecificationGenerator(options).addClasses(uClasses).buildText()

        /** Specification of a single endpoint method. Requires a read action. */
        fun generate(uMethod: UMethod, options: OpenApiGeneratorOptions = OpenApiGeneratorOptions()): String =
            OpenApiSpecificationGenerator(options).addMethod(uMethod).buildText()

        private const val VOID = "java.lang.Void"
        private const val DEFAULT_NONE = "\n\t\t\n\t\t\n\uE000\uE001\uE002\n\t\t\t\t\n"
        private const val MULTIPART_FORM_DATA = "multipart/form-data"
        private const val SORT = "org.springframework.data.domain.Sort"
        private const val HTTP_ENTITY = "org.springframework.http.HttpEntity"
        private const val SPRING_BIND_PACKAGE = "org.springframework.web.bind.annotation."
        private val COOKIE_VALUE = setOf(SpringWebClasses.COOKIE_VALUE)

        private val HTTP_METHODS = setOf("get", "put", "post", "delete", "options", "head", "patch", "trace")
        private val PATH_TEMPLATE_VARIABLE = Regex("""\{([^{}/]+)}""")

        private val SPRING_BINDING_ANNOTATIONS = listOf(
            SpringWebClasses.PATH_VARIABLE,
            SpringWebClasses.REQUEST_PARAM,
            SpringWebClasses.REQUEST_HEADER,
            SpringWebClasses.REQUEST_BODY,
            SpringWebClasses.COOKIE_VALUE,
        )

        /** Types Spring resolves from the request/context rather than from client input. */
        private val NON_REQUEST_TYPES = setOf(
            OpenApiPsiUtil.KOTLIN_CONTINUATION,
            "java.util.Locale",
            "java.util.TimeZone",
            "java.time.ZoneId",
            "java.security.Principal",
            "java.io.InputStream",
            "java.io.OutputStream",
            "java.io.Reader",
            "java.io.Writer",
            "org.springframework.http.HttpMethod",
            "org.springframework.http.HttpHeaders",
        )
        private val NON_REQUEST_SUPER_TYPES = listOf(
            HTTP_ENTITY, // request body, handled by buildPayloadBody
            "java.security.Principal",
            "org.springframework.validation.Errors",
            "org.springframework.ui.Model",
            "org.springframework.web.context.request.WebRequest",
            "org.springframework.web.server.ServerWebExchange",
            "org.springframework.web.bind.support.SessionStatus",
            "org.springframework.web.util.UriComponentsBuilder",
            "javax.servlet.ServletRequest",
            "javax.servlet.ServletResponse",
            "javax.servlet.http.HttpSession",
            "jakarta.servlet.ServletRequest",
            "jakarta.servlet.ServletResponse",
            "jakarta.servlet.http.HttpSession",
        )
        private val FRAMEWORK_PACKAGES = listOf(
            "org.springframework.", "java.", "javax.", "jakarta.", "kotlin.", "kotlinx.", "reactor.",
        )

        private val HTTP_STATUS_CODES = mapOf(
            "CONTINUE" to "100", "OK" to "200", "CREATED" to "201", "ACCEPTED" to "202",
            "NON_AUTHORITATIVE_INFORMATION" to "203", "NO_CONTENT" to "204", "RESET_CONTENT" to "205",
            "PARTIAL_CONTENT" to "206", "MULTIPLE_CHOICES" to "300", "MOVED_PERMANENTLY" to "301", "FOUND" to "302",
            "SEE_OTHER" to "303", "NOT_MODIFIED" to "304", "TEMPORARY_REDIRECT" to "307",
            "PERMANENT_REDIRECT" to "308", "BAD_REQUEST" to "400", "UNAUTHORIZED" to "401",
            "PAYMENT_REQUIRED" to "402", "FORBIDDEN" to "403", "NOT_FOUND" to "404", "METHOD_NOT_ALLOWED" to "405",
            "NOT_ACCEPTABLE" to "406", "REQUEST_TIMEOUT" to "408", "CONFLICT" to "409", "GONE" to "410",
            "PRECONDITION_FAILED" to "412", "PAYLOAD_TOO_LARGE" to "413", "UNSUPPORTED_MEDIA_TYPE" to "415",
            "UNPROCESSABLE_ENTITY" to "422", "UNPROCESSABLE_CONTENT" to "422", "TOO_MANY_REQUESTS" to "429",
            "INTERNAL_SERVER_ERROR" to "500", "NOT_IMPLEMENTED" to "501", "BAD_GATEWAY" to "502",
            "SERVICE_UNAVAILABLE" to "503", "GATEWAY_TIMEOUT" to "504",
        )
    }
}
