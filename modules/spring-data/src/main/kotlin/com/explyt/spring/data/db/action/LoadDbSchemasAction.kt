/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.action

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.DbConnection
import com.explyt.spring.data.db.DbObject
import com.explyt.spring.data.db.readDbObjects
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import java.nio.file.Path

/**
 * Saves schemas of the selected connection to `schemas.csv`,
 * or its tables to `tables.csv` if the database has no schemas, see [LoadDbObjectsAction].
 */
class LoadDbSchemasAction(
    project: Project,
    private val selectedConnection: () -> DbConnection?,
    onLoaded: (DbConnection, List<DbObject>) -> Unit
) : LoadDbObjectsAction(
    project, message("explyt.spring.db.schemas.load"), AllIcons.Actions.Refresh, "SCHEMA", onLoaded
) {

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = selectedConnection()?.let { getResultDirectory(it) } != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val connection = selectedConnection() ?: return
        runProcess(connection)
    }

    override fun readObjects(resultDirectory: Path): List<DbObject> = readDbObjects(resultDirectory)
}
