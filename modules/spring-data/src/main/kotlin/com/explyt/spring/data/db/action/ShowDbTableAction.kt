/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.action

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.DbConnection
import com.intellij.execution.configurations.SimpleJavaParameters
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem

/**
 * Saves the description of [table] to `<project root>/.easy-spring/db/<connectionName>/<schema>.<table>.md`
 * and opens the file in the editor, see [DbProcessAction]. The existing file is overwritten.
 * [schema] is null if the database has no schemas, e.g. SQLite; the file is named `<table>.md` then.
 */
class ShowDbTableAction(
    project: Project,
    private val connection: DbConnection,
    private val schema: String?,
    private val table: String
) : DbProcessAction(project, message("explyt.spring.db.table.show"), AllIcons.Nodes.DataTables, "TABLE") {

    override fun actionPerformed(e: AnActionEvent) = run()

    fun run() = runProcess(connection)

    override fun configure(connection: DbConnection, javaParameters: SimpleJavaParameters) {
        addResultDirectory(connection, javaParameters)
        javaParameters.env = javaParameters.env + (ENV_TABLE to table)
        if (schema != null) {
            javaParameters.env = javaParameters.env + (ENV_SCHEMA to schema)
        }
    }

    override fun onSuccess(connection: DbConnection) {
        // The same name as in JdbcMain.extractTable
        val fileName = (if (schema == null) table else "$schema.$table") + ".md"
        val path = getResultDirectory(connection)?.resolve(fileName) ?: return
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
        if (file == null) {
            showError(message("explyt.spring.db.table.file.not.found", path.toString()))
            return
        }
        // The file may be already known to the IDE with the content of a previous run
        file.refresh(false, false)
        ApplicationManager.getApplication().invokeLater({
            if (file.isValid) FileEditorManager.getInstance(project).openFile(file, true)
        }, ModalityState.nonModal(), project.disposed)
    }

    private companion object {
        const val ENV_TABLE = "easy.spring.db.table"
    }
}
