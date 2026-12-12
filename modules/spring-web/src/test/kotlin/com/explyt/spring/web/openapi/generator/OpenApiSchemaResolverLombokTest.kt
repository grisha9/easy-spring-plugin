/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.openapi.generator

import com.explyt.spring.test.ExplytKotlinLightTestCase
import com.explyt.spring.test.TestLibrary
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope

/**
 * Lombok generates getters at compile time; without the Lombok IDE plugin the PSI has only private fields,
 * so the schema of a `@Data` / `@Value` / `@Getter` class has to be derived from the annotations.
 */
class OpenApiSchemaResolverLombokTest : ExplytKotlinLightTestCase() {

    override val libraries: Array<TestLibrary> = arrayOf(TestLibrary.springContext_6_0_7)

    override fun setUp() {
        super.setUp()
        for (name in listOf("Data", "Value", "Getter", "AllArgsConstructor", "NoArgsConstructor")) {
            myFixture.addFileToProject("lombok/$name.java", "package lombok; public @interface $name { AccessLevel value() default AccessLevel.PUBLIC; }")
        }
        myFixture.addFileToProject("lombok/AccessLevel.java", "package lombok; public enum AccessLevel { PUBLIC, PROTECTED, PACKAGE, PRIVATE, NONE }")
    }

    fun testDataClassFields() {
        myFixture.addFileToProject(
            "com/example/LomDto.java", """
            package com.example;

            import lombok.*;

            @Data
            @AllArgsConstructor
            @NoArgsConstructor
            public class LomDto {
                private static final String CONSTANT = "c";
                private int i;
                private String s;
                private boolean isActive;
                private transient String cache;
            }
            """.trimIndent()
        )

        assertEquals(listOf("i", "s", "active"), propertiesOf("com.example.LomDto"))
    }

    fun testValueClassFields() {
        myFixture.addFileToProject(
            "com/example/LomValue.java", """
            package com.example;

            @lombok.Value
            public class LomValue {
                long id;
                String name;
            }
            """.trimIndent()
        )

        assertEquals(listOf("id", "name"), propertiesOf("com.example.LomValue"))
    }

    fun testGetterOnClassAndField() {
        myFixture.addFileToProject(
            "com/example/LomGetter.java", """
            package com.example;

            import lombok.AccessLevel;
            import lombok.Getter;

            @Getter
            public class LomGetter {
                private String visible;
                @Getter(AccessLevel.PRIVATE) private String hidden;
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "com/example/LomFieldGetter.java", """
            package com.example;

            public class LomFieldGetter {
                @lombok.Getter private String visible;
                private String hidden;
            }
            """.trimIndent()
        )

        assertEquals(listOf("visible"), propertiesOf("com.example.LomGetter"))
        assertEquals(listOf("visible"), propertiesOf("com.example.LomFieldGetter"))
    }

    private fun propertiesOf(className: String): List<String> {
        val psiClass = JavaPsiFacade.getInstance(project).findClass(className, GlobalSearchScope.allScope(project))
            ?: error("$className is not in the fixture")
        val components = OpenApiComponents()
        OpenApiSchemaResolver(components).resolve(JavaPsiFacade.getElementFactory(project).createType(psiClass))
        val schema = components.schemas.getValue(psiClass.name!!)
        return schema.properties.keys.toList()
    }
}
