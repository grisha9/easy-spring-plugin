/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.explyt.spring.data.SpringDataBundle.message
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.CollectionComboBoxModel
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.EditorNotifications
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.util.ui.JBUI.Borders
import java.awt.BorderLayout
import java.util.function.Function

/** Shows a panel with the DB connection selector above Easy Spring DB scripts. */
class DbScriptEditorPanelProvider : EditorNotificationProvider, DumbAware {

    override fun collectNotificationData(
        project: Project, file: VirtualFile
    ): Function<FileEditor, DbScriptEditorPanel>? {
        if (!DbScriptUtil.isDbScript(file)) return null
        val connections = DbConnectionStateService.getInstance(project).connections
        val selectedId = DbScriptUtil.getConnection(project, file)?.id
        val selected = connections.firstOrNull { it.id == selectedId }
        return Function { fileEditor: FileEditor ->
            DbScriptEditorPanel(fileEditor, project, file, connections, selected)
        }
    }
}

class DbScriptEditorPanel(
    fileEditor: FileEditor,
    project: Project,
    file: VirtualFile,
    connections: List<DbConnection>,
    selected: DbConnection?
) : EditorNotificationPanel(fileEditor, getToolbarBackground()) {

    init {
        val connectionComboBox = ComboBox(CollectionComboBoxModel(connections, selected))
        connectionComboBox.renderer = textListCellRenderer {
            it?.name ?: message("explyt.spring.db.script.connection.none")
        }
        connectionComboBox.addActionListener {
            val connection = connectionComboBox.selectedItem as? DbConnection ?: return@addActionListener
            DbScriptUtil.setConnection(project, file, connection)
            // The same file may be opened in several editors
            EditorNotifications.getInstance(project).updateNotifications(file)
        }

        removeAll()
        border = Borders.empty(0, 8)
        add(panel {
            row(message("explyt.spring.db.script.connection")) {
                cell(connectionComboBox)
            }
        }, BorderLayout.CENTER)
    }
}
