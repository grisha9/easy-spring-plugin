/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package ru.rzn.gmyasoedov.easy.db;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

public class JdbcMain {

    public static final String EASY_SPRING_DB_URL = "easy.spring.db.url";
    public static final String EASY_SPRING_DB_USER = "easy.spring.db.user";
    public static final String EASY_SPRING_DB_PASSWORD = "easy.spring.db.password";
    public static final String EASY_SPRING_DB_OPERATION = "easy.spring.db.operation";
    public static final String EASY_SPRING_DB_SCHEMA = "easy.spring.db.schema";
    public static final String EASY_SPRING_DB_TABLE = "easy.spring.db.table";
    public static final String EASY_SPRING_DB_RESULT_DIR = "easy.spring.db.result.dir";
    /** System property, unlike the connection parameters, which are environment variables. */
    public static final String EASY_SPRING_DB_SQL = "easy.spring.db.sql";

    public static void main(String[] args) {
        String url = getValue(EASY_SPRING_DB_URL);
        String user = getValue(EASY_SPRING_DB_USER);
        String pass = getValue(EASY_SPRING_DB_PASSWORD);
        String operation = getValue(EASY_SPRING_DB_OPERATION);
        if (operation.equals("SCHEMA")) {
            extractSchemas(url, user, pass);
            return;
        }
        if (operation.equals("TABLES")) {
            extractTables(url, user, pass, getValue(EASY_SPRING_DB_SCHEMA));
            return;
        }
        if (operation.equals("TABLE")) {
            // Not set for databases without schemas, e.g. SQLite
            String schema = System.getenv(EASY_SPRING_DB_SCHEMA);
            if (schema != null && schema.isEmpty()) schema = null;
            extractTable(url, user, pass, schema, getValue(EASY_SPRING_DB_TABLE));
            return;
        }
        String sql = Objects.requireNonNull(System.getProperty(EASY_SPRING_DB_SQL), EASY_SPRING_DB_SQL);
        try(Connection conn = DriverManager.getConnection(url, user, pass)) {
            System.out.print(JdbcUtil.toText(JdbcUtil.select(conn, sql)));
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private static void extractSchemas(String url, String user, String pass) {
        try (Connection conn = DriverManager.getConnection(url, user, pass)) {
            List<List<Object>> schemas = JdbcUtil.schemas(conn);
            // Only the header: the database has no schemas (e.g. SQLite), so all its tables are returned instead
            boolean noSchemas = schemas.isEmpty();
            if (noSchemas) {
                writeResult(JdbcUtil.tables(conn, null), "tables.csv");
            } else {
                writeResult(schemas, "schemas.csv");
            }
        } catch (SQLException | IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void extractTables(String url, String user, String pass, String schemaName) {
        try (Connection conn = DriverManager.getConnection(url, user, pass)) {
            writeResult(JdbcUtil.tables(conn, schemaName), schemaName + ".tables.csv");
        } catch (SQLException | IOException e) {
            throw new RuntimeException(e);
        }
    }

    /** Markdown to the result directory, or to the console when it is not set; the schema may be null. */
    private static void extractTable(String url, String user, String pass, String schema, String table) {
        try (Connection conn = DriverManager.getConnection(url, user, pass)) {
            String markdown = JdbcUtil.tableInfo(conn, schema, table);
            String resultDir = System.getenv(EASY_SPRING_DB_RESULT_DIR);
            if (resultDir != null && !resultDir.isEmpty()) {
                String fileName = (schema == null ? table : schema + "." + table) + ".md";
                Files.write(Paths.get(resultDir).resolve(fileName), markdown.getBytes(StandardCharsets.UTF_8));
            } else {
                System.out.print(markdown);
            }
        } catch (SQLException | IOException e) {
            throw new RuntimeException(e);
        }
    }

    /** CSV to the requested file, or a plain-text table to the console when no file is set. */
    private static void writeResult(List<List<Object>> table, String fileName) throws IOException {
        String filePath = System.getenv(EASY_SPRING_DB_RESULT_DIR);
        if (filePath != null && !filePath.isEmpty()) {
            Path path = Paths.get(filePath).resolve(fileName);
            Files.write(path, JdbcUtil.toCsv(table).getBytes(StandardCharsets.UTF_8));
        } else {
            System.out.print(JdbcUtil.toText(table));
        }
    }

    private static String getValue(String envProp) {
        String value = System.getenv(envProp);
        return Objects.requireNonNull(value, envProp);
    }
}
