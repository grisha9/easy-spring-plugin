/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.action

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.DB
import com.explyt.spring.data.db.DbConnection
import com.explyt.spring.data.db.EASY_SPRING
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.SimpleJavaParameters
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Saves schemas of the selected connection to `<project root>/.easy-spring/db/<connectionName>/schemas.csv`,
 * see [DbProcessAction]. The existing file is overwritten.
 */
class LoadDbSchemasAction(
    project: Project,
    private val selectedConnection: () -> DbConnection?
) : DbProcessAction(project, message("explyt.spring.db.schemas.load"), AllIcons.Actions.Refresh, "SCHEMA") {

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = selectedConnection()?.let { getSchemasPath(it) } != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val connection = selectedConnection() ?: return
        runProcess(connection)
    }

    override fun configure(connection: DbConnection, javaParameters: SimpleJavaParameters) {
        val path = getSchemasPath(connection) ?: return
        try {
            Files.createDirectories(path.parent)
        } catch (e: IOException) {
            throw ExecutionException(
                message("explyt.spring.db.schemas.directory.error", e.message ?: e.javaClass.simpleName), e
            )
        }
        javaParameters.env = javaParameters.env + (ENV_FILE_PATH to path.toString())
    }

    /** Makes the file written by the external process visible in the IDE. */
    override fun onSuccess(connection: DbConnection) {
        getSchemasPath(connection)?.let { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it) }
    }

    private fun getSchemasPath(connection: DbConnection): Path? {
        val projectRoot = project.basePath ?: return null
        val directoryName = connection.name?.replace(ILLEGAL_FILE_NAME_CHARS, "_") ?: return null
        return Path.of(projectRoot, EASY_SPRING, DB, directoryName, "schemas.csv")
    }

    private companion object {
        const val ENV_FILE_PATH = "easy.spring.db.file.path"
    }
}
