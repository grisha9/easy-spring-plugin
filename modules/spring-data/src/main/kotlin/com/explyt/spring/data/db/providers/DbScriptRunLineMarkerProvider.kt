/*
 * Copyright (c) 2024 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.providers

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.DbScriptUtil
import com.explyt.spring.data.db.action.RunDbProcessAction
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.icons.AllIcons
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.evaluateString
import org.jetbrains.uast.toUElementOfType

/** Adds a run marker to string variables, e.g. `val sql = "select * from table"`, in Easy Spring DB scripts. */
class DbScriptRunLineMarkerProvider : RunLineMarkerContributor() {

    override fun getInfo(psiElement: PsiElement): Info? {
        // Not UVariable: UAST returns null for top-level properties of kts files.
        val property = psiElement.parent as? KtProperty ?: return null
        if (property.nameIdentifier != psiElement || !DbScriptUtil.isDbScript(psiElement)) return null
        val sql = property.initializer?.toUElementOfType<UExpression>()?.evaluateString() ?: return null
        val file = psiElement.containingFile.originalFile.virtualFile ?: return null
        val project = psiElement.project

        // The connection is read on click: line markers are not updated when another connection is selected
        val runAction = RunDbProcessAction(project, sql) { DbScriptUtil.getConnection(project, file)?.name }
        return Info(
            AllIcons.RunConfigurations.TestState.Run,
            arrayOf(runAction),
            { message("explyt.spring.db.script.run") }
        )
    }
}
