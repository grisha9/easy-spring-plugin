/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.explyt.spring.data.SpringDataBundle.message
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiModifier
import com.intellij.psi.search.ProjectScope
import com.intellij.psi.search.searches.ClassInheritorsSearch
import com.intellij.ui.MutableCollectionComboBoxModel
import com.intellij.ui.dsl.builder.*
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.*
import java.util.concurrent.Callable
import javax.swing.JComponent

/**
 * Dialog for creating a new connection (when [connection] is null) or editing an existing one.
 * [otherNames] - names of all other connections, used to keep connection name unique.
 */
class DbConnectionDialog(
    private val project: Project,
    private val otherNames: Set<String>,
    private val connection: DbConnection? = null,
    password: String = ""
) : DialogWrapper(project) {

    private var connectionName = connection?.name ?: ""
    private var url = connection?.url ?: ""
    private var username = connection?.username ?: ""
    private var password = password
    private var driverClassName = connection?.driverClassName ?: ""
    private var dbWorkDirectory = connection?.dbWorkDirectory ?: ""

    // Editable: the stored driver is kept even if it is not found in project libraries.
    private val driverModel = MutableCollectionComboBoxModel(
        listOfNotNull(driverClassName.ifEmpty { null }).toMutableList(), driverClassName
    )

    init {
        title = if (connection == null) {
            message("explyt.spring.db.connection.create.title")
        } else {
            message("explyt.spring.db.connection.edit.title")
        }
        init()
        loadDrivers()
    }

    /** Finds all `java.sql.Driver` implementations in project libraries in background and fills the combobox. */
    private fun loadDrivers() {
        ReadAction.nonBlocking(Callable { findDriverClasses() })
            .inSmartMode(project)
            .expireWith(disposable)
            .finishOnUiThread(ModalityState.any()) { drivers ->
                val selected = driverModel.selected
                val allDrivers = (drivers + listOfNotNull(selected?.ifEmpty { null })).distinct().sorted()
                driverModel.removeAll()
                allDrivers.forEach { driverModel.addElement(it) }
                driverModel.selectedItem = selected
            }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    private fun findDriverClasses(): List<String> {
        val librariesScope = ProjectScope.getLibrariesScope(project)
        val driverClass = JavaPsiFacade.getInstance(project)
            .findClass(JDBC_DRIVER_CLASS, ProjectScope.getAllScope(project)) ?: return emptyList()
        return ClassInheritorsSearch.search(driverClass, librariesScope, true).asSequence()
            .filter { !it.isInterface && !it.hasModifierProperty(PsiModifier.ABSTRACT) }
            .mapNotNull { it.qualifiedName }
            .toList()
    }

    override fun createCenterPanel(): JComponent = panel {
        row(message("explyt.spring.db.connection.name")) {
            textField()
                .bindText(::connectionName)
                .align(AlignX.FILL)
                .focused()
                .validationOnApply {
                    when {
                        it.text.isBlank() -> error(message("explyt.spring.db.connection.name.empty"))
                        it.text.trim() in otherNames -> error(message("explyt.spring.db.connection.name.exists"))
                        it.text.any(Char::isWhitespace) -> error(message("explyt.spring.db.connection.name.spaces"))
                        else -> null
                    }
                }
        }
        row(message("explyt.spring.db.connection.url")) {
            textField()
                .bindText(::url)
                .align(AlignX.FILL)
                .validationOnApply {
                    if (it.text.isBlank()) error(message("explyt.spring.db.connection.url.empty")) else null
                }
        }
        row(message("explyt.spring.db.connection.username")) {
            textField().bindText(::username).align(AlignX.FILL)
        }
        row(message("explyt.spring.db.connection.password")) {
            passwordField().bindText(::password).align(AlignX.FILL)
        }
        row(message("explyt.spring.db.connection.driver.path")) {
            comboBox(driverModel)
                .applyToComponent { isEditable = true }
                .bindItem(::driverClassName.toNullableProperty(""))
                .validationOnApply {
                    val selected = it.editor.item as? String ?: it.selectedItem as? String
                    if (selected.isNullOrBlank()) error(message("explyt.spring.db.connection.driver.path.empty")) else null
                }
                .align(AlignX.FILL)
        }
        row(message("explyt.spring.db.connection.work.directory")) {
            textFieldWithBrowseButton(FileChooserDescriptorFactory.createSingleFolderDescriptor(), project)
                .bindText(::dbWorkDirectory)
                .comment("Optional. May be useful for SQLite for example")
                .align(AlignX.FILL)
        }
    }

    /** Returns a new instance; for editing it keeps the id of the original connection. */
    fun getConnection(): DbConnection = DbConnection().also {
        it.id = connection?.id ?: UUID.randomUUID().toString()
        it.name = connectionName.trim()
        it.url = url.trim()
        it.username = username.trim()
        it.driverClassName = driverClassName.trim()
        it.dbWorkDirectory = dbWorkDirectory.trim()
    }

    fun getPassword(): String = password

    private companion object {
        const val JDBC_DRIVER_CLASS = "java.sql.Driver"
    }
}
