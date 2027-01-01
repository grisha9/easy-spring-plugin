/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package com.explyt.spring.data.db

import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

/** A database object shown under its connection or schema; [type] is [SCHEMA], `TABLE`, `VIEW` or `MATERIALIZED VIEW`. */
data class DbObject(val name: String, val type: String) {
    companion object {
        const val SCHEMA = "SCHEMA"
    }
}

private const val SCHEMAS_FILE = "schemas.csv"
private const val TABLES_FILE = "tables.csv"

/**
 * Reads the result of the `SCHEMA` operation: `schemas.csv`, or `tables.csv` if the database has no schemas.
 * The operation writes only one of them, so if both exist, the older one is left from a previous run.
 * @throws java.io.IOException if there is no result file or it cannot be read.
 */
internal fun readDbObjects(resultDirectory: Path): List<DbObject> {
    val file = listOf(SCHEMAS_FILE, TABLES_FILE)
        .map { resultDirectory.resolve(it) }
        .filter { Files.exists(it) }
        .maxByOrNull { Files.getLastModifiedTime(it) }
        ?: throw NoSuchFileException(resultDirectory.resolve(SCHEMAS_FILE).toString())

    val isSchemas = file.fileName.toString() == SCHEMAS_FILE
    return parseDbObjects(file) { row -> if (isSchemas) DbObject.SCHEMA else row.getOrElse(1) { "" } }
}

/**
 * Reads the result of the `TABLES` operation for [schema].
 * @throws java.io.IOException if there is no result file or it cannot be read.
 */
internal fun readDbTables(resultDirectory: Path, schema: String): List<DbObject> =
    parseDbObjects(resultDirectory.resolve("$schema.$TABLES_FILE")) { row -> row.getOrElse(1) { "" } }

private fun parseDbObjects(file: Path, type: (List<String>) -> String): List<DbObject> =
    parseCsv(Files.readString(file))
        .filter { it[0].isNotEmpty() }
        .map { row -> DbObject(row[0], type(row)) }

/** Parses RFC 4180 CSV without a header; every row has at least one value. */
internal fun parseCsv(text: String): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val value = StringBuilder()
    var quoted = false
    var i = 0
    while (i < text.length) {
        val ch = text[i++]
        when {
            quoted && ch == '"' && text.getOrNull(i) == '"' -> {
                value.append('"')
                i++
            }

            ch == '"' -> quoted = !quoted
            quoted -> value.append(ch)
            ch == ',' -> {
                row.add(value.toString())
                value.clear()
            }

            ch == '\n' -> {
                row.add(value.toString())
                value.clear()
                rows.add(row)
                row = mutableListOf()
            }

            ch != '\r' -> value.append(ch)
        }
    }
    if (row.isNotEmpty() || value.isNotEmpty()) {
        row.add(value.toString())
        rows.add(row)
    }
    return rows
}
