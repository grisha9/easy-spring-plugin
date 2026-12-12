/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.action.openapi

import com.explyt.spring.core.service.MetaAnnotationsHolder
import com.explyt.spring.web.SpringWebBundle
import com.explyt.spring.web.SpringWebClasses
import com.explyt.spring.web.editor.openapi.OpenApiUtils.getServerFromPath
import com.explyt.spring.web.editor.openapi.OpenApiUtils.isAbsolutePath
import com.explyt.spring.web.inspections.quickfix.AddEndpointToOpenApiIntention.EndpointInfo
import com.explyt.spring.web.openapi.OpenApiEndpointBuilder.EndpointWithServer
import com.explyt.spring.web.openapi.generator.OpenApiSpecificationGenerator
import com.explyt.spring.web.util.OpenApiFileUtil
import com.explyt.spring.web.util.SpringWebUtil
import com.explyt.util.ExplytPsiUtil
import com.explyt.util.ExplytPsiUtil.isMetaAnnotatedBy
import com.explyt.util.ExplytUastUtil.getCommentText
import com.explyt.util.lowercaseFirstChar
import com.intellij.codeInsight.AnnotationUtil
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.TextEditorWithPreview.Layout.SHOW_PREVIEW
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMember
import com.intellij.psi.SmartPsiElementPointer
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.toUElement

/**
 * Opens a Spring `@HttpExchange` endpoint in Swagger UI. The endpoint model is built lazily, on click,
 * from the method referenced by [elementPointer].
 */
class HttpExchangeEndpointSwaggerAction(
    private val elementPointer: SmartPsiElementPointer<PsiElement>
) : AnAction({ SpringWebBundle.message("explyt.web.run.linemarker.swagger.title") }, AllIcons.RunConfigurations.TestState.Run) {

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        OpenApiFileUtil.INSTANCE.createAndShowAsync(project, SHOW_PREVIEW) {
            buildEndpoints()?.let { OpenApiSpecificationGenerator().addEndpoints(it).buildText() }
        }
    }

    private fun buildEndpoints(): EndpointWithServer? {
        val uMethod = elementPointer.element.toUElement() as? UMethod ?: return null
        val psiMethod = uMethod.javaPsi
        val module = ModuleUtilCore.findModuleForPsiElement(psiMethod) ?: return null
        if (!psiMethod.isMetaAnnotatedBy(SpringWebClasses.HTTP_EXCHANGE)) return null
        val psiClass = psiMethod.containingClass ?: return null
        val className = psiClass.name ?: return null

        val httpExchangeMah = MetaAnnotationsHolder.of(module, SpringWebClasses.HTTP_EXCHANGE)
        val requestMethods = httpExchangeMah.getAnnotationMemberValues(psiMethod, setOf("method"))
            .map { ExplytPsiUtil.getUnquotedText(it) }
        if (requestMethods.isEmpty()) return null

        val methodPath = getPath(httpExchangeMah, psiMethod)
        val prefix = if (psiClass.isMetaAnnotatedBy(SpringWebClasses.HTTP_EXCHANGE)) {
            getPath(httpExchangeMah, psiClass)
        } else {
            ""
        }

        val servers: List<String>
        val apiPath: String
        if (isAbsolutePath(methodPath)) {
            val serverPart = getServerFromPath(methodPath) ?: return null
            servers = listOf(if (serverPart.startsWith('/')) serverPart.substring(1) else serverPart)
            apiPath = if (serverPart.length == methodPath.length) "/" else methodPath.substring(serverPart.length)
        } else if (isAbsolutePath(prefix)) {
            servers = listOf(prefix)
            apiPath = methodPath
        } else {
            servers = emptyList()
            apiPath = "$prefix/$methodPath"
        }

        val description = uMethod.comments.firstOrNull()?.getCommentText() ?: ""
        val returnTypeFqn = SpringWebUtil.getTypeFqn(uMethod.returnType, psiMethod.language)

        val endpointInfo = EndpointInfo(
            SpringWebUtil.simplifyUrl(apiPath),
            requestMethods,
            psiMethod,
            uMethod.name,
            className.lowercaseFirstChar(),
            description,
            returnTypeFqn,
            SpringWebUtil.collectPathVariables(psiMethod),
            SpringWebUtil.collectRequestParameters(psiMethod),
            SpringWebUtil.getRequestBodyInfo(psiMethod),
            SpringWebUtil.collectRequestHeaders(psiMethod)
        )
        return EndpointWithServer(listOf(endpointInfo), servers)
    }

    private fun getPath(httpExchangeMah: MetaAnnotationsHolder, owner: PsiMember): String {
        return httpExchangeMah.getAnnotationMemberValues(owner, setOf("path", "value")).asSequence()
            .mapNotNull { AnnotationUtil.getStringAttributeValue(it) }
            .firstOrNull() ?: ""
    }

    @VisibleForTesting
    fun endpointPaths(): List<String> = buildEndpoints()?.endpointInfo?.map { it.path }.orEmpty()
}
