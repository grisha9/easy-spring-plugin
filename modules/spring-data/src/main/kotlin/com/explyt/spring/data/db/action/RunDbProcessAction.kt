/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.action

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.DbConnection
import com.explyt.spring.data.db.DbConnectionStateService
import com.intellij.execution.configurations.SimpleJavaParameters
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages

/**
 * Runs [sql] and shows its output in the Run tool window, see [DbProcessAction].
 * [sql] is passed via the [PROPERTY_SQL] system property.
 *
 * [connectionName] is requested on every run, so the action may be cached while another connection is selected.
 */
class RunDbProcessAction(
    project: Project,
    private val sql: String,
    private val connectionName: () -> String?
) : DbProcessAction(project, message("explyt.spring.db.connection.run"), AllIcons.Actions.Execute, "SQL") {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val connection = connectionName()?.let { DbConnectionStateService.getInstance(project).getConnection(it) }
        if (connection == null) {
            Messages.showErrorDialog(
                project,
                message("explyt.spring.db.script.connection.not.selected"),
                message("explyt.spring.db.connection.run")
            )
            return
        }
        runProcess(connection)
    }

    override fun configure(connection: DbConnection, javaParameters: SimpleJavaParameters) {
        javaParameters.vmParametersList.addProperty(PROPERTY_SQL, sql)
    }

    private companion object {
        const val PROPERTY_SQL = "easy.spring.db.sql"
    }
}
