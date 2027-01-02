/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.explyt.spring.data.SpringDataBundle.message
import com.explyt.spring.data.db.action.CreateDbScriptAction
import com.explyt.spring.data.db.action.LoadDbSchemasAction
import com.explyt.spring.data.db.action.LoadDbTablesAction
import com.explyt.spring.data.db.action.ShowDbTableAction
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
import com.intellij.ui.*
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.tree.TreeUtil
import java.awt.Component
import java.awt.event.MouseEvent
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

/**
 * Tree of connections; [DbObject]s of a connection are its children once loaded by [LoadDbSchemasAction],
 * tables of a schema are its children once loaded by [LoadDbTablesAction].
 */
class DbToolWindow(private val project: Project) : SimpleToolWindowPanel(true) {

    private val rootNode = DefaultMutableTreeNode()
    private val treeModel = DefaultTreeModel(rootNode)
    private val tree = Tree(treeModel)

    init {
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.toggleClickCount = 0 // double click edits the connection, loads the schema or shows the table
        tree.selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        tree.cellRenderer = DbTreeCellRenderer()
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean {
                val path = tree.getPathForLocation(event.x, event.y) ?: return false
                val connection = getConnection(path) ?: return openDbObject(path)
                editConnection(connection)
                return true
            }
        }.installOn(tree)
        setContent(JBScrollPane(tree))
        showConnections(DbConnectionStateService.getInstance(project).connections)

        val editAction = EditConnectionAction()
        val removeAction = RemoveConnectionAction()
        val actionManager = ActionManager.getInstance()
        val actionGroup = DefaultActionGroup(CreateConnectionAction(), editAction, removeAction)
        val actionToolbar = actionManager.createActionToolbar("EasytDbToolWindow", actionGroup, true)
        actionToolbar.targetComponent = this
        toolbar = actionToolbar.component

        val createScriptAction = CreateDbScriptAction(project) { selectedConnection() }
        val loadSchemasAction = LoadDbSchemasAction(project, ::selectedConnection, ::showDbObjects)
        val popupGroup = DefaultActionGroup(createScriptAction, loadSchemasAction, editAction, removeAction)
        tree.addMouseListener(object : PopupHandler() {
            override fun invokePopup(comp: Component, x: Int, y: Int) {
                val path = TreeUtil.getPathForLocation(tree, x, y) ?: return
                tree.selectionPath = path
                if (getConnection(path) == null) return
                val popupMenu = actionManager.createActionPopupMenu("EasytDbToolWindowPopup", popupGroup)
                popupMenu.setTargetComponent(tree)
                popupMenu.component.show(comp, x, y)
            }
        })
    }

    private fun getConnection(path: TreePath?): DbConnection? =
        (path?.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? DbConnection

    private fun getDbObject(path: TreePath?): DbObject? =
        (path?.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? DbObject

    /** Loads tables of the schema or shows the description of the table. Returns false if [path] is not a [DbObject]. */
    private fun openDbObject(path: TreePath): Boolean {
        val dbObject = getDbObject(path) ?: return false
        val connection = generateSequence(path.parentPath) { it.parentPath }
            .firstNotNullOfOrNull { getConnection(it) }
            ?: return false
        if (dbObject.type == DbObject.SCHEMA) {
            LoadDbTablesAction(project, connection, dbObject.name) { loadedConnection, tables ->
                showTables(loadedConnection, dbObject, tables)
            }.run()
        } else {
            // The parent is the connection itself if the database has no schemas
            val schema = getDbObject(path.parentPath)?.name
            ShowDbTableAction(project, connection, schema, dbObject.name).run()
        }
        return true
    }

    private fun selectedConnection(): DbConnection? = getConnection(tree.selectionPath)

    private fun connectionNodes(): List<DefaultMutableTreeNode> =
        rootNode.children().asSequence().filterIsInstance<DefaultMutableTreeNode>().toList()

    private val DefaultMutableTreeNode.connection: DbConnection?
        get() = userObject as? DbConnection

    /** Updates nodes in place to keep loaded objects, expanded nodes and the selection. */
    private fun showConnections(connections: List<DbConnection>) {
        val ids = connections.mapTo(HashSet()) { it.id }
        val (actualNodes, removedNodes) = connectionNodes().partition { it.connection?.id in ids }
        removedNodes.forEach { treeModel.removeNodeFromParent(it) }

        val nodesById = actualNodes.associateBy { it.connection?.id }
        connections.forEachIndexed { index, connection ->
            val node = nodesById[connection.id]
            if (node == null) {
                treeModel.insertNodeInto(DefaultMutableTreeNode(connection), rootNode, index)
                return@forEachIndexed
            }
            val isSameDatabase = node.connection?.url == connection.url
            node.userObject = connection
            treeModel.nodeChanged(node)
            if (!isSameDatabase) setChildren(node, emptyList())
        }
        // The hidden root stays collapsed if it had no children before
        tree.expandPath(TreePath(rootNode))
    }

    /** Replaces the objects shown under [connection], unless it has been removed or switched to another database. */
    private fun showDbObjects(connection: DbConnection, objects: List<DbObject>) {
        val node = findNode(connection) ?: return
        setChildren(node, objects)
        tree.expandPath(TreePath(node.path))
    }

    /** Replaces the tables shown under [schema], unless the schema is not shown under [connection] anymore. */
    private fun showTables(connection: DbConnection, schema: DbObject, tables: List<DbObject>) {
        val node = findNode(connection)?.children()?.asSequence()
            ?.filterIsInstance<DefaultMutableTreeNode>()
            ?.firstOrNull { it.userObject == schema }
            ?: return
        setChildren(node, tables)
        tree.expandPath(TreePath(node.path))
    }

    private fun findNode(connection: DbConnection): DefaultMutableTreeNode? =
        connectionNodes().firstOrNull { it.connection?.id == connection.id && it.connection?.url == connection.url }

    private fun setChildren(node: DefaultMutableTreeNode, objects: List<DbObject>) {
        node.removeAllChildren()
        objects.forEach { node.add(DefaultMutableTreeNode(it)) }
        treeModel.nodeStructureChanged(node)
    }

    private fun otherNames(excluded: DbConnection?): Set<String> =
        connectionNodes().asSequence()
            .mapNotNull { it.connection }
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

    /** Runs [update] on a pooled thread, then refreshes the tree from the stored state on EDT. */
    private fun updateInBackground(update: (DbConnectionStateService) -> Unit) {
        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val service = DbConnectionStateService.getInstance(project)
            update(service)
            val connections = service.connections
            application.invokeLater({
                showConnections(connections)
                EditorNotifications.getInstance(project).updateAllNotifications()
            }, ModalityState.any(), project.disposed)
        }
    }

    private class DbTreeCellRenderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean
        ) {
            when (val userObject = (value as? DefaultMutableTreeNode)?.userObject) {
                is DbConnection -> append(userObject.name.orEmpty())
                is DbObject -> {
                    val isSchema = userObject.type == DbObject.SCHEMA
                    icon = if (isSchema) AllIcons.Nodes.DataSchema else AllIcons.Nodes.DataTables
                    append(userObject.name)
                    if (!isSchema) {
                        append("  " + userObject.type.lowercase(), SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    }
                }
            }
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
            e.presentation.isEnabled = selectedConnection() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            val connection = selectedConnection() ?: return
            editConnection(connection)
        }
    }

    private inner class RemoveConnectionAction : DumbAwareAction(
        message("explyt.spring.db.connection.remove"), null, AllIcons.General.Remove
    ) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = selectedConnection() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            val connection = selectedConnection() ?: return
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
