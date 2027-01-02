/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.intellij.openapi.progress.ProgressManager
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.*
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.toUElementOfType

/**
 * Computes the value of a string expression without running the script.
 *
 * UAST evaluates only compile-time constants, so string templates, concatenation, references to other `val`s
 * and `trimIndent()`, `trimMargin()`, `trim()` calls are handled here.
 */
object DbScriptSqlEvaluator {

    /**
     * Fast syntax check without resolve: returns true for a string literal, a call on it or a concatenation with it.
     * The value of such expression may still be unknown, see [evaluateString].
     */
    fun containsString(expression: KtExpression?): Boolean = when (expression) {
        is KtStringTemplateExpression -> true
        is KtParenthesizedExpression -> containsString(expression.expression)
        is KtDotQualifiedExpression -> containsString(expression.receiverExpression)
        is KtBinaryExpression -> expression.operationToken == KtTokens.PLUS &&
                (containsString(expression.left) || containsString(expression.right))

        else -> false
    }

    /**
     * Returns null if [expression] is not a string or its value is known only at runtime.
     * Resolves references, so it must be called in a background read action.
     */
    fun evaluateString(expression: KtExpression): String? = evaluate(expression, emptySet()) as? String

    /** [visited] contains properties being evaluated, it protects from cyclic references. */
    private fun evaluate(expression: KtExpression?, visited: Set<KtProperty>): Any? {
        ProgressManager.checkCanceled()
        return when (expression) {
            null -> null
            is KtParenthesizedExpression -> evaluate(expression.expression, visited)
            is KtStringTemplateExpression -> evaluateTemplate(expression, visited)
            is KtDotQualifiedExpression -> evaluateTrimCall(expression, visited) ?: evaluateConstant(expression)
            is KtBinaryExpression -> evaluateConcatenation(expression, visited) ?: evaluateConstant(expression)
            is KtNameReferenceExpression -> evaluateReference(expression, visited) ?: evaluateConstant(expression)
            else -> evaluateConstant(expression)
        }
    }

    private fun evaluateConstant(expression: KtExpression): Any? {
        return expression.toUElementOfType<UExpression>()?.evaluate()
    }

    private fun evaluateTemplate(template: KtStringTemplateExpression, visited: Set<KtProperty>): String? {
        val result = StringBuilder()
        for (entry in template.entries) {
            val value = when (entry) {
                is KtEscapeStringTemplateEntry -> entry.unescapedValue
                is KtStringTemplateEntryWithExpression -> evaluate(entry.expression, visited) ?: return null
                else -> entry.text
            }
            result.append(value)
        }
        return result.toString()
    }

    private fun evaluateConcatenation(expression: KtBinaryExpression, visited: Set<KtProperty>): String? {
        if (expression.operationToken != KtTokens.PLUS) return null
        val left = evaluate(expression.left, visited) as? String ?: return null
        val right = evaluate(expression.right, visited) ?: return null
        return left + right
    }

    private fun evaluateTrimCall(expression: KtDotQualifiedExpression, visited: Set<KtProperty>): String? {
        val call = expression.selectorExpression as? KtCallExpression ?: return null
        // trim { predicate }
        if (call.lambdaArguments.isNotEmpty()) return null
        val arguments = call.valueArguments
        val functionName = call.calleeExpression?.text
        if (functionName !in TRIM_FUNCTIONS) return null
        val receiver = evaluate(expression.receiverExpression, visited) as? String ?: return null

        return when {
            functionName == "trimMargin" && arguments.size == 1 -> {
                val marginPrefix = evaluate(arguments.single().getArgumentExpression(), visited) as? String
                marginPrefix?.takeIf { it.isNotBlank() }?.let { receiver.trimMargin(it) }
            }

            arguments.isNotEmpty() -> null
            functionName == "trimIndent" -> receiver.trimIndent()
            functionName == "trimMargin" -> receiver.trimMargin()
            else -> receiver.trim()
        }
    }

    private fun evaluateReference(expression: KtNameReferenceExpression, visited: Set<KtProperty>): Any? {
        val property = expression.references.firstNotNullOfOrNull { it.resolve() as? KtProperty } ?: return null
        // The value of var may be changed after the declaration
        if (property.isVar || property in visited) return null
        return evaluate(property.initializer, visited + property)
    }

    private val TRIM_FUNCTIONS = setOf("trimIndent", "trimMargin", "trim")
}
