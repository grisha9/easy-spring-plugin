/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement

const val SCRIPTS = "scripts"
const val DB = "db"
const val EASY_SPRING = ".easy-spring"

object DbScriptUtil {

    /** Returns true if [psiElement] belongs to a kts file located in `.easy-spring/db/scripts`. */
    fun isDbScript(psiElement: PsiElement): Boolean {
        // originalFile: completion works with an in-memory copy of the file
        val file = psiElement.containingFile?.originalFile?.virtualFile ?: return false
        return isDbScript(file)
    }

    fun isDbScript(file: VirtualFile): Boolean {
        if (file.extension != "kts") return false
        val scripts = file.parent?.takeIf { it.name == SCRIPTS } ?: return false
        val db = scripts.parent?.takeIf { it.name == DB } ?: return false
        return db.parent?.name == EASY_SPRING
    }

    /** Returns the connection selected for the script [file], or null if it is not selected or was removed. */
    fun getConnection(project: Project, file: VirtualFile): DbConnection? {
        val id = DbScriptStateService.getInstance(project).getConnectionId(file.path) ?: return null
        return DbConnectionStateService.getInstance(project).connections.firstOrNull { it.id == id }
    }

    /** Stores the connection id, not the name, so the selection survives renaming of the connection. */
    fun setConnection(project: Project, file: VirtualFile, connection: DbConnection) {
        val connectionId = connection.id ?: return
        val scriptService = DbScriptStateService.getInstance(project)
        scriptService.setConnectionId(file.path, connectionId)

        val connectionIds = DbConnectionStateService.getInstance(project).connections.mapNotNullTo(HashSet()) { it.id }
        ApplicationManager.getApplication().executeOnPooledThread { scriptService.removeStaleEntries(connectionIds) }
    }
}
