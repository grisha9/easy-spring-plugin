/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.explyt.spring.data.SpringDataBundle
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory

class DbToolWindowFactory : ToolWindowFactory, DumbAware {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        toolWindow.title = SpringDataBundle.message("explyt.spring.db.tool.window.title")

        val dbToolWindow = DbToolWindow(project)

        val content = toolWindow.contentManager.factory.createContent(dbToolWindow, "", false)
        content.isCloseable = true

        toolWindow.contentManager.addContent(content)
        toolWindow.contentManager.setSelectedContent(content, true)
    }
}
