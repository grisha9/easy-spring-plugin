/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.action.openapi

import com.explyt.spring.web.SpringWebBundle
import com.explyt.spring.web.editor.openapi.OpenApiUtils.getServerFromPath
import com.explyt.spring.web.editor.openapi.OpenApiUtils.isAbsolutePath
import com.explyt.spring.web.inspections.quickfix.AddEndpointToOpenApiIntention.EndpointInfo
import com.explyt.spring.web.openapi.OpenApiEndpointBuilder.EndpointWithServer
import com.explyt.spring.web.openapi.generator.OpenApiSpecificationGenerator
import com.explyt.spring.web.util.OpenApiFileUtil
import com.explyt.spring.web.util.SpringWebUtil
import com.explyt.spring.web.util.SpringWebUtil.collectRetrofitArgumentInfos
import com.explyt.spring.web.util.SpringWebUtil.getRetrofitHttpMethod
import com.explyt.util.ExplytUastUtil.getCommentText
import com.explyt.util.lowercaseFirstChar
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPsiElementPointer
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.toUElement

/**
 * Opens a Retrofit endpoint in Swagger UI. The endpoint model is built lazily, on click,
 * from the method referenced by [elementPointer].
 */
class RetrofitEndpointSwaggerAction(
    private val elementPointer: SmartPsiElementPointer<PsiElement>
) : AnAction({ SpringWebBundle.message("explyt.web.run.linemarker.swagger.title") }, AllIcons.RunConfigurations.TestState.Run) {

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        OpenApiFileUtil.INSTANCE.createAndShowAsync(project, TextEditorWithPreview.Layout.SHOW_PREVIEW) {
            buildEndpoints()?.let { OpenApiSpecificationGenerator().addEndpoints(it).buildText() }
        }
    }

    private fun buildEndpoints(): EndpointWithServer? {
        val uMethod = elementPointer.element.toUElement() as? UMethod ?: return null
        val psiMethod = uMethod.javaPsi
        val module = ModuleUtilCore.findModuleForPsiElement(psiMethod) ?: return null

        val (path, requestMethod) = getRetrofitHttpMethod(psiMethod, module) ?: return null
        val className = psiMethod.containingClass?.name ?: return null

        val servers: List<String>
        val apiPath: String
        if (isAbsolutePath(path)) {
            val serverPart = getServerFromPath(path) ?: return null
            servers = listOf(if (serverPart.startsWith('/')) serverPart.substring(1) else serverPart)
            apiPath = if (serverPart.length == path.length) "/" else path.substring(serverPart.length)
        } else {
            servers = emptyList()
            apiPath = "/$path"
        }

        val description = uMethod.comments.firstOrNull()?.getCommentText() ?: ""
        val returnTypeFqn = SpringWebUtil.getTypeFqn(uMethod.returnType, psiMethod.language)
        val argumentInfos = collectRetrofitArgumentInfos(psiMethod, module)

        val endpointInfo = EndpointInfo(
            SpringWebUtil.simplifyUrl(SpringWebUtil.removeParams(apiPath)),
            listOf(requestMethod),
            psiMethod,
            uMethod.name,
            className.lowercaseFirstChar(),
            description,
            returnTypeFqn,
            argumentInfos.pathParameters,
            argumentInfos.queryParameters,
            null,
            argumentInfos.headerParameters
        )
        return EndpointWithServer(listOf(endpointInfo), servers)
    }

    @VisibleForTesting
    fun endpointPaths(): List<String> = buildEndpoints()?.endpointInfo?.map { it.path }.orEmpty()
}
