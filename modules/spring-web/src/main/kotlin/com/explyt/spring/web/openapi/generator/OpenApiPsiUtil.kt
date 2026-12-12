/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.openapi.generator

import com.intellij.codeInsight.AnnotationUtil
import com.intellij.psi.*
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.uast.UClassLiteralExpression
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.toUElement

/**
 * PSI helpers of the OpenAPI generator: annotation attribute access that works for Java PSI and Kotlin light
 * elements, Javadoc/KDoc extraction, and FQNs of the annotations the generator understands.
 */
internal object OpenApiPsiUtil {

    // ------------------------------------------------------------------ annotations

    fun PsiModifierListOwner.findAnnotation(fqns: Collection<String>): PsiAnnotation? =
        AnnotationUtil.findAnnotation(this, fqns, true)

    fun Collection<PsiModifierListOwner>.findAnnotation(fqns: Collection<String>): PsiAnnotation? =
        firstNotNullOfOrNull { it.findAnnotation(fqns) }

    fun PsiModifierListOwner.hasAnnotation(fqns: Collection<String>): Boolean = findAnnotation(fqns) != null

    fun PsiAnnotation.attribute(name: String): PsiAnnotationMemberValue? = findDeclaredAttributeValue(name)

    fun PsiAnnotation.stringAttr(name: String): String? = attribute(name)?.let { constantOf(it) as? String }

    /** First non-blank string among [names] (e.g. `value` / `name` aliases). */
    fun PsiAnnotation.stringAttr(vararg names: String): String? =
        names.firstNotNullOfOrNull { name -> stringAttr(name)?.takeIf { it.isNotBlank() } }

    fun PsiAnnotation.stringsAttr(name: String): List<String> =
        AnnotationUtil.arrayAttributeValues(attribute(name)).mapNotNull { constantOf(it) as? String }

    fun PsiAnnotation.booleanAttr(name: String): Boolean? = attribute(name)?.let { constantOf(it) as? Boolean }

    fun PsiAnnotation.numberAttr(name: String): Number? = attribute(name)?.let { constantOf(it) as? Number }

    fun PsiAnnotation.enumAttr(name: String): String? {
        val value = attribute(name) ?: return null
        (value as? PsiReferenceExpression)?.referenceName?.let { return it }
        (value.toUElement() as? UReferenceExpression)?.resolvedName?.let { return it }
        return value.text?.substringAfterLast('.')?.takeIf { it.isNotBlank() }
    }

    fun PsiAnnotation.classAttr(name: String): PsiType? {
        val value = attribute(name) ?: return null
        (value as? PsiClassObjectAccessExpression)?.operand?.type?.let { return it }
        return (value.toUElement() as? UClassLiteralExpression)?.type
    }

    fun PsiAnnotation.annotationsAttr(name: String): List<PsiAnnotation> =
        AnnotationUtil.arrayAttributeValues(attribute(name)).filterIsInstance<PsiAnnotation>()

    fun PsiAnnotation.annotationAttr(name: String): PsiAnnotation? = attribute(name) as? PsiAnnotation

    private fun constantOf(value: PsiAnnotationMemberValue): Any? {
        val helper = JavaPsiFacade.getInstance(value.project).constantEvaluationHelper
        return helper.computeConstantExpression(value)
            ?: (value.toUElement() as? UExpression)?.evaluate()
    }

    // ------------------------------------------------------------------ documentation

    data class DocInfo(
        val description: String?,
        /** `@param` and `@property` tags: name -> text. */
        val params: Map<String, String>,
        val returns: String?,
    ) {
        val summary: String?
            get() = description?.let { text ->
                val firstSentence = text.substringBefore("\n\n").substringBefore(". ").trim()
                firstSentence.removeSuffix(".").takeIf { it.isNotBlank() }
            }
    }

    fun docOf(element: PsiElement?): DocInfo? {
        val raw = rawDocText(element) ?: return null
        return parseDoc(raw)
    }

    private fun rawDocText(element: PsiElement?): String? {
        if (element == null) return null
        val navigation = element.navigationElement ?: element
        (navigation as? PsiDocCommentOwner)?.docComment?.text?.let { return it }
        (element as? PsiDocCommentOwner)?.docComment?.text?.let { return it }
        (navigation as? KtDeclaration)?.docComment?.text?.let { return it }
        return null
    }

    private fun parseDoc(raw: String): DocInfo {
        val lines = raw
            .removePrefix("/**").removeSuffix("*/")
            .lines()
            .map { line -> line.trim().removePrefix("*").removePrefix(" ").trimEnd() }

        val description = StringBuilder()
        val params = linkedMapOf<String, String>()
        var returns: String? = null

        var currentTag: String? = null
        var currentName: String? = null
        val currentText = StringBuilder()

        fun flushTag() {
            val text = cleanInline(currentText.toString()).trim()
            when (currentTag) {
                "param", "property" -> currentName?.let { if (text.isNotEmpty()) params.putIfAbsent(it, text) }
                "return" -> if (text.isNotEmpty()) returns = text
            }
            currentTag = null
            currentName = null
            currentText.setLength(0)
        }

        for (line in lines) {
            if (line.startsWith("@")) {
                flushTag()
                val tag = line.substring(1).substringBefore(' ')
                val rest = line.substringAfter(' ', "").trim()
                currentTag = tag
                if (tag == "param" || tag == "property") {
                    currentName = rest.substringBefore(' ').removeSurrounding("<", ">").removeSurrounding("[", "]")
                    currentText.append(rest.substringAfter(' ', ""))
                } else {
                    currentText.append(rest)
                }
            } else if (currentTag != null) {
                currentText.append('\n').append(line)
            } else {
                description.append(line).append('\n')
            }
        }
        flushTag()

        val descriptionText = cleanInline(description.toString())
            .replace(MULTIPLE_EMPTY_LINES, "\n\n")
            .trim()
            .takeIf { it.isNotEmpty() }
        return DocInfo(descriptionText, params, returns)
    }

    private fun cleanInline(text: String): String = text
        .replace(INLINE_TAG, "$1")
        .replace(PARAGRAPH_TAG, "\n")
        .replace(SIMPLE_HTML_TAG, "")

    private val INLINE_TAG = Regex("""\{@\w+\s+([^}]*)}""")
    private val PARAGRAPH_TAG = Regex("""(?i)</?p\s*/?>|<br\s*/?>""")
    private val SIMPLE_HTML_TAG = Regex("""(?i)</?(b|i|em|strong|code|tt|ul|ol|li|pre)>""")
    private val MULTIPLE_EMPTY_LINES = Regex("""\n{3,}""")

    // ------------------------------------------------------------------ well-known FQNs

    private fun validation(simpleName: String) = setOf(
        "jakarta.validation.constraints.$simpleName",
        "javax.validation.constraints.$simpleName",
    )

    val NOT_NULL = validation("NotNull")
    val NOT_BLANK = validation("NotBlank")
    val NOT_EMPTY = validation("NotEmpty")
    val SIZE = validation("Size")
    val MIN = validation("Min")
    val MAX = validation("Max")
    val DECIMAL_MIN = validation("DecimalMin")
    val DECIMAL_MAX = validation("DecimalMax")
    val POSITIVE = validation("Positive")
    val POSITIVE_OR_ZERO = validation("PositiveOrZero")
    val NEGATIVE = validation("Negative")
    val NEGATIVE_OR_ZERO = validation("NegativeOrZero")
    val PATTERN = validation("Pattern")
    val EMAIL = validation("Email")
    val HIBERNATE_LENGTH = setOf("org.hibernate.validator.constraints.Length")
    val HIBERNATE_RANGE = setOf("org.hibernate.validator.constraints.Range")

    val DEPRECATED = setOf(CommonClassNames.JAVA_LANG_DEPRECATED, "kotlin.Deprecated")

    private const val JACKSON = "com.fasterxml.jackson.annotation"
    val JSON_IGNORE = setOf("$JACKSON.JsonIgnore")
    val JSON_IGNORE_PROPERTIES = setOf("$JACKSON.JsonIgnoreProperties")
    val JSON_PROPERTY = setOf("$JACKSON.JsonProperty")
    val JSON_BACK_REFERENCE = setOf("$JACKSON.JsonBackReference")
    val JSON_VALUE = setOf("$JACKSON.JsonValue")
    val JSON_TYPE_INFO = setOf("$JACKSON.JsonTypeInfo")
    val JSON_SUB_TYPES = setOf("$JACKSON.JsonSubTypes")
    val JSON_TYPE_NAME = setOf("$JACKSON.JsonTypeName")
    val JSON_NAMING = setOf(
        "com.fasterxml.jackson.databind.annotation.JsonNaming",
        "tools.jackson.databind.annotation.JsonNaming",
    )

    private const val SWAGGER = "io.swagger.v3.oas.annotations"
    val SWAGGER_SCHEMA = setOf("$SWAGGER.media.Schema")
    val SWAGGER_PARAMETER = setOf("$SWAGGER.Parameter")
    val SWAGGER_OPERATION = setOf("$SWAGGER.Operation")
    val SWAGGER_HIDDEN = setOf("$SWAGGER.Hidden")
    val SWAGGER_TAG = setOf("$SWAGGER.tags.Tag")
    val SWAGGER_TAGS = setOf("$SWAGGER.tags.Tags")
    val SWAGGER_API_RESPONSE = setOf("$SWAGGER.responses.ApiResponse")
    val SWAGGER_API_RESPONSES = setOf("$SWAGGER.responses.ApiResponses")

    /** Lombok annotations that generate public getters for all instance fields of the class. */
    val LOMBOK_GETTERS_FOR_CLASS = setOf("lombok.Data", "lombok.Value")
    val LOMBOK_GETTER = setOf("lombok.Getter")

    val RESPONSE_STATUS = setOf("org.springframework.web.bind.annotation.ResponseStatus")
    val REQUEST_PART = setOf("org.springframework.web.bind.annotation.RequestPart")
    val MODEL_ATTRIBUTE = setOf("org.springframework.web.bind.annotation.ModelAttribute")
    const val PAGEABLE = "org.springframework.data.domain.Pageable"
    const val KOTLIN_CONTINUATION = "kotlin.coroutines.Continuation"

    /** Header parameters that OpenAPI forbids to describe as parameters. */
    val IGNORED_HEADERS = setOf("accept", "content-type", "authorization")
}
