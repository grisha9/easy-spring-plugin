/*
 * Copyright (c) 2024 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.providers

import com.explyt.spring.web.SpringWebBundle
import com.explyt.spring.web.SpringWebClasses
import com.explyt.spring.web.action.openapi.HttpExchangeEndpointSwaggerAction
import com.explyt.spring.web.editor.openapi.OpenApiUtils
import com.explyt.util.ExplytPsiUtil.isMetaAnnotatedBy
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.icons.AllIcons
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.getUParentForIdentifier

class HttpExchangeEndpointActionsLineMarkerProvider : RunLineMarkerContributor() {

    override fun getInfo(psiElement: PsiElement): Info? {
        if (!OpenApiUtils.isPreviewEditorAvailable()) return null
        val uMethod = getUParentForIdentifier(psiElement) as? UMethod ?: return null
        if (!uMethod.javaPsi.isMetaAnnotatedBy(SpringWebClasses.HTTP_EXCHANGE)) return null
        val sourcePsi = uMethod.sourcePsi ?: return null

        return Info(
            AllIcons.RunConfigurations.TestState.Run,
            arrayOf(HttpExchangeEndpointSwaggerAction(SmartPointerManager.createPointer(sourcePsi))),
            { SpringWebBundle.message("explyt.web.run.linemarker.swagger.title") }
        )
    }
}
