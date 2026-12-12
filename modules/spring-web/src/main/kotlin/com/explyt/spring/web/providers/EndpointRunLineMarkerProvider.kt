/*
 * Copyright (c) 2024 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.providers

import com.explyt.spring.core.completion.properties.DefinedConfigurationPropertiesSearch
import com.explyt.spring.web.SpringWebBundle
import com.explyt.spring.web.SpringWebClasses
import com.explyt.spring.web.action.openapi.SpringEndpointSwaggerAction
import com.explyt.spring.web.editor.openapi.OpenApiUtils
import com.explyt.spring.web.util.OpenApiFileUtil.Companion.DEFAULT_SERVER
import com.explyt.spring.web.util.OpenApiFileUtil.Companion.DEFAULT_SERVER_HOST
import com.explyt.spring.web.util.SpringWebUtil
import com.explyt.util.ExplytPsiUtil.isMetaAnnotatedBy
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.icons.AllIcons
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.getUParentForIdentifier

class EndpointRunLineMarkerProvider : RunLineMarkerContributor() {

    override fun getInfo(psiElement: PsiElement): Info? {
        if (!OpenApiUtils.isPreviewEditorAvailable()) return null
        val uMethod = getUParentForIdentifier(psiElement) as? UMethod ?: return null
        if (!SpringWebUtil.isSpringWebProject(psiElement.project)) return null
        if (!uMethod.javaPsi.isMetaAnnotatedBy(SpringWebClasses.REQUEST_MAPPING)) return null
        val sourcePsi = uMethod.sourcePsi ?: return null

        return Info(
            AllIcons.RunConfigurations.TestState.Run,
            arrayOf(SpringEndpointSwaggerAction(SmartPointerManager.createPointer(sourcePsi))),
            { SpringWebBundle.message("explyt.web.run.linemarker.swagger.title") }
        )
    }

    companion object {
        fun applyServerPortSettings(psiElement: PsiElement): List<String> {
            return applyServerPortSettings(psiElement, DEFAULT_SERVER)
        }

        private fun applyServerPortSettings(psiElement: PsiElement, server: String): List<String> {
            if (server != DEFAULT_SERVER) return listOf(server)
            val module = ModuleUtilCore.findModuleForPsiElement(psiElement) ?: return listOf(DEFAULT_SERVER)

            val ports = (DefinedConfigurationPropertiesSearch.getInstance(psiElement.project)
                .findProperties(module, "server.port").asSequence()
                .mapNotNull { it.value } + listOf("8080"))
                .map {
                    if (it.contains("{")) {
                        it.substringAfter("{").substringBefore("}").substringAfter(":")
                    } else {
                        it
                    }
                }
                .map { DEFAULT_SERVER_HOST + it }
                .distinct()
                .toList()
                .takeIf { it.isNotEmpty() } ?: listOf(DEFAULT_SERVER)
            return ports
        }

    }
}
