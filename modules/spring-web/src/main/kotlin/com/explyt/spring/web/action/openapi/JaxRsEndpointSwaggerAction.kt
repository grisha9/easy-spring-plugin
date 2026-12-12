/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.action.openapi

import com.explyt.spring.web.SpringWebBundle
import com.explyt.spring.web.WebEeClasses
import com.explyt.spring.web.editor.openapi.OpenApiUtils.getServerFromPath
import com.explyt.spring.web.editor.openapi.OpenApiUtils.isAbsolutePath
import com.explyt.spring.web.openapi.OpenApiEndpointBuilder.EndpointWithServer
import com.explyt.spring.web.openapi.generator.OpenApiSpecificationGenerator
import com.explyt.spring.web.providers.JaxRsRunLineMarkerProvider
import com.explyt.spring.web.service.SpringWebEndpointsSearcher
import com.explyt.spring.web.util.OpenApiFileUtil
import com.explyt.spring.web.util.OpenApiFileUtil.Companion.DEFAULT_SERVER
import com.explyt.spring.web.util.SpringWebUtil
import com.explyt.spring.web.util.SpringWebUtil.simplifyUrl
import com.explyt.util.ExplytPsiUtil.isMetaAnnotatedBy
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPsiElementPointer
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.getContainingUClass
import org.jetbrains.uast.toUElement

/**
 * Opens JAX-RS endpoints in Swagger UI. The endpoint model is built lazily, on click, from the element
 * referenced by [elementPointer]: a resource method opens that single endpoint, a resource class opens all of its endpoints.
 */
class JaxRsEndpointSwaggerAction(
    private val elementPointer: SmartPsiElementPointer<PsiElement>
) : AnAction({ SpringWebBundle.message("explyt.web.run.linemarker.swagger.title") }, AllIcons.RunConfigurations.TestState.Run) {

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        OpenApiFileUtil.INSTANCE.createAndShowAsync(project, TextEditorWithPreview.Layout.SHOW_PREVIEW) {
            buildEndpoints()?.let { OpenApiSpecificationGenerator().addEndpoints(it).buildText() }
        }
    }

    private fun buildEndpoints(): EndpointWithServer? {
        return when (val uElement = elementPointer.element.toUElement()) {
            is UMethod -> getEndpointInfo(uElement)
            is UClass -> getEndpointInfo(uElement)
            else -> null
        }
    }

    private fun getEndpointInfo(uMethod: UMethod): EndpointWithServer? {
        val psiMethod = uMethod.javaPsi
        val module = ModuleUtilCore.findModuleForPsiElement(psiMethod) ?: return null
        val fullPath = SpringWebUtil.getJaxRsPaths(psiMethod, module).asSequence()
            .map { if (isAbsolutePath(it)) it else getFullPath(it, module, uMethod) }
            .firstOrNull() ?: return null

        val serverPart = getServerFromPath(fullPath) ?: return null
        val server = if (serverPart.startsWith('/')) serverPart.substring(1) else serverPart
        val apiPart = if (serverPart.length == fullPath.length) "/" else fullPath.substring(serverPart.length)
        val endpointInfo = JaxRsRunLineMarkerProvider
            .getEndpointInfo(apiPart, uMethod, module) ?: return null

        return EndpointWithServer(listOf(endpointInfo), listOf(server))
    }

    private fun getEndpointInfo(uClass: UClass): EndpointWithServer? {
        val psiClass = uClass.javaPsi
        val module = ModuleUtilCore.findModuleForPsiElement(psiClass) ?: return null

        val servers = SpringWebUtil.getJaxRsPaths(psiClass, module).filter { isAbsolutePath(it) }
        val endpointInfos = uClass.methods
            .mapNotNull { JaxRsRunLineMarkerProvider.getEndpointInfo(it) }

        return EndpointWithServer(endpointInfos, servers)
    }

    private fun getFullPath(path: String, module: Module, uMethod: UMethod): String {
        val applicationPath = SpringWebEndpointsSearcher.getInstance(module.project).getJaxRsApplicationPath(module)
        val prefix = getClassPrefix(uMethod.getContainingUClass()?.javaPsi, module) ?: ""
        if (isAbsolutePath(prefix)) return simplifyUrl("$prefix/$path")
        val simplifyUrl = simplifyUrl("$applicationPath/$prefix/$path")
        val fullPath = if (simplifyUrl.startsWith('/')) simplifyUrl.substring(1) else simplifyUrl
        return "$DEFAULT_SERVER/$fullPath"
    }

    private fun getClassPrefix(javaPsiClass: PsiClass?, module: Module): String? {
        val pathTargetClass = WebEeClasses.JAX_RS_PATH.getTargetClass(module)
        return if (javaPsiClass != null && javaPsiClass.isMetaAnnotatedBy(pathTargetClass)) {
            SpringWebUtil.getJaxRsPaths(javaPsiClass, module).firstOrNull()
        } else null
    }

    @VisibleForTesting
    fun endpointPaths(): List<String> = buildEndpoints()?.endpointInfo?.map { it.path }.orEmpty()
}
