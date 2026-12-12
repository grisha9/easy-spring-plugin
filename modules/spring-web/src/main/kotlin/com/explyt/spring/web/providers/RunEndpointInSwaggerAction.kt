/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.providers

import com.explyt.spring.core.statistic.StatisticActionId
import com.explyt.spring.core.statistic.StatisticService
import com.explyt.spring.web.SpringWebBundle
import com.explyt.spring.web.openapi.OpenApiEndpointBuilder
import com.explyt.spring.web.openapi.OpenApiEndpointBuilder.EndpointWithServer
import com.explyt.spring.web.openapi.generator.OpenApiSpecificationGenerator
import com.explyt.spring.web.util.OpenApiFileUtil
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPsiElementPointer
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.toUElement

/**
 * Opens web endpoints in Swagger UI. The endpoint model is built lazily, on click, from the element
 * referenced by [elementPointer]: a handler method opens that single endpoint, a controller class opens all of its endpoints.
 */
class RunEndpointInSwaggerAction(
    private val elementPointer: SmartPsiElementPointer<PsiElement>
) : AnAction({ SpringWebBundle.message("explyt.web.run.linemarker.swagger.title") }, AllIcons.RunConfigurations.TestState.Run) {

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return

        StatisticService.getInstance().addActionUsage(StatisticActionId.GUTTER_OPENAPI_CONTROLLER_OPEN_IN_SWAGGER)

        OpenApiFileUtil.INSTANCE.createAndShowAsync(project, TextEditorWithPreview.Layout.SHOW_PREVIEW) {
            buildEndpoints()?.let { OpenApiSpecificationGenerator().addEndpoints(it).buildText() }
        }
    }

    private fun buildEndpoints(): EndpointWithServer? {
        return when (val uElement = elementPointer.element.toUElement()) {
            is UMethod -> OpenApiEndpointBuilder.getSingleEndpointInfo(uElement)
            is UClass -> OpenApiEndpointBuilder.getEndpointInfo(uElement)
            else -> null
        }
    }

    @VisibleForTesting
    fun endpointPaths(): List<String> = buildEndpoints()?.endpointInfo?.map { it.path }.orEmpty()
}
