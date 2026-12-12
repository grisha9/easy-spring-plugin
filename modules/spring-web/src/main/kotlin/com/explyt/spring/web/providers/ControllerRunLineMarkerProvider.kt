/*
 * Copyright (c) 2024 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.providers

import com.explyt.spring.web.SpringWebBundle
import com.explyt.spring.web.SpringWebClasses
import com.explyt.spring.web.action.openapi.SpringEndpointSwaggerAction
import com.explyt.spring.web.editor.openapi.OpenApiUtils
import com.explyt.spring.web.util.SpringWebUtil
import com.explyt.util.ExplytPsiUtil.isMetaAnnotatedBy
import com.intellij.execution.lineMarker.RunLineMarkerContributor
import com.intellij.icons.AllIcons
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import org.jetbrains.uast.UClass
import org.jetbrains.uast.getUParentForIdentifier

class ControllerRunLineMarkerProvider : RunLineMarkerContributor() {

    override fun getInfo(psiElement: PsiElement): Info? {
        if (!OpenApiUtils.isPreviewEditorAvailable()) return null
        val uClass = getUParentForIdentifier(psiElement) as? UClass ?: return null
        if (!SpringWebUtil.isSpringWebProject(psiElement.project)) return null
        val psiClass = uClass.javaPsi
        if (!psiClass.isMetaAnnotatedBy(SpringWebClasses.CONTROLLER)
            && !psiClass.isMetaAnnotatedBy(SpringWebClasses.FEIGN_CLIENT)
        ) return null
        val sourcePsi = uClass.sourcePsi ?: return null

        return Info(
            AllIcons.RunConfigurations.TestState.Run,
            arrayOf(SpringEndpointSwaggerAction(SmartPointerManager.createPointer(sourcePsi))),
            { SpringWebBundle.message("explyt.web.run.linemarker.swagger.title") }
        )
    }
}
