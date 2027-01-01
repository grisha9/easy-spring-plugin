/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.action

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.DbConnection
import com.explyt.spring.data.db.DbObject
import com.explyt.spring.data.db.readDbTables
import com.intellij.execution.configurations.SimpleJavaParameters
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import java.nio.file.Path

/** Saves tables of [schema] to `<schema>.tables.csv`, see [LoadDbObjectsAction]. */
class LoadDbTablesAction(
    project: Project,
    private val connection: DbConnection,
    private val schema: String,
    onLoaded: (DbConnection, List<DbObject>) -> Unit
) : LoadDbObjectsAction(
    project, message("explyt.spring.db.tables.load"), AllIcons.Actions.Refresh, "TABLES", onLoaded
) {

    override fun actionPerformed(e: AnActionEvent) = run()

    fun run() = runProcess(connection)

    override fun configure(connection: DbConnection, javaParameters: SimpleJavaParameters) {
        super.configure(connection, javaParameters)
        javaParameters.env = javaParameters.env + (ENV_SCHEMA to schema)
    }

    override fun readObjects(resultDirectory: Path): List<DbObject> = readDbTables(resultDirectory, schema)
}
