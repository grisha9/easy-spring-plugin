/*
 * Copyright (c) 2024 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web

import com.explyt.spring.core.util.SpringCoreUtil
import com.explyt.spring.web.view.EndpointsToolWindow
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.Callable


class EndpointsToolWindowFactory : ToolWindowFactory {

    override fun shouldBeAvailable(project: Project): Boolean = false

    override fun init(toolWindow: ToolWindow) {
        val connection = toolWindow.project.messageBus.connect(toolWindow.disposable)
        connection.subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
            override fun rootsChanged(event: ModuleRootEvent) = updateAvailability(toolWindow)
        })
        connection.subscribe(DumbService.DUMB_MODE, object : DumbService.DumbModeListener {
            override fun exitDumbMode() = updateAvailability(toolWindow)
        })
        updateAvailability(toolWindow)
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        toolWindow.helpId = "explyt.endpoints.tool.window"
        toolWindow.title = SpringWebBundle.message("explyt.web.endpoints.tool.window.title")

        val endpointsToolWindow = EndpointsToolWindow(project)

        val content = toolWindow.contentManager.factory.createContent(endpointsToolWindow.component, "", false)
        content.isCloseable = true

        toolWindow.contentManager.addContent(content)
        toolWindow.contentManager.setSelectedContent(content, true)
    }

    private fun updateAvailability(toolWindow: ToolWindow) {
        val project = toolWindow.project
        ReadAction.nonBlocking(Callable { SpringCoreUtil.isSpringProject(project) })
            .inSmartMode(project)
            .expireWith(toolWindow.disposable)
            .coalesceBy(EndpointsToolWindowFactory::class.java, project)
            .finishOnUiThread(ModalityState.nonModal()) { toolWindow.isAvailable = it }
            .submit(AppExecutorUtil.getAppExecutorService())
    }
}