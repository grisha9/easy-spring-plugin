/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.action

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.*
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Creates an empty `easyDb<connectionName><index>.kts` file in `<project root>/.easy-spring/db/scripts`
 * for the selected connection and opens it in the editor.
 */
class CreateDbScriptAction(
    private val project: Project,
    private val selectedConnection: () -> DbConnection?
) : DumbAwareAction(message("explyt.spring.db.script.create"), null, AllIcons.Actions.AddFile) {

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = selectedConnection() != null && project.basePath != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val connection = selectedConnection() ?: return
        val connectionName = connection.name ?: return
        val projectRoot = project.basePath ?: return

        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val scriptPath = try {
                createScriptFile(Path.of(projectRoot, EASY_SPRING, DB, SCRIPTS), connectionName)
            } catch (e: IOException) {
                LOG.warn(e)
                application.invokeLater({
                    Messages.showErrorDialog(
                        project,
                        message("explyt.spring.db.script.create.error", e.message ?: e.javaClass.simpleName),
                        message("explyt.spring.db.script.create")
                    )
                }, ModalityState.nonModal(), project.disposed)
                return@executeOnPooledThread
            }
            val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(scriptPath)
                ?: return@executeOnPooledThread
            DbScriptUtil.setConnection(project, file, connection)
            application.invokeLater({
                if (file.isValid) FileEditorManager.getInstance(project).openFile(file, true)
            }, ModalityState.nonModal(), project.disposed)
        }
    }

    /** Creates a script with the first free index, starting from 1. Existing files are never overwritten. */
    private fun createScriptFile(directory: Path, connectionName: String): Path {
        Files.createDirectories(directory)
        val baseName = "easyDb" + connectionName.replace(ILLEGAL_FILE_NAME_CHARS, "_")
        var index = 1
        while (true) {
            try {
                return Files.createFile(directory.resolve("$baseName$index.kts"))
            } catch (_: FileAlreadyExistsException) {
                index++
            }
        }
    }

    private companion object {
        val LOG = logger<CreateDbScriptAction>()
    }
}

val ILLEGAL_FILE_NAME_CHARS = Regex("""[\\/:*?"<>|\p{Cntrl}]""")