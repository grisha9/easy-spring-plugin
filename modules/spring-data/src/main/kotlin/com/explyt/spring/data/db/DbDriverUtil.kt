/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiModifier
import com.intellij.psi.search.ProjectScope
import com.intellij.psi.search.searches.ClassInheritorsSearch
import com.intellij.util.Processor
import com.intellij.util.Query

/** Searches for `java.sql.Driver` implementations in project libraries. Requires a read action and smart mode. */
object DbDriverUtil {
    private const val JDBC_DRIVER_CLASS = "java.sql.Driver"

    fun findDriverClasses(project: Project): List<String> {
        val inheritors = searchDriverInheritors(project) ?: return emptyList()
        return inheritors.asSequence()
            .filter { isDriverImplementation(it) }
            .mapNotNull { it.qualifiedName }
            .toList()
    }

    /** Unlike [findDriverClasses], stops at the first implementation found. */
    fun hasDriver(project: Project): Boolean {
        val inheritors = searchDriverInheritors(project) ?: return false
        // forEach returns false if the processor has stopped the search
        return !inheritors.forEach(Processor { !isDriverImplementation(it) })
    }

    private fun searchDriverInheritors(project: Project): Query<PsiClass>? {
        val driverClass = JavaPsiFacade.getInstance(project)
            .findClass(JDBC_DRIVER_CLASS, ProjectScope.getAllScope(project)) ?: return null
        return ClassInheritorsSearch.search(driverClass, ProjectScope.getLibrariesScope(project), true)
    }

    private fun isDriverImplementation(psiClass: PsiClass): Boolean =
        !psiClass.isInterface
                && !psiClass.hasModifierProperty(PsiModifier.ABSTRACT)
                && psiClass.qualifiedName != null
}
