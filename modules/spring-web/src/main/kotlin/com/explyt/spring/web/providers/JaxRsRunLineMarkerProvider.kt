/*
 * Copyright (c) 2024 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.providers

import com.explyt.spring.core.SpringIcons
import com.explyt.spring.core.util.SpringCoreUtil.isMapWithStringKey
import com.explyt.spring.web.SpringWebBundle
import com.explyt.spring.web.WebEeClasses
import com.explyt.spring.web.action.openapi.JaxRsEndpointSwaggerAction
import com.explyt.spring.web.editor.openapi.OpenApiUtils
import com.explyt.spring.web.inspections.quickfix.AddEndpointToOpenApiIntention.EndpointInfo
import com.explyt.spring.web.service.SpringWebEndpointsSearcher
import com.explyt.spring.web.util.SpringWebUtil
import com.explyt.spring.web.util.SpringWebUtil.PathArgumentInfo
import com.explyt.spring.web.util.SpringWebUtil.collectJaxRsArgumentInfos
import com.explyt.spring.web.util.SpringWebUtil.getJaxRsConsumes
import com.explyt.spring.web.util.SpringWebUtil.getJaxRsHttpMethods
import com.explyt.spring.web.util.SpringWebUtil.getJaxRsProduces
import com.explyt.spring.web.util.SpringWebUtil.getTypeFqn
import com.explyt.util.ExplytPsiUtil.isMetaAnnotatedBy
import com.explyt.util.ExplytPsiUtil.isOptional
import com.explyt.util.ExplytUastUtil.getCommentText
import com.explyt.util.lowercaseFirstChar
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.SmartPointerManager
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.getUParentForIdentifier

class JaxRsRunLineMarkerProvider : RunLineMarkerContributor() {

    override fun getInfo(psiElement: PsiElement): Info? {
        if (!OpenApiUtils.isPreviewEditorAvailable()) return null
        val uParent = getUParentForIdentifier(psiElement) ?: return null

        val isTarget = when (uParent) {
            is UMethod -> {
                val psiMethod = uParent.javaPsi
                psiMethod.isMetaAnnotatedBy(WebEeClasses.JAX_RS_PATH.allFqns)
                        || psiMethod.isMetaAnnotatedBy(WebEeClasses.JAX_RS_HTTP_METHOD.allFqns)
            }

            is UClass -> uParent.javaPsi.isMetaAnnotatedBy(WebEeClasses.JAX_RS_PATH.allFqns)
            else -> false
        }
        if (!isTarget) return null
        val sourcePsi = uParent.sourcePsi ?: return null

        return Info(
            AllIcons.RunConfigurations.TestState.Run,
            arrayOf(JaxRsEndpointSwaggerAction(SmartPointerManager.createPointer(sourcePsi))),
            { SpringWebBundle.message("explyt.web.run.linemarker.swagger.title") }
        )
    }

    companion object {
        const val VALUE = "value"

        fun getEndpointInfo(uMethod: UMethod): EndpointInfo? {
            ProgressManager.checkCanceled()

            val psiMethod = uMethod.javaPsi

            val module = ModuleUtilCore.findModuleForPsiElement(uMethod.javaPsi) ?: return null

            val httpMethodTargetClass = WebEeClasses.JAX_RS_HTTP_METHOD.getTargetClass(module)
            if (!psiMethod.isMetaAnnotatedBy(httpMethodTargetClass)) return null
            val psiClass = psiMethod.containingClass ?: return null

            val path = SpringWebUtil.getJaxRsPaths(psiMethod, module).asSequence()
                .filter { !OpenApiUtils.isAbsolutePath(it) }
                .firstOrNull() ?: return null

            val pathTargetClass = WebEeClasses.JAX_RS_PATH.getTargetClass(module)
            val applicationPath = SpringWebEndpointsSearcher.getInstance(module.project).getJaxRsApplicationPath(module)
            val prefix = if (psiClass.isMetaAnnotatedBy(pathTargetClass)) {
                SpringWebUtil.getJaxRsPaths(psiClass, module)
                    .firstOrNull() ?: ""
            } else {
                ""
            }
            if (OpenApiUtils.isAbsolutePath(prefix)) return null

            val fullPath = SpringWebUtil.simplifyUrl("$applicationPath/$prefix/$path")

            return getEndpointInfo(fullPath, uMethod, module)
        }

        fun getEndpointInfo(fullPath: String, uMethod: UMethod, module: Module): EndpointInfo? {
            val psiMethod = uMethod.javaPsi
            val requestMethods = getJaxRsHttpMethods(psiMethod, module)
            if (requestMethods.isEmpty()) return null
            val className = psiMethod.containingClass?.name ?: return null

            val description = uMethod.comments.firstOrNull()?.getCommentText() ?: ""
            val returnType = uMethod.returnType
            val returnTypeFqn = SpringWebUtil.getTypeFqn(returnType, psiMethod.language)

            val argumentInfos = collectJaxRsArgumentInfos(psiMethod, module)
            val produces = getJaxRsProduces(psiMethod, module)
            val consumes = getJaxRsConsumes(psiMethod, module)

            return EndpointInfo(
                fullPath,
                requestMethods,
                psiMethod,
                uMethod.name,
                className.lowercaseFirstChar(),
                description,
                returnTypeFqn,
                argumentInfos.pathParameters,
                argumentInfos.queryParameters,
                getRequestBodyInfo(psiMethod, requestMethods),
                argumentInfos.headerParameters,
                produces,
                consumes
            )
        }

        private fun getLineMarkerFor(endpointInfo: EndpointInfo, psiElement: PsiElement): LineMarkerInfo<PsiElement?> {
            return LineMarkerInfo(
                psiElement,
                psiElement.textRange,
                SpringIcons.ReadAccess,
                { SpringWebBundle.message("explyt.spring.web.gutter.endpoint.actions.tooltip") },
                EndpointIconGutterHandler(endpointInfo),
                GutterIconRenderer.Alignment.RIGHT,
                { SpringWebBundle.message("explyt.spring.web.gutter.endpoint.actions.icon.accessible") }
            )
        }



        fun getRequestBodyInfo(psiMethod: PsiMethod, requestMethods: List<String>): PathArgumentInfo? {
            if (requestMethods.size == 1 && requestMethods[0].lowercase() == "get") return null
            val bodyParams = psiMethod.parameterList.parameters.filter { it.annotations.isEmpty() }

            for (param in bodyParams) {
                val paramType = param.type
                val isMap = paramType.isMapWithStringKey()
                val isOptional = !isMap && paramType.isOptional
                val typeFqn = getTypeFqn(paramType, psiMethod.language)

                return PathArgumentInfo(
                    param.name,
                    param,
                    !isOptional,
                    isMap,
                    typeFqn
                )
            }
            return null
        }
    }

}