/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.langinjection

import com.explyt.jpa.langinjection.JpqlInjectorBase
import com.explyt.spring.data.db.DbScriptUtil
import com.intellij.lang.Language
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.uast.UElement

/** Injects SQL into string variables, e.g. `val sql = "select * from table"`, in Easy Spring DB scripts. */
class DbScriptSqlLanguageInjector : JpqlInjectorBase() {

    override fun isValidPlace(uElement: UElement): Boolean {
        if (uElement.lang != KotlinLanguage.INSTANCE) return false
        val sourcePsi = uElement.sourcePsi ?: return false
        // "...".trimIndent()
        if (!DbScriptUtil.isDbScript(sourcePsi)) return false
        val expression = (sourcePsi.parent as? KtDotQualifiedExpression)
            ?.takeIf { it.receiverExpression == sourcePsi }
            ?: sourcePsi
        // Not UVariable: UAST returns null for top-level properties of kts files.
        val property = expression.parent as? KtProperty ?: return false
        return property.initializer == expression
    }

    override fun getSqlLanguage(sourcePsi: PsiElement?): Language {
        return SqlNativeSpringQueryLanguageInjector.getSqlLanguage()
    }
}
