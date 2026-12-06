/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.openapi

import com.explyt.spring.core.service.MetaAnnotationsHolder
import com.explyt.spring.web.SpringWebClasses
import com.explyt.spring.web.SpringWebClasses.REQUEST_MAPPING
import com.explyt.spring.web.editor.openapi.OpenApiUtils.getServerFromPath
import com.explyt.spring.web.editor.openapi.OpenApiUtils.isAbsolutePath
import com.explyt.spring.web.inspections.quickfix.AddEndpointToOpenApiIntention.EndpointInfo
import com.explyt.spring.web.util.MappingPathPlaceholders
import com.explyt.spring.web.util.SpringWebUtil.collectPathVariables
import com.explyt.spring.web.util.SpringWebUtil.collectRequestHeaders
import com.explyt.spring.web.util.SpringWebUtil.collectRequestParameters
import com.explyt.spring.web.util.SpringWebUtil.getRequestBodyInfo
import com.explyt.spring.web.util.SpringWebUtil.getTypeFqn
import com.explyt.spring.web.util.SpringWebUtil.removeParams
import com.explyt.spring.web.util.SpringWebUtil.simplifyUrl
import com.explyt.util.ExplytPsiUtil.isMetaAnnotatedBy
import com.explyt.util.ExplytUastUtil.getCommentText
import com.explyt.util.lowercaseFirstChar
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.progress.ProgressManager
import org.jetbrains.uast.*

object OpenApiEndpointBuilder {

    fun getEndpointInfo(uClass: UClass): EndpointWithServer? {
        return getEndpointInfo(uClass, uClass.methods.toList())
    }

    fun getSingleEndpointInfo(uMethod: UMethod): EndpointWithServer? {
        val psiMethod = uMethod.javaPsi
        val module = ModuleUtilCore.findModuleForPsiElement(psiMethod) ?: return null
        val requestMappingMah = MetaAnnotationsHolder.of(module, REQUEST_MAPPING)
        val methodPath = getMethodPath(requestMappingMah, uMethod)
        if (isAbsolutePath(methodPath)) {
            return getEndpointInfoAbsoluteMethod(uMethod, requestMappingMah, methodPath)
        }
        val uClass = uMethod.getContainingUClass() ?: return null
        return getEndpointInfo(uClass, listOf(uMethod))
    }

    fun getEndpointInfoAbsoluteMethod(
        uMethod: UMethod, requestMappingMah: MetaAnnotationsHolder, absoluteMethodPath: String
    ): EndpointWithServer? {
        val serverPart = getServerFromPath(absoluteMethodPath) ?: return null
        val server = if (serverPart.startsWith('/')) serverPart.substring(1) else serverPart
        val apiPath = if (serverPart.length == absoluteMethodPath.length) "/"
        else absoluteMethodPath.substring(serverPart.length)

        val produces = requestMappingMah.getAnnotationValues(uMethod, setOf("produces"))
            .mapNotNull { it.evaluateString() }
        val consumes = requestMappingMah.getAnnotationValues(uMethod, setOf("consumes"))
            .mapNotNull { it.evaluateString() }

        val endpointPath = simplifyUrl(removeParams(apiPath))

        val requestMethods = getRequestMethods(requestMappingMah, uMethod)

        val description = uMethod.comments.firstOrNull()?.getCommentText() ?: ""
        val returnType = uMethod.returnType
        val psiMethod = uMethod.javaPsi
        val returnTypeFqn = getTypeFqn(returnType, psiMethod.language)

        val endpointInfo = EndpointInfo(
            endpointPath,
            requestMethods,
            psiMethod,
            uMethod.name,
            "default",
            description,
            returnTypeFqn,
            collectPathVariables(psiMethod),
            collectRequestParameters(psiMethod),
            getRequestBodyInfo(psiMethod),
            collectRequestHeaders(psiMethod),
            produces,
            consumes
        )
        return EndpointWithServer(listOf(endpointInfo), listOf(server))
    }

    fun getEndpointInfo(uClass: UClass, uMethods: List<UMethod>): EndpointWithServer? {
        val psiClass = uClass.javaPsi
        val module = ModuleUtilCore.findModuleForPsiElement(psiClass) ?: return null

        val isController = psiClass.isMetaAnnotatedBy(SpringWebClasses.CONTROLLER)
        val isFeignClient = psiClass.isMetaAnnotatedBy(SpringWebClasses.FEIGN_CLIENT)
        if (!isController && !isFeignClient) return null

        val prefixes = if (psiClass.isMetaAnnotatedBy(REQUEST_MAPPING)) {
            val requestMappingMah = MetaAnnotationsHolder.of(module, REQUEST_MAPPING)
            requestMappingMah.getAnnotationValues(uClass, setOf("path", "value"))
                .mapNotNull { it.evaluateString() }
        } else {
            emptyList()
        }

        val servers = getServers(prefixes, isFeignClient, module, uClass)
        val prefix = prefixes.firstOrNull { !isAbsolutePath(it) } ?: ""
        val endpointInfos = uMethods.mapNotNull { getEndpointInfo(it, prefix) }
        return EndpointWithServer(endpointInfos, servers)
    }

    fun getEndpointInfo(uMethod: UMethod, prefix: String = ""): EndpointInfo? {
        ProgressManager.checkCanceled()

        val psiMethod = uMethod.javaPsi

        val module = ModuleUtilCore.findModuleForPsiElement(psiMethod) ?: return null

        if (!psiMethod.isMetaAnnotatedBy(REQUEST_MAPPING)) return null
        val psiClass = psiMethod.containingClass ?: return null
        val controllerName = psiClass.name ?: return null

        val requestMappingMah = MetaAnnotationsHolder.of(module, REQUEST_MAPPING)
        val path = requestMappingMah.getAnnotationValues(uMethod, setOf("path", "value"))
            .firstNotNullOfOrNull { it.evaluateString() } ?: ""
        if (isAbsolutePath(path)) return null
        val produces = requestMappingMah.getAnnotationValues(uMethod, setOf("produces"))
            .mapNotNull { it.evaluateString() }
        val consumes = requestMappingMah.getAnnotationValues(uMethod, setOf("consumes"))
            .mapNotNull { it.evaluateString() }

        val fullPath = simplifyUrl(MappingPathPlaceholders.resolve(module, "$prefix/${removeParams(path)}"))

        val requestMethods = getRequestMethods(requestMappingMah, uMethod)

        val description = uMethod.comments.firstOrNull()?.getCommentText() ?: ""
        val returnType = uMethod.returnType
        val returnTypeFqn = getTypeFqn(returnType, psiMethod.language)

        return EndpointInfo(
            fullPath,
            requestMethods,
            psiMethod,
            uMethod.name,
            controllerName.replace("controller", "", true).lowercaseFirstChar(),
            description,
            returnTypeFqn,
            collectPathVariables(psiMethod),
            collectRequestParameters(psiMethod),
            getRequestBodyInfo(psiMethod),
            collectRequestHeaders(psiMethod),
            produces,
            consumes
        )
    }

    private fun getServers(
        prefixes: List<String>,
        isFeignClient: Boolean,
        module: Module,
        uClass: UClass
    ): List<String> {
        val requestMappingServers = prefixes.filter { isAbsolutePath(it) }
        val feignClientServers = if (isFeignClient) {
            val feignClientMah = MetaAnnotationsHolder.of(module, SpringWebClasses.FEIGN_CLIENT)
            feignClientMah.getAnnotationValues(uClass, setOf("url")).mapNotNull { it.evaluateString() }
        } else {
            return requestMappingServers
        }
        return requestMappingServers + feignClientServers
    }


    private fun getMethodPath(requestMappingMah: MetaAnnotationsHolder, uMethod: UMethod): String {
        return requestMappingMah.getAnnotationValues(uMethod, setOf("path", "value"))
            .firstNotNullOfOrNull { it.evaluateString() } ?: ""
    }

    /**
     * Handles both qualified (`RequestMethod.GET`) and statically imported (`GET`) enum references.
     */
    private fun getRequestMethods(requestMappingMah: MetaAnnotationsHolder, uMethod: UMethod): List<String> {
        return requestMappingMah.getAnnotationValues(uMethod, setOf("method"))
            .mapNotNull {
                (it as? UReferenceExpression)?.resolvedName ?: it.sourcePsi?.text?.substringAfterLast('.')
            }
    }

    data class EndpointWithServer(val endpointInfo: List<EndpointInfo>, val server: List<String>)
}