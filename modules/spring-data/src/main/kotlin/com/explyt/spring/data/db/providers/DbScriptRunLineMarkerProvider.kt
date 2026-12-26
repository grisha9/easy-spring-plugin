/*
 * Copyright (c) 2024 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.providers

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.DbScriptUtil
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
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
        val value = property.initializer?.toUElementOfType<UExpression>()?.evaluateString() ?: return null
        val file = psiElement.containingFile.originalFile.virtualFile ?: return null

        return Info(
            AllIcons.RunConfigurations.TestState.Run,
            arrayOf(RunDbScriptStringAction(value, file)),
            { message("explyt.spring.db.script.run") }
        )
    }
}

private class RunDbScriptStringAction(private val value: String, private val file: VirtualFile) :
    DumbAwareAction(message("explyt.spring.db.script.run"), null, AllIcons.RunConfigurations.TestState.Run) {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        // Read on click: line markers are cached and are not updated when another connection is selected
        val connection = DbScriptUtil.getConnection(project, file)
        if (connection == null) {
            Messages.showErrorDialog(
                project,
                message("explyt.spring.db.script.connection.not.selected"),
                message("explyt.spring.db.script.run")
            )
            return
        }
        println("${connection.name}: $value")
    }
}
