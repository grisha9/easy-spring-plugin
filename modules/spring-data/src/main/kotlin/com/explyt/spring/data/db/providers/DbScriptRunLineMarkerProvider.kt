/*
 * Copyright (c) 2024 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.providers

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.DbScriptSqlEvaluator
import com.explyt.spring.data.db.DbScriptUtil
import com.explyt.spring.data.db.action.RunDbScriptAction
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.icons.AllIcons
import com.intellij.psi.PsiElement
import com.intellij.psi.createSmartPointer
import org.jetbrains.kotlin.psi.KtProperty

/** Adds a run marker to string variables, e.g. `val sql = "select * from table"`, in Easy Spring DB scripts. */
class DbScriptRunLineMarkerProvider : RunLineMarkerContributor() {

    override fun getInfo(psiElement: PsiElement): Info? {
        // Not UVariable: UAST returns null for top-level properties of kts files.
        val property = psiElement.parent as? KtProperty ?: return null
        if (property.nameIdentifier != psiElement || !DbScriptUtil.isDbScript(psiElement)) return null
        // Only a syntax check: the value is evaluated on click, because it requires resolve
        if (!DbScriptSqlEvaluator.containsString(property.initializer)) return null
        val file = psiElement.containingFile.originalFile.virtualFile ?: return null
        val project = psiElement.project

        // The connection is read on click: line markers are not updated when another connection is selected
        val runAction = RunDbScriptAction(project, property.createSmartPointer()) {
            DbScriptUtil.getConnection(project, file)?.name
        }
        return Info(
            AllIcons.RunConfigurations.TestState.Run,
            arrayOf(runAction),
            { message("explyt.spring.db.script.run") }
        )
    }
}
