/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db.action

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.DbConnection
import com.explyt.spring.data.db.DbObject
import com.intellij.execution.configurations.SimpleJavaParameters
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import java.io.IOException
import java.nio.file.Path
import javax.swing.Icon

/**
 * Saves the result of [operation] to the `<project root>/.easy-spring/db/<connectionName>` directory,
 * see [DbProcessAction]. Existing files are overwritten. The loaded objects are passed to [onLoaded] on EDT.
 */
abstract class LoadDbObjectsAction(
    project: Project,
    title: String,
    icon: Icon,
    operation: String,
    private val onLoaded: (DbConnection, List<DbObject>) -> Unit
) : DbProcessAction(project, title, icon, operation) {

    /**
     * Reads objects written by the external process. Called on a background thread.
     * @throws IOException if the result cannot be read; its message is shown to the user.
     */
    protected abstract fun readObjects(resultDirectory: Path): List<DbObject>

    override fun configure(connection: DbConnection, javaParameters: SimpleJavaParameters) {
        addResultDirectory(connection, javaParameters)
    }

    /** Makes the file written by the external process visible in the IDE and reads the loaded objects from it. */
    override fun onSuccess(connection: DbConnection) {
        val path = getResultDirectory(connection) ?: return
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
        val objects = try {
            readObjects(path)
        } catch (e: IOException) {
            showError(message("explyt.spring.db.schemas.read.error", e.message ?: e.javaClass.simpleName))
            return
        }
        ApplicationManager.getApplication().invokeLater(
            { onLoaded(connection, objects) }, ModalityState.any(), project.disposed
        )
    }
}
