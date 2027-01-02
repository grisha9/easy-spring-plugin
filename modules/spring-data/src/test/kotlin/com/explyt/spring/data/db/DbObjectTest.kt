/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import com.intellij.openapi.util.io.NioFiles
import junit.framework.TestCase
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.FileTime

class DbObjectTest : TestCase() {

    private lateinit var directory: Path

    override fun setUp() {
        super.setUp()
        directory = Files.createTempDirectory("easy-db")
    }

    override fun tearDown() {
        try {
            NioFiles.deleteRecursively(directory)
        } finally {
            super.tearDown()
        }
    }

    fun testSchemas() {
        write("schemas.csv", "public\n\"a,\"\"b\"\"\"\n", 1)

        assertEquals(
            listOf(DbObject("public", DbObject.SCHEMA), DbObject("a,\"b\"", DbObject.SCHEMA)),
            readDbObjects(directory)
        )
    }

    fun testTables() {
        write("tables.csv", "users,TABLE\nactive_users,VIEW\n", 1)

        assertEquals(
            listOf(DbObject("users", "TABLE"), DbObject("active_users", "VIEW")),
            readDbObjects(directory)
        )
    }

    fun testSchemaTables() {
        write("tables.csv", "other,TABLE\n", 2)
        write("public.tables.csv", "users,TABLE\nactive_users,VIEW\n", 1)

        assertEquals(
            listOf(DbObject("users", "TABLE"), DbObject("active_users", "VIEW")),
            readDbTables(directory, "public")
        )
    }

    fun testNewestFileIsUsed() {
        write("schemas.csv", "public\n", 1)
        write("tables.csv", "users,TABLE\n", 2)

        assertEquals(listOf(DbObject("users", "TABLE")), readDbObjects(directory))
    }

    fun testEmptyFile() {
        write("tables.csv", "", 1)

        assertEquals(emptyList<DbObject>(), readDbObjects(directory))
    }

    fun testNoResultFile() {
        try {
            readDbObjects(directory)
        } catch (_: NoSuchFileException) {
            return
        }
        fail("NoSuchFileException expected")
    }

    private fun write(fileName: String, text: String, modifiedSeconds: Long) {
        val file = Files.writeString(directory.resolve(fileName), text)
        Files.setLastModifiedTime(file, FileTime.fromMillis(modifiedSeconds * 1000))
    }
}
