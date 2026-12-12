/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.web.openapi.generator

import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.annotationsAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.booleanAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.classAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.enumAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.findAnnotation
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.hasAnnotation
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.numberAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.stringAttr
import com.explyt.spring.web.openapi.generator.OpenApiPsiUtil.stringsAttr
import com.explyt.spring.web.openapi.generator.OpenApiSchema.Companion.TYPE_BOOLEAN
import com.explyt.spring.web.openapi.generator.OpenApiSchema.Companion.TYPE_INTEGER
import com.explyt.spring.web.openapi.generator.OpenApiSchema.Companion.TYPE_NUMBER
import com.explyt.spring.web.openapi.generator.OpenApiSchema.Companion.TYPE_OBJECT
import com.explyt.spring.web.openapi.generator.OpenApiSchema.Companion.TYPE_STRING
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.*
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.PropertyUtilBase
import com.intellij.psi.util.PsiUtil
import com.intellij.psi.util.TypeConversionUtil
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor

/**
 * Converts [PsiType]s (Java and Kotlin light types) into JSON schemas, registering every reachable user type
 * as a component schema in [components].
 *
 * Works recursively on the PSI type tree (generics are substituted through [PsiSubstitutor]), so nested
 * generics, maps, arrays, wrappers (`Optional`, `ResponseEntity`, `Mono`, …), enums, Jackson polymorphism
 * and bean-validation constraints are all supported. Cycles terminate because a component is registered
 * before its properties are resolved.
 *
 * Requires a read action.
 */
class OpenApiSchemaResolver(
    private val components: OpenApiComponents,
    private val options: OpenApiGeneratorOptions = OpenApiGeneratorOptions(),
) {
    /** Normalized type key -> component name. */
    private val componentByKey = HashMap<String, String>()

    /** Component name -> normalized type key (to detect simple-name collisions). */
    private val keyByComponent = HashMap<String, String>()

    private val polymorphicInfoCache = HashMap<PsiClass, PolymorphicInfo?>()

    data class ResolvedProperty(val name: String, val schema: OpenApiSchema, val required: Boolean)

    /** @return schema of [type], or `null` when the type carries no content (`void`, `Void`, `Unit`). */
    fun resolve(type: PsiType?): OpenApiSchema? {
        ProgressManager.checkCanceled()
        return when (type) {
            null -> null
            is PsiPrimitiveType -> primitiveSchema(type)
            is PsiArrayType -> arraySchema(type)
            is PsiCapturedWildcardType -> resolve(type.wildcard)
            is PsiWildcardType -> if (type.isSuper) OpenApiSchema() else resolve(type.bound) ?: OpenApiSchema()
            is PsiIntersectionType -> resolve(type.conjuncts.firstOrNull())
            is PsiDisjunctionType -> resolve(type.leastUpperBound)
            is PsiClassType -> classSchema(type)
            else -> OpenApiSchema()
        }
    }

    fun resolveOrAny(type: PsiType?): OpenApiSchema = resolve(type) ?: OpenApiSchema()

    /** Bean properties of [type]; used to expand `@ModelAttribute` / query objects into query parameters. */
    fun properties(type: PsiType?): List<ResolvedProperty> {
        val classType = type as? PsiClassType ?: return emptyList()
        val result = classType.resolveGenerics()
        val psiClass = result.element ?: return emptyList()
        if (psiClass is PsiTypeParameter || psiClass.isEnum || isOpaque(psiClass)) return emptyList()
        return collectProperties(psiClass, result.substitutor) { false }
    }

    fun isBinary(schema: OpenApiSchema): Boolean =
        (schema.isString && schema.format == FORMAT_BINARY) || (schema.isArray && schema.items?.let { isBinary(it) } == true)

    /**
     * Whether [type] is bound by Spring from a single request value (or several values of the same kind):
     * primitives, boxed/well-known scalar types, enums, and arrays/collections/`Optional`s of them.
     * Does not register any component.
     */
    fun isSimpleValue(type: PsiType?): Boolean = when (type) {
        is PsiPrimitiveType -> type != PsiTypes.voidType()
        is PsiArrayType -> isSimpleValue(type.componentType)
        is PsiWildcardType -> isSimpleValue(type.bound)
        is PsiClassType -> {
            val psiClass = type.resolve()
            when {
                psiClass == null -> false
                psiClass.isEnum -> true
                psiClass.qualifiedName in SIMPLE_TYPES -> true
                psiClass.qualifiedName == "java.util.Optional" -> isSimpleValue(typeArgument(type, "java.util.Optional", 0))
                InheritanceUtil.isInheritor(psiClass, CommonClassNames.JAVA_LANG_ITERABLE) ->
                    isSimpleValue(typeArgument(type, CommonClassNames.JAVA_LANG_ITERABLE, 0))

                else -> false
            }
        }

        else -> false
    }

    fun isBinaryType(type: PsiType?): Boolean {
        val psiClass = when (type) {
            is PsiClassType -> type.resolve()
            is PsiArrayType -> return type.componentType != PsiTypes.byteType() && isBinaryType(type.componentType)
            else -> null
        } ?: return false
        if (BINARY_TYPES.any { InheritanceUtil.isInheritor(psiClass, it) }) return true
        if (InheritanceUtil.isInheritor(psiClass, CommonClassNames.JAVA_LANG_ITERABLE)) {
            return isBinaryType(typeArgument(type as PsiClassType, CommonClassNames.JAVA_LANG_ITERABLE, 0))
        }
        return false
    }

    // ------------------------------------------------------------------ type dispatch

    private fun primitiveSchema(type: PsiPrimitiveType): OpenApiSchema? = when (type) {
        PsiTypes.voidType() -> null
        PsiTypes.booleanType() -> OpenApiSchema.of(TYPE_BOOLEAN)
        PsiTypes.charType() -> OpenApiSchema.of(TYPE_STRING)
        PsiTypes.byteType(), PsiTypes.shortType(), PsiTypes.intType() -> OpenApiSchema.of(TYPE_INTEGER, "int32")
        PsiTypes.longType() -> OpenApiSchema.of(TYPE_INTEGER, "int64")
        PsiTypes.floatType() -> OpenApiSchema.of(TYPE_NUMBER, "float")
        PsiTypes.doubleType() -> OpenApiSchema.of(TYPE_NUMBER, "double")
        else -> OpenApiSchema()
    }

    private fun arraySchema(type: PsiArrayType): OpenApiSchema {
        val component = type.componentType
        if (component == PsiTypes.byteType()) return OpenApiSchema.of(TYPE_STRING, "byte")
        return OpenApiSchema.arrayOf(resolveOrAny(component))
    }

    private fun classSchema(type: PsiClassType): OpenApiSchema? {
        val resolveResult = type.resolveGenerics()
        val psiClass = resolveResult.element ?: return OpenApiSchema()

        if (psiClass is PsiTypeParameter) {
            val bound = psiClass.extendsListTypes.firstOrNull() ?: return OpenApiSchema()
            return resolve(bound) ?: OpenApiSchema()
        }

        val qualifiedName = psiClass.qualifiedName
        if (qualifiedName != null) {
            if (qualifiedName in VOID_TYPES) return null
            SIMPLE_TYPES[qualifiedName]?.let { (schemaType, format) -> return OpenApiSchema.of(schemaType, format) }
            if (qualifiedName in ANY_TYPES) return OpenApiSchema()
        }
        if (BINARY_TYPES.any { InheritanceUtil.isInheritor(psiClass, it) }) {
            return OpenApiSchema.of(TYPE_STRING, FORMAT_BINARY)
        }

        wrapperFqn(psiClass)?.let { wrapper ->
            return resolve(typeArgument(type, wrapper, 0))
        }
        STREAM_TYPES.firstOrNull { InheritanceUtil.isInheritor(psiClass, it) }?.let { stream ->
            return OpenApiSchema.arrayOf(resolveOrAny(typeArgument(type, stream, 0)))
        }

        jsonValueType(psiClass, resolveResult.substitutor)?.let { return resolveOrAny(it) }

        if (psiClass.isEnum) return enumSchema(psiClass)

        if (InheritanceUtil.isInheritor(psiClass, SLICE)) return pageSchema(type, psiClass)

        if (InheritanceUtil.isInheritor(psiClass, CommonClassNames.JAVA_UTIL_MAP)) {
            return OpenApiSchema.of(TYPE_OBJECT).apply {
                additionalProperties = resolveOrAny(typeArgument(type, CommonClassNames.JAVA_UTIL_MAP, 1))
            }
        }
        if (InheritanceUtil.isInheritor(psiClass, CommonClassNames.JAVA_LANG_ITERABLE)) {
            return OpenApiSchema.arrayOf(resolveOrAny(typeArgument(type, CommonClassNames.JAVA_LANG_ITERABLE, 0)))
                .apply { if (InheritanceUtil.isInheritor(psiClass, CommonClassNames.JAVA_UTIL_SET)) uniqueItems = true }
        }

        if (isOpaque(psiClass)) return OpenApiSchema.of(TYPE_OBJECT)

        return componentRef(type) { target -> buildObjectSchema(target, psiClass, resolveResult.substitutor) }
    }

    private fun enumSchema(psiClass: PsiClass): OpenApiSchema {
        val schema = OpenApiSchema.of(TYPE_STRING)
        for (constant in psiClass.fields.filterIsInstance<PsiEnumConstant>()) {
            if (constant.hasAnnotation(OpenApiPsiUtil.JSON_IGNORE)) continue
            schema.enumValues += constant.findAnnotation(OpenApiPsiUtil.JSON_PROPERTY)?.stringAttr("value")
                ?.takeIf { it.isNotEmpty() }
                ?: constant.name
        }
        return schema
    }

    /** Spring Data `Page` / `Slice` as serialized by Jackson (`PageImpl`). */
    private fun pageSchema(type: PsiClassType, psiClass: PsiClass): OpenApiSchema {
        val elementType = typeArgument(type, SLICE, 0)
        val isPage = InheritanceUtil.isInheritor(psiClass, PAGE)
        val prefix = if (isPage) "Page" else "Slice"
        val key = "$prefix<${elementType?.let { typeKey(it) } ?: "?"}>"
        val simpleName = prefix + (elementType?.let { simpleTypeName(it) } ?: "")
        val qualifiedName = prefix + "_" + (elementType?.let { qualifiedTypeName(it) } ?: "")
        return registerComponent(key, simpleName, qualifiedName) { target ->
            target.type = TYPE_OBJECT
            target.properties["content"] = OpenApiSchema.arrayOf(resolveOrAny(elementType))
            if (isPage) {
                target.properties["totalElements"] = OpenApiSchema.of(TYPE_INTEGER, "int64")
                target.properties["totalPages"] = OpenApiSchema.of(TYPE_INTEGER, "int32")
            }
            target.properties["size"] = OpenApiSchema.of(TYPE_INTEGER, "int32")
            target.properties["number"] = OpenApiSchema.of(TYPE_INTEGER, "int32")
            target.properties["numberOfElements"] = OpenApiSchema.of(TYPE_INTEGER, "int32")
            target.properties["first"] = OpenApiSchema.of(TYPE_BOOLEAN)
            target.properties["last"] = OpenApiSchema.of(TYPE_BOOLEAN)
            target.properties["empty"] = OpenApiSchema.of(TYPE_BOOLEAN)
            target.properties["pageable"] = OpenApiSchema.of(TYPE_OBJECT)
            target.properties["sort"] = OpenApiSchema.of(TYPE_OBJECT)
        }
    }

    // ------------------------------------------------------------------ components

    private fun componentRef(type: PsiClassType, build: (OpenApiSchema) -> Unit): OpenApiSchema =
        registerComponent(typeKey(type), simpleTypeName(type), qualifiedTypeName(type), build)

    private fun registerComponent(
        key: String,
        simpleName: String,
        qualifiedName: String,
        build: (OpenApiSchema) -> Unit
    ): OpenApiSchema {
        componentByKey[key]?.let { return OpenApiSchema.refTo(it) }
        if (components.schemas.size >= options.maxComponents) return OpenApiSchema.of(TYPE_OBJECT)

        val name = listOf(sanitize(simpleName), sanitize(qualifiedName))
            .firstOrNull { candidate -> candidate.isNotEmpty() && keyByComponent[candidate].let { it == null || it == key } }
            ?: generateSequence(2) { it + 1 }.map { "${sanitize(simpleName)}$it" }.first { it !in keyByComponent }

        componentByKey[key] = name
        keyByComponent[name] = key
        // Register before building: recursive references resolve to the `$ref` instead of looping.
        val target = OpenApiSchema()
        components.schemas[name] = target
        build(target)
        return OpenApiSchema.refTo(name)
    }

    private fun buildObjectSchema(target: OpenApiSchema, psiClass: PsiClass, substitutor: PsiSubstitutor) {
        target.type = TYPE_OBJECT
        val schemaAnnotation = psiClass.findAnnotation(OpenApiPsiUtil.SWAGGER_SCHEMA)
        target.title = schemaAnnotation?.stringAttr("title")
        target.description = schemaAnnotation?.stringAttr("description")
            ?: OpenApiPsiUtil.docOf(psiClass)?.description
        if (psiClass.hasAnnotation(OpenApiPsiUtil.DEPRECATED)) target.deprecated = true

        val polymorphicParent = findPolymorphicParent(psiClass)
        if (polymorphicParent != null) {
            // allOf: [ $ref parent, { own properties } ] - parent properties are not repeated.
            val parentSubstitutor = TypeConversionUtil.getSuperClassSubstitutor(polymorphicParent, psiClass, substitutor)
            val parentType = JavaPsiFacade.getElementFactory(psiClass.project)
                .createType(polymorphicParent, parentSubstitutor)
            val own = OpenApiSchema.of(TYPE_OBJECT)
            fillProperties(own, psiClass, substitutor) { isInDiscriminatedHierarchy(it) }
            target.type = null
            target.allOf += resolveOrAny(parentType)
            if (own.properties.isNotEmpty()) target.allOf += own
        } else {
            fillProperties(target, psiClass, substitutor) { false }
        }

        val polymorphicInfo = polymorphicInfo(psiClass) ?: return
        val subTypeRefs = polymorphicInfo.subTypes.map { (name, subClass) ->
            name to resolveOrAny(JavaPsiFacade.getElementFactory(subClass.project).createType(subClass))
        }
        val property = polymorphicInfo.propertyName
        if (property == null) {
            // JsonTypeInfo.Id.DEDUCTION / NONE: the concrete type is inferred from the payload shape.
            subTypeRefs.mapTo(LinkedHashSet()) { it.second.ref }.filterNotNull()
                .forEach { ref -> target.oneOf += OpenApiSchema().apply { this.ref = ref } }
            return
        }
        if (!polymorphicInfo.existingProperty || property !in target.properties) {
            target.properties.putIfAbsent(property, OpenApiSchema.of(TYPE_STRING))
        }
        target.required += property
        target.discriminator = OpenApiDiscriminator(property).apply {
            for ((name, ref) in subTypeRefs) {
                ref.ref?.let { mapping[name] = it }
            }
        }
    }

    private fun fillProperties(
        target: OpenApiSchema,
        psiClass: PsiClass,
        substitutor: PsiSubstitutor,
        stopAt: (PsiClass) -> Boolean
    ) {
        for (property in collectProperties(psiClass, substitutor, stopAt)) {
            target.properties[property.name] = property.schema
            if (property.required) target.required += property.name
        }
    }

    // ------------------------------------------------------------------ bean properties

    private class PropertyCandidate(val javaName: String) {
        val owners: MutableList<PsiModifierListOwner> = mutableListOf()
        var type: PsiType? = null
        var substitutor: PsiSubstitutor = PsiSubstitutor.EMPTY
        var visible: Boolean = false
        var kotlinParameter: KtParameter? = null
    }

    private fun collectProperties(
        psiClass: PsiClass,
        substitutor: PsiSubstitutor,
        stopAt: (PsiClass) -> Boolean
    ): List<ResolvedProperty> {
        val hierarchy = hierarchy(psiClass, substitutor, stopAt)
        val ignoredNames = hierarchy.flatMapTo(HashSet()) { (cls, _) ->
            cls.findAnnotation(OpenApiPsiUtil.JSON_IGNORE_PROPERTIES)?.stringsAttr("value") ?: emptyList()
        }
        val naming = hierarchy.asReversed().firstNotNullOfOrNull { (cls, _) ->
            cls.findAnnotation(OpenApiPsiUtil.JSON_NAMING)?.classAttr("value")?.canonicalText
        }

        val candidates = LinkedHashMap<String, PropertyCandidate>()
        for ((cls, clsSubstitutor) in hierarchy) {
            collectCandidates(cls, clsSubstitutor, candidates)
        }

        val classDoc = OpenApiPsiUtil.docOf(psiClass)
        val result = mutableListOf<ResolvedProperty>()
        for (candidate in candidates.values) {
            ProgressManager.checkCanceled()
            if (!candidate.visible) continue
            if (isIgnored(candidate.owners)) continue
            val name = candidate.owners.findAnnotation(OpenApiPsiUtil.JSON_PROPERTY)
                ?.stringAttr("value")?.takeIf { it.isNotEmpty() }
                ?: applyNaming(candidate.javaName, naming)
            if (name in ignoredNames || candidate.javaName in ignoredNames) continue

            val rawType = candidate.type ?: continue
            val propertyType = candidate.substitutor.substitute(rawType) ?: rawType
            val schemaAnnotation = candidate.owners.findAnnotation(OpenApiPsiUtil.SWAGGER_SCHEMA)
            val schema = schemaAnnotation?.classAttr("implementation")
                ?.takeIf { it.canonicalText != VOID_CLASS }
                ?.let { resolveOrAny(it) }
                ?: resolveOrAny(propertyType)

            val description = candidate.owners.firstNotNullOfOrNull { OpenApiPsiUtil.docOf(it)?.description }
                ?: candidate.kotlinParameter?.let { classDoc?.params?.get(it.name) }
                ?: classDoc?.params?.get(candidate.javaName)
            if (description != null) schema.description = description
            applySchemaAnnotation(schema, schemaAnnotation)
            applyConstraints(schema, candidate.owners)
            if (candidate.owners.any { it.hasAnnotation(OpenApiPsiUtil.DEPRECATED) }) schema.deprecated = true
            when (candidate.owners.findAnnotation(OpenApiPsiUtil.JSON_PROPERTY)?.enumAttr("access")) {
                "READ_ONLY" -> schema.readOnly = true
                "WRITE_ONLY" -> schema.writeOnly = true
            }

            val required = isRequired(candidate.owners, schemaAnnotation)
                    || propertyType is PsiPrimitiveType && candidate.kotlinParameter == null && psiClass.isRecord
                    || candidate.kotlinParameter?.let { isRequiredKotlinParameter(it) } == true
            result += ResolvedProperty(name, schema, required)
        }
        return result
    }

    private fun collectCandidates(
        cls: PsiClass,
        substitutor: PsiSubstitutor,
        candidates: MutableMap<String, PropertyCandidate>
    ) {
        fun candidate(name: String) = candidates.getOrPut(name) { PropertyCandidate(name) }

        for (component in cls.recordComponents) {
            val candidate = candidate(component.name)
            candidate.owners += component
            candidate.type = component.type
            candidate.substitutor = substitutor
            candidate.visible = true
        }

        for (field in cls.fields) {
            if (field is PsiEnumConstant) continue
            if (field.hasModifierProperty(PsiModifier.STATIC) || field.hasModifierProperty(PsiModifier.TRANSIENT)) continue
            val lombokGetter = hasLombokPublicGetter(cls, field)
            val candidate = candidate(if (lombokGetter) lombokPropertyName(field) else field.name)
            candidate.owners += field
            if (candidate.type == null) {
                candidate.type = field.type
                candidate.substitutor = substitutor
            }
            if (lombokGetter
                || field.hasModifierProperty(PsiModifier.PUBLIC)
                || field.hasAnnotation(OpenApiPsiUtil.JSON_PROPERTY)
            ) {
                candidate.visible = true
            }
        }

        primaryConstructorParameters(cls).forEach { parameter ->
            val candidate = candidates[parameter.name] ?: return@forEach
            candidate.owners += parameter
            candidate.kotlinParameter = parameter.navigationElement as? KtParameter
        }

        for (method in cls.methods) {
            if (method.isConstructor || method.hasModifierProperty(PsiModifier.STATIC)) continue
            if (!method.hasModifierProperty(PsiModifier.PUBLIC)) continue
            if (!PropertyUtilBase.isSimplePropertyGetter(method, true)) continue
            if (method.name == "getClass") continue
            // Kotlin `isActive` property: its getter is `isActive()` and its field is `isActive`.
            val javaName = if (candidates.containsKey(method.name)) method.name
            else PropertyUtilBase.getPropertyNameByGetter(method)
            val candidate = candidate(javaName)
            candidate.owners += method
            candidate.visible = true
            candidate.type = method.returnType
            candidate.substitutor = substitutor
        }
    }

    /**
     * Whether Lombok generates a public getter for [field] (`@Data`, `@Value`, `@Getter` on the class or the field).
     * Read from the annotations rather than from augmented methods, so it works without the Lombok IDE plugin.
     */
    private fun hasLombokPublicGetter(cls: PsiClass, field: PsiField): Boolean {
        if (field.name.startsWith("$")) return false
        field.findAnnotation(OpenApiPsiUtil.LOMBOK_GETTER)?.let { return isPublicLombokAccess(it) }
        cls.findAnnotation(OpenApiPsiUtil.LOMBOK_GETTER)?.let { return isPublicLombokAccess(it) }
        return cls.hasAnnotation(OpenApiPsiUtil.LOMBOK_GETTERS_FOR_CLASS)
    }

    private fun isPublicLombokAccess(getter: PsiAnnotation): Boolean =
        getter.enumAttr("value").let { it == null || it == "PUBLIC" }

    /** Lombok names the getter of a primitive `boolean isActive` field `isActive()`, so the property is `active`. */
    private fun lombokPropertyName(field: PsiField): String {
        val name = field.name
        val isBooleanIsPrefixed = field.type == PsiTypes.booleanType()
                && name.length > 2 && name.startsWith("is") && name[2].isUpperCase()
        return if (isBooleanIsPrefixed) name.substring(2).replaceFirstChar { it.lowercaseChar() } else name
    }

    private fun primaryConstructorParameters(cls: PsiClass): List<PsiParameter> {
        val constructor = cls.constructors.firstOrNull {
            val navigation = it.navigationElement
            navigation is KtPrimaryConstructor || navigation is KtClassOrObject
        } ?: return emptyList()
        return constructor.parameterList.parameters.toList()
    }

    private fun hierarchy(
        psiClass: PsiClass,
        substitutor: PsiSubstitutor,
        stopAt: (PsiClass) -> Boolean
    ): List<Pair<PsiClass, PsiSubstitutor>> {
        val result = mutableListOf<Pair<PsiClass, PsiSubstitutor>>()
        val visited = HashSet<PsiClass>()
        fun visit(cls: PsiClass, clsSubstitutor: PsiSubstitutor) {
            if (!visited.add(cls)) return
            val supers = if (cls.isInterface) cls.interfaces.toList() else listOfNotNull(cls.superClass)
            for (superClass in supers) {
                if (isOpaque(superClass) || stopAt(superClass)) continue
                visit(superClass, TypeConversionUtil.getSuperClassSubstitutor(superClass, cls, clsSubstitutor))
            }
            result += cls to clsSubstitutor // parents first: inherited properties come first
        }
        visit(psiClass, substitutor)
        return result
    }

    private fun isIgnored(owners: List<PsiModifierListOwner>): Boolean {
        for (owner in owners) {
            owner.findAnnotation(OpenApiPsiUtil.JSON_IGNORE)?.let { if (it.booleanAttr("value") != false) return true }
            if (owner.hasAnnotation(OpenApiPsiUtil.JSON_BACK_REFERENCE)) return true
            if (owner.hasAnnotation(OpenApiPsiUtil.SWAGGER_HIDDEN)) return true
            if (owner.findAnnotation(OpenApiPsiUtil.SWAGGER_SCHEMA)?.booleanAttr("hidden") == true) return true
        }
        return false
    }

    private fun isRequired(owners: List<PsiModifierListOwner>, schemaAnnotation: PsiAnnotation?): Boolean {
        if (owners.any {
                it.hasAnnotation(OpenApiPsiUtil.NOT_NULL)
                        || it.hasAnnotation(OpenApiPsiUtil.NOT_BLANK)
                        || it.hasAnnotation(OpenApiPsiUtil.NOT_EMPTY)
            }) return true
        if (owners.findAnnotation(OpenApiPsiUtil.JSON_PROPERTY)?.booleanAttr("required") == true) return true
        if (schemaAnnotation != null) {
            if (schemaAnnotation.booleanAttr("required") == true) return true
            if (schemaAnnotation.enumAttr("requiredMode") == "REQUIRED") return true
        }
        return false
    }

    /** Kotlin constructor property without a default value and with a non-null type must be present in JSON. */
    private fun isRequiredKotlinParameter(parameter: KtParameter): Boolean =
        parameter.typeReference?.typeElement !is KtNullableType && !parameter.hasDefaultValue()

    private fun applyNaming(name: String, strategy: String?): String {
        val simple = strategy?.substringAfterLast('.')?.substringAfterLast('$') ?: return name
        val words by lazy { splitCamelCase(name) }
        return when (simple) {
            "SnakeCaseStrategy" -> words.joinToString("_") { it.lowercase() }
            "UpperSnakeCaseStrategy" -> words.joinToString("_") { it.uppercase() }
            "KebabCaseStrategy" -> words.joinToString("-") { it.lowercase() }
            "LowerDotCaseStrategy" -> words.joinToString(".") { it.lowercase() }
            "LowerCaseStrategy" -> name.lowercase()
            "UpperCamelCaseStrategy" -> name.replaceFirstChar { it.uppercaseChar() }
            else -> name
        }
    }

    private fun splitCamelCase(name: String): List<String> =
        name.split(CAMEL_CASE_BOUNDARY).filter { it.isNotEmpty() }

    // ------------------------------------------------------------------ schema decoration

    /** Applies `io.swagger.v3.oas.annotations.media.Schema` attributes, when present. */
    fun applySchemaAnnotation(schema: OpenApiSchema, annotation: PsiAnnotation?) {
        if (annotation == null) return
        annotation.stringAttr("description")?.takeIf { it.isNotBlank() }?.let { schema.description = it }
        annotation.stringAttr("example")?.takeIf { it.isNotEmpty() }?.let { schema.example = it }
        annotation.stringAttr("defaultValue")?.takeIf { it.isNotEmpty() }?.let { schema.defaultValue = it }
        annotation.stringAttr("format")?.takeIf { it.isNotBlank() }?.let { schema.format = it }
        annotation.stringAttr("pattern")?.takeIf { it.isNotBlank() }?.let { schema.pattern = it }
        annotation.stringsAttr("allowableValues").takeIf { it.isNotEmpty() }?.let {
            schema.enumValues.clear()
            schema.enumValues += it
        }
        when (annotation.enumAttr("accessMode")) {
            "READ_ONLY" -> schema.readOnly = true
            "WRITE_ONLY" -> schema.writeOnly = true
        }
        if (annotation.booleanAttr("deprecated") == true) schema.deprecated = true
    }

    /** Bean-validation constraints -> JSON schema keywords. */
    fun applyConstraints(schema: OpenApiSchema, owners: List<PsiModifierListOwner>) {
        if (schema.isRef) return
        for (owner in owners) {
            for (annotation in owner.annotations) {
                val fqn = annotation.qualifiedName ?: continue
                applyConstraint(schema, fqn, annotation)
            }
        }
    }

    private fun applyConstraint(schema: OpenApiSchema, fqn: String, annotation: PsiAnnotation) {
        when (fqn) {
            in OpenApiPsiUtil.NOT_BLANK -> if (schema.isString) schema.minLength = maxOf(schema.minLength ?: 0, 1)
            in OpenApiPsiUtil.NOT_EMPTY -> when {
                schema.isString -> schema.minLength = maxOf(schema.minLength ?: 0, 1)
                schema.isArray -> schema.minItems = maxOf(schema.minItems ?: 0, 1)
            }

            in OpenApiPsiUtil.SIZE, in OpenApiPsiUtil.HIBERNATE_LENGTH -> {
                val min = annotation.numberAttr("min")?.toInt()?.takeIf { it > 0 }
                val max = annotation.numberAttr("max")?.toInt()?.takeIf { it != Int.MAX_VALUE }
                when {
                    schema.isString -> {
                        min?.let { schema.minLength = it }
                        max?.let { schema.maxLength = it }
                    }

                    schema.isArray -> {
                        min?.let { schema.minItems = it }
                        max?.let { schema.maxItems = it }
                    }
                }
            }

            in OpenApiPsiUtil.MIN -> if (schema.isNumeric) annotation.numberAttr("value")?.let { schema.minimum = it }
            in OpenApiPsiUtil.MAX -> if (schema.isNumeric) annotation.numberAttr("value")?.let { schema.maximum = it }
            in OpenApiPsiUtil.DECIMAL_MIN -> if (schema.isNumeric) {
                val value = annotation.stringAttr("value")?.toBigDecimalOrNull() ?: return
                if (annotation.booleanAttr("inclusive") == false) schema.exclusiveMinimum = value else schema.minimum = value
            }

            in OpenApiPsiUtil.DECIMAL_MAX -> if (schema.isNumeric) {
                val value = annotation.stringAttr("value")?.toBigDecimalOrNull() ?: return
                if (annotation.booleanAttr("inclusive") == false) schema.exclusiveMaximum = value else schema.maximum = value
            }

            in OpenApiPsiUtil.HIBERNATE_RANGE -> if (schema.isNumeric) {
                annotation.numberAttr("min")?.takeIf { it.toLong() != 0L }?.let { schema.minimum = it }
                annotation.numberAttr("max")?.takeIf { it.toLong() != Long.MAX_VALUE }?.let { schema.maximum = it }
            }

            in OpenApiPsiUtil.POSITIVE -> if (schema.isNumeric) schema.exclusiveMinimum = 0
            in OpenApiPsiUtil.POSITIVE_OR_ZERO -> if (schema.isNumeric) schema.minimum = 0
            in OpenApiPsiUtil.NEGATIVE -> if (schema.isNumeric) schema.exclusiveMaximum = 0
            in OpenApiPsiUtil.NEGATIVE_OR_ZERO -> if (schema.isNumeric) schema.maximum = 0
            in OpenApiPsiUtil.PATTERN -> if (schema.isString) annotation.stringAttr("regexp")?.let { schema.pattern = it }
            in OpenApiPsiUtil.EMAIL -> if (schema.isString && schema.format == null) schema.format = "email"
        }
    }

    // ------------------------------------------------------------------ polymorphism (Jackson)

    private class PolymorphicInfo(
        /** `null` for `JsonTypeInfo.Id.DEDUCTION` / `NONE` or non-property inclusion. */
        val propertyName: String?,
        val existingProperty: Boolean,
        val subTypes: List<Pair<String, PsiClass>>,
    )

    private fun polymorphicInfo(psiClass: PsiClass): PolymorphicInfo? = polymorphicInfoCache.getOrPut(psiClass) {
        val subTypesAnnotation = psiClass.findAnnotation(OpenApiPsiUtil.JSON_SUB_TYPES) ?: return@getOrPut null
        val typeInfo = (listOf(psiClass) + InheritanceUtil.getSuperClasses(psiClass))
            .firstNotNullOfOrNull { it.findAnnotation(OpenApiPsiUtil.JSON_TYPE_INFO) }
        val use = typeInfo?.enumAttr("use") ?: "NAME"
        val include = typeInfo?.enumAttr("include") ?: "PROPERTY"
        val propertyName = when {
            use == "DEDUCTION" || use == "NONE" -> null
            include != "PROPERTY" && include != "EXISTING_PROPERTY" -> null
            else -> typeInfo?.stringAttr("property")?.takeIf { it.isNotBlank() } ?: defaultTypeProperty(use)
        }
        val subTypes = subTypesAnnotation.annotationsAttr("value").flatMap { typeAnnotation ->
            val subClass = (typeAnnotation.classAttr("value") as? PsiClassType)?.resolve()
                ?: return@flatMap emptyList()
            val names = (listOfNotNull(typeAnnotation.stringAttr("name")) + typeAnnotation.stringsAttr("names"))
                .filter { it.isNotBlank() }
                .ifEmpty { listOf(defaultTypeName(subClass, use)) }
            names.map { it to subClass }
        }
        PolymorphicInfo(propertyName, include == "EXISTING_PROPERTY", subTypes)
    }

    private fun isInDiscriminatedHierarchy(psiClass: PsiClass): Boolean =
        (listOf(psiClass) + InheritanceUtil.getSuperClasses(psiClass))
            .any { !isOpaque(it) && polymorphicInfo(it)?.propertyName != null }

    /** Direct parent that declares (or inherits) a discriminated Jackson hierarchy. */
    private fun findPolymorphicParent(psiClass: PsiClass): PsiClass? =
        (listOfNotNull(psiClass.superClass) + psiClass.interfaces)
            .firstOrNull { !isOpaque(it) && isInDiscriminatedHierarchy(it) }

    private fun defaultTypeProperty(use: String): String = when (use) {
        "CLASS" -> "@class"
        "MINIMAL_CLASS" -> "@c"
        else -> "@type"
    }

    private fun defaultTypeName(psiClass: PsiClass, use: String): String {
        psiClass.findAnnotation(OpenApiPsiUtil.JSON_TYPE_NAME)?.stringAttr("value")
            ?.takeIf { it.isNotBlank() }?.let { return it }
        return when (use) {
            "CLASS" -> psiClass.qualifiedName ?: psiClass.name.orEmpty()
            "MINIMAL_CLASS" -> "." + psiClass.name.orEmpty()
            else -> psiClass.name.orEmpty()
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun jsonValueType(psiClass: PsiClass, substitutor: PsiSubstitutor): PsiType? {
        if (isOpaque(psiClass)) return null
        val method = psiClass.allMethods.firstOrNull {
            !it.hasModifierProperty(PsiModifier.STATIC) && it.parameterList.isEmpty
                    && it.findAnnotation(OpenApiPsiUtil.JSON_VALUE)?.booleanAttr("value") != false
                    && it.hasAnnotation(OpenApiPsiUtil.JSON_VALUE)
        }
        val type = method?.returnType
            ?: psiClass.allFields.firstOrNull { it.hasAnnotation(OpenApiPsiUtil.JSON_VALUE) }?.type
            ?: return null
        return substitutor.substitute(type) ?: type
    }

    private fun wrapperFqn(psiClass: PsiClass): String? {
        val qualifiedName = psiClass.qualifiedName
        if (qualifiedName in WRAPPER_TYPES) return qualifiedName
        return INHERITED_WRAPPER_TYPES.firstOrNull { InheritanceUtil.isInheritor(psiClass, it) }
    }

    private fun typeArgument(type: PsiClassType, superClassFqn: String, index: Int): PsiType? =
        PsiUtil.substituteTypeParameter(type, superClassFqn, index, false)

    private fun isOpaque(psiClass: PsiClass): Boolean {
        val qualifiedName = psiClass.qualifiedName ?: return false
        return OPAQUE_PACKAGES.any { qualifiedName.startsWith(it) }
    }

    private fun typeKey(type: PsiType): String = when (type) {
        is PsiClassType -> {
            val base = type.resolve()?.qualifiedName ?: type.className
            if (type.parameterCount == 0) base else base + type.parameters.joinToString(",", "<", ">") { typeKey(it) }
        }

        is PsiArrayType -> typeKey(type.componentType) + "[]"
        is PsiWildcardType -> type.bound?.let { typeKey(it) } ?: CommonClassNames.JAVA_LANG_OBJECT
        else -> type.canonicalText
    }

    private fun simpleTypeName(type: PsiType): String = when (type) {
        is PsiClassType -> (type.resolve()?.name ?: type.className) + type.parameters.joinToString("") { simpleTypeName(it) }
        is PsiArrayType -> simpleTypeName(type.componentType) + "Array"
        is PsiWildcardType -> type.bound?.let { simpleTypeName(it) } ?: "Object"
        is PsiPrimitiveType -> type.boxedTypeName?.substringAfterLast('.') ?: type.name
        else -> type.presentableText
    }

    private fun qualifiedTypeName(type: PsiType): String = when (type) {
        is PsiClassType -> (type.resolve()?.qualifiedName ?: type.className) +
                type.parameters.joinToString("") { "_" + qualifiedTypeName(it) }

        is PsiArrayType -> qualifiedTypeName(type.componentType) + "Array"
        is PsiWildcardType -> type.bound?.let { qualifiedTypeName(it) } ?: "Object"
        is PsiPrimitiveType -> type.boxedTypeName ?: type.name
        else -> type.presentableText
    }

    private fun sanitize(name: String): String = name.replace(INVALID_COMPONENT_CHARS, "")

    companion object {
        const val FORMAT_BINARY = "binary"
        private const val VOID_CLASS = "java.lang.Void"
        private const val SLICE = "org.springframework.data.domain.Slice"
        private const val PAGE = "org.springframework.data.domain.Page"

        private val INVALID_COMPONENT_CHARS = Regex("[^A-Za-z0-9._-]")
        private val CAMEL_CASE_BOUNDARY = Regex("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")

        private val VOID_TYPES = setOf(VOID_CLASS, "kotlin.Unit", "kotlin.Nothing")

        private val ANY_TYPES = setOf(
            CommonClassNames.JAVA_LANG_OBJECT,
            "kotlin.Any",
            "com.fasterxml.jackson.databind.JsonNode",
            "com.fasterxml.jackson.databind.node.ObjectNode",
            "tools.jackson.databind.JsonNode",
        )

        private val BINARY_TYPES = listOf(
            "org.springframework.web.multipart.MultipartFile",
            "org.springframework.http.codec.multipart.FilePart",
            "org.springframework.core.io.Resource",
            "java.io.InputStream",
            "java.io.File",
            "jakarta.servlet.http.Part",
            "javax.servlet.http.Part",
        )

        /** Single-value wrappers whose first type argument is the actual payload. */
        private val WRAPPER_TYPES = setOf(
            "org.springframework.http.ResponseEntity",
            "org.springframework.http.HttpEntity",
            "org.springframework.http.RequestEntity",
            "java.util.Optional",
            "reactor.core.publisher.Mono",
            "java.util.concurrent.Callable",
            "org.springframework.web.context.request.async.DeferredResult",
            "org.springframework.web.context.request.async.WebAsyncTask",
            "kotlinx.coroutines.Deferred",
        )
        private val INHERITED_WRAPPER_TYPES = listOf(
            "org.springframework.http.HttpEntity",
            "java.util.concurrent.CompletionStage",
            "java.util.concurrent.Future",
        )

        /** Multi-value publishers serialized as JSON arrays. */
        private val STREAM_TYPES = listOf(
            "reactor.core.publisher.Flux",
            "kotlinx.coroutines.flow.Flow",
            "java.util.stream.Stream",
            "kotlin.sequences.Sequence",
        )

        private val OPAQUE_PACKAGES = listOf(
            "java.", "javax.", "jakarta.", "jdk.", "sun.", "com.sun.", "kotlin.", "kotlinx.", "groovy.", "scala.",
        )

        private val SIMPLE_TYPES: Map<String, Pair<String, String?>> = buildMap {
            fun put(type: String, format: String?, vararg fqns: String) = fqns.forEach { put(it, type to format) }

            put(TYPE_STRING, null, "java.lang.String", "java.lang.Character", "kotlin.String", "kotlin.Char",
                "java.lang.CharSequence", "kotlin.CharSequence", "java.lang.StringBuilder", "java.lang.StringBuffer",
                "java.util.Locale", "java.time.ZoneId", "java.util.TimeZone", "java.util.Currency", "java.time.Duration",
                "java.time.Period", "java.time.LocalTime", "java.time.OffsetTime", "java.time.YearMonth",
                "java.time.MonthDay", "java.time.Year", "java.util.regex.Pattern", "java.nio.charset.Charset",
                "org.springframework.http.MediaType", "org.springframework.http.HttpStatus")
            put(TYPE_BOOLEAN, null, "java.lang.Boolean", "kotlin.Boolean", "java.util.concurrent.atomic.AtomicBoolean")
            put(TYPE_INTEGER, "int32", "java.lang.Byte", "kotlin.Byte", "java.lang.Short", "kotlin.Short",
                "java.lang.Integer", "kotlin.Int", "kotlin.UByte", "kotlin.UShort", "kotlin.UInt",
                "java.util.concurrent.atomic.AtomicInteger", "java.util.OptionalInt")
            put(TYPE_INTEGER, "int64", "java.lang.Long", "kotlin.Long", "kotlin.ULong",
                "java.util.concurrent.atomic.AtomicLong", "java.util.OptionalLong")
            put(TYPE_INTEGER, null, "java.math.BigInteger")
            put(TYPE_NUMBER, "float", "java.lang.Float", "kotlin.Float")
            put(TYPE_NUMBER, "double", "java.lang.Double", "kotlin.Double", "java.util.OptionalDouble")
            put(TYPE_NUMBER, null, "java.math.BigDecimal", "java.lang.Number", "kotlin.Number")
            put(TYPE_STRING, "uuid", "java.util.UUID")
            put(TYPE_STRING, "date", "java.time.LocalDate", "java.sql.Date")
            put(TYPE_STRING, "date-time", "java.time.LocalDateTime", "java.time.OffsetDateTime",
                "java.time.ZonedDateTime", "java.time.Instant", "java.util.Date", "java.util.Calendar",
                "java.sql.Timestamp", "kotlinx.datetime.Instant", "kotlin.time.Instant")
            put(TYPE_STRING, "uri", "java.net.URI", "java.net.URL")
            put(TYPE_STRING, "byte", "kotlin.ByteArray")
        }
    }
}
