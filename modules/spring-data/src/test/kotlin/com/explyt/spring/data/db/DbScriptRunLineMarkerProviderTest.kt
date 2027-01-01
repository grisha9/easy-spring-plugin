/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.explyt.spring.data.db.providers.DbScriptRunLineMarkerProvider
import com.explyt.spring.test.ExplytKotlinLightTestCase
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtProperty

private const val TQ = "\"\"\""

class DbScriptRunLineMarkerProviderTest : ExplytKotlinLightTestCase() {

    fun testStringLiteral() = doTest("""val sql = "select 1"""", "select 1")

    fun testTrimIndent() = doTest(
        "val sql = $TQ\n    select * \n    from users\n    where id>-1\n    order by id desc$TQ.trimIndent()",
        "select * \nfrom users\nwhere id>-1\norder by id desc"
    )

    fun testTrimMargin() = doTest(
        "val sql = $TQ\n    |select *\n    |from users$TQ.trimMargin()",
        "select *\nfrom users"
    )

    fun testConcatenation() = doTest(
        """val sql = "select * " + ("from users " + "where id = ") + 1""",
        "select * from users where id = 1"
    )

    fun testTemplateWithReference() = doTest(
        "val table = \"users\"\nval sql = \"select * from \$table where id = \${1}\"",
        "select * from users where id = 1"
    )

    fun testNotString() = doTest("val sql = 1", null, hasMarker = false)

    fun testRuntimeValue() = doTest("val sql = \"select \" + System.nanoTime()", null)

    fun testCyclicReference() = doTest("val other: String = sql + \"a\"\nval sql: String = other + \"b\"", null)

    private fun doTest(script: String, expectedSql: String?, hasMarker: Boolean = true) {
        val file = myFixture.addFileToProject(".easy-spring/db/scripts/${getTestName(true)}.kts", script)
        val property = PsiTreeUtil.findChildrenOfType(file, KtProperty::class.java).single { it.name == "sql" }

        assertEquals(expectedSql, DbScriptSqlEvaluator.evaluateString(property.initializer!!))
        val info = DbScriptRunLineMarkerProvider().getInfo(property.nameIdentifier!!)
        assertEquals(hasMarker, info != null)
    }
}
