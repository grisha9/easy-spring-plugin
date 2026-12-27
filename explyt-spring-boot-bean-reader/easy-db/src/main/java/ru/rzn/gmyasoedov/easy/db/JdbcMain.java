/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package ru.rzn.gmyasoedov.easy.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Objects;

public class JdbcMain {

    public static final String EASY_SPRING_DB_URL = "easy.spring.db.url";
    public static final String EASY_SPRING_DB_USER = "easy.spring.db.user";
    public static final String EASY_SPRING_DB_PASSWORD = "easy.spring.db.password";
    /** System property, unlike the connection parameters, which are environment variables. */
    public static final String EASY_SPRING_DB_SQL = "easy.spring.db.sql";

    public static void main(String[] args) {
        String url = getValue(EASY_SPRING_DB_URL);
        String user = getValue(EASY_SPRING_DB_USER);
        String pass = getValue(EASY_SPRING_DB_PASSWORD);
        String sql = Objects.requireNonNull(System.getProperty(EASY_SPRING_DB_SQL), EASY_SPRING_DB_SQL);
        try(Connection conn = DriverManager.getConnection(url, user, pass)) {
            System.out.print(JdbcUtil.toText(JdbcUtil.select(conn, sql)));
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private static String getValue(String envProp) {
        String value = System.getenv(envProp);
        return Objects.requireNonNull(value, envProp);
    }
}
