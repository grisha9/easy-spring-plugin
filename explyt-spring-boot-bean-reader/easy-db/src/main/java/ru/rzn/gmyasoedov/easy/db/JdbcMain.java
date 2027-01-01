/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package ru.rzn.gmyasoedov.easy.db;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
    public static final String EASY_SPRING_DB_FILE_PATH = "easy.spring.db.file.path";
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
            boolean noSchemas = schemas.size() == 1;
            writeResult(noSchemas ? JdbcUtil.tables(conn, null) : schemas);
        } catch (SQLException | IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static void extractTables(String url, String user, String pass, String schema) {
        try (Connection conn = DriverManager.getConnection(url, user, pass)) {
            writeResult(JdbcUtil.tables(conn, schema));
        } catch (SQLException | IOException e) {
            throw new RuntimeException(e);
        }
    }

    /** CSV to the requested file, or a plain-text table to the console when no file is set. */
    private static void writeResult(List<List<Object>> table) throws IOException {
        String filePath = System.getenv(EASY_SPRING_DB_FILE_PATH);
        if (filePath != null && !filePath.isEmpty()) {
            Files.write(Paths.get(filePath), JdbcUtil.toCsv(table).getBytes(StandardCharsets.UTF_8));
        } else {
            System.out.print(JdbcUtil.toText(table));
        }
    }

    private static String getValue(String envProp) {
        String value = System.getenv(envProp);
        return Objects.requireNonNull(value, envProp);
    }
}
