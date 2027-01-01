/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.action.CreateDbScriptAction
import com.explyt.spring.data.db.action.LoadDbSchemasAction
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.ui.CollectionListModel
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.EditorNotifications
import com.intellij.ui.PopupHandler
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import java.awt.Component
import java.awt.Point
import java.awt.event.MouseEvent

class DbToolWindow(private val project: Project) : SimpleToolWindowPanel(true) {

    private val connectionsModel = CollectionListModel(DbConnectionStateService.getInstance(project).connections)
    private val connectionsList = JBList(connectionsModel)

    init {
        connectionsList.cellRenderer = textListCellRenderer { it?.name }
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                val connection = connectionsList.selectedValue ?: return false
                editConnection(connection)
                return true
            }
        }.installOn(connectionsList)
        setContent(JBScrollPane(connectionsList))

        val editAction = EditConnectionAction()
        val removeAction = RemoveConnectionAction()
        val actionManager = ActionManager.getInstance()
        val actionGroup = DefaultActionGroup(CreateConnectionAction(), editAction, removeAction)
        val actionToolbar = actionManager.createActionToolbar("EasytDbToolWindow", actionGroup, true)
        actionToolbar.targetComponent = this
        toolbar = actionToolbar.component

        val createScriptAction = CreateDbScriptAction(project) { connectionsList.selectedValue }
        val loadSchemasAction = LoadDbSchemasAction(project) { connectionsList.selectedValue }
        val popupGroup = DefaultActionGroup(createScriptAction, loadSchemasAction, editAction, removeAction)
        connectionsList.addMouseListener(object : PopupHandler() {
            override fun invokePopup(comp: Component, x: Int, y: Int) {
                val index = connectionsList.locationToIndex(Point(x, y))
                if (index < 0 || connectionsList.getCellBounds(index, index)?.contains(x, y) != true) return
                connectionsList.selectedIndex = index
                val popupMenu = actionManager.createActionPopupMenu("EasytDbToolWindowPopup", popupGroup)
                popupMenu.setTargetComponent(connectionsList)
                popupMenu.component.show(comp, x, y)
            }
        })
    }

    private fun otherNames(excluded: DbConnection?): Set<String> =
        connectionsModel.items.asSequence()
            .filter { it.id != excluded?.id }
            .mapNotNullTo(HashSet()) { it.name }

    private fun editConnection(connection: DbConnection) {
        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val password = DbConnectionStateService.getInstance(project).getPassword(connection) ?: ""
            application.invokeLater({
                val dialog = DbConnectionDialog(project, otherNames(connection), connection, password)
                if (!dialog.showAndGet()) return@invokeLater
                saveInBackground(dialog) { service, newConnection, newPassword ->
                    service.updateConnection(newConnection, newPassword)
                }
            }, ModalityState.nonModal(), project.disposed)
        }
    }

    private fun saveInBackground(
        dialog: DbConnectionDialog,
        save: (DbConnectionStateService, DbConnection, String) -> Boolean
    ) {
        val connection = dialog.getConnection()
        val password = dialog.getPassword()
        updateInBackground { service -> save(service, connection, password) }
    }

    /** Runs [update] on a pooled thread, then refreshes the list from the stored state on EDT. */
    private fun updateInBackground(update: (DbConnectionStateService) -> Unit) {
        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val service = DbConnectionStateService.getInstance(project)
            update(service)
            val connections = service.connections
            application.invokeLater({
                connectionsModel.replaceAll(connections)
                EditorNotifications.getInstance(project).updateAllNotifications()
            }, ModalityState.any(), project.disposed)
        }
    }

    private inner class CreateConnectionAction : DumbAwareAction(
        message("explyt.spring.db.connection.create"), null, AllIcons.General.Add
    ) {
        override fun getActionUpdateThread() = ActionUpdateThread.BGT

        override fun actionPerformed(e: AnActionEvent) {
            val dialog = DbConnectionDialog(project, otherNames(null))
            if (!dialog.showAndGet()) return
            saveInBackground(dialog) { service, connection, password -> service.addConnection(connection, password) }
        }
    }

    private inner class EditConnectionAction : DumbAwareAction(
        message("explyt.spring.db.connection.edit"), null, AllIcons.Actions.Edit
    ) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = connectionsList.selectedValue != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            val connection = connectionsList.selectedValue ?: return
            editConnection(connection)
        }
    }

    private inner class RemoveConnectionAction : DumbAwareAction(
        message("explyt.spring.db.connection.remove"), null, AllIcons.General.Remove
    ) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = connectionsList.selectedValue != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            val connection = connectionsList.selectedValue ?: return
            val answer = Messages.showYesNoDialog(
                project,
                message("explyt.spring.db.connection.remove.confirm", connection.name ?: ""),
                message("explyt.spring.db.connection.remove"),
                Messages.getQuestionIcon()
            )
            if (answer != Messages.YES) return
            updateInBackground { service -> service.removeConnection(connection) }
        }
    }
}
