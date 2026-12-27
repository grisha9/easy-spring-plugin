/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.explyt.spring.data.SpringDataBundle
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.Callable

/** The tool window is available only if project libraries contain a JDBC driver, see [DbDriverUtil.hasDriver]. */
class DbToolWindowFactory : ToolWindowFactory, DumbAware {

    // Hidden until the background search started in [init] finds a driver.
    override fun shouldBeAvailable(project: Project): Boolean = false

    override fun init(toolWindow: ToolWindow) {
        val connection = toolWindow.project.messageBus.connect(toolWindow.disposable)
        connection.subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
            override fun rootsChanged(event: ModuleRootEvent) = updateAvailability(toolWindow)
        })
        // Newly added libraries become searchable only after indexing.
        connection.subscribe(DumbService.DUMB_MODE, object : DumbService.DumbModeListener {
            override fun exitDumbMode() = updateAvailability(toolWindow)
        })
        //toolWindow.isAvailable = true
        updateAvailability(toolWindow)
    }

    private fun updateAvailability(toolWindow: ToolWindow) {
        val project = toolWindow.project
        ReadAction.nonBlocking(Callable { DbDriverUtil.hasDriver(project) })
            .inSmartMode(project)
            .expireWith(toolWindow.disposable)
            .coalesceBy(DbToolWindowFactory::class.java, project)
            .finishOnUiThread(ModalityState.nonModal()) { toolWindow.isAvailable = it }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        toolWindow.title = SpringDataBundle.message("explyt.spring.db.tool.window.title")

        val dbToolWindow = DbToolWindow(project)

        val content = toolWindow.contentManager.factory.createContent(dbToolWindow, "", false)
        content.isCloseable = true

        toolWindow.contentManager.addContent(content)
        toolWindow.contentManager.setSelectedContent(content, true)
    }
}
