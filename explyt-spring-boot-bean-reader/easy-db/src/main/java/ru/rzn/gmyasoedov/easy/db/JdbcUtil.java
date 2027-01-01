/*
 * Copyright (c) 2026 Explyt Ltd
 * SPDX-License-Identifier: Apache-2.0
 */

package ru.rzn.gmyasoedov.easy.db;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public final class JdbcUtil {

    private JdbcUtil() {
    }

    public static List<List<Object>> select(
            Connection connection,
            String sql
    ) throws SQLException {
        //Connection conn = DriverManager.getConnection(url, user, password);
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(sql, "sql");

        List<List<Object>> table = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            ResultSetMetaData meta = rs.getMetaData();
            int columnCount = meta.getColumnCount();

            // 1. Заголовки
            List<Object> header = new ArrayList<>(columnCount);
            for (int i = 1; i <= columnCount; i++) {
                header.add(meta.getColumnLabel(i)); // учитывает AS-алиасы
            }
            table.add(header);

            // 2. Данные
            while (rs.next()) {
                List<Object> row = new ArrayList<>(columnCount);
                for (int i = 1; i <= columnCount; i++) {
                    row.add(rs.getObject(i));
                }
                table.add(row);
            }
        }
        return table;
    }

    /**
     * All schemas visible to the user, including system ones, as a single-column table with a header.
     * MySQL drivers expose databases as JDBC catalogs and report no schemas, hence the fallback.
     */
    public static List<List<Object>> schemas(Connection connection) throws SQLException {
        DatabaseMetaData metaData = connection.getMetaData();
        List<List<Object>> table = new ArrayList<>();
        table.add(Collections.singletonList("schema"));
        try (ResultSet rs = metaData.getSchemas()) {
            addColumn(table, rs, "TABLE_SCHEM");
        }
        if (table.size() == 1) {
            try (ResultSet rs = metaData.getCatalogs()) {
                addColumn(table, rs, "TABLE_CAT");
            }
        }
        return table;
    }

    /**
     * Tables, views and materialized views of the schema as a "name", "type" table with a header.
     * The schema is one of the names returned by {@link #schemas}, i.e. a JDBC catalog for MySQL,
     * or null to skip filtering by schema, e.g. for SQLite, which has none.
     */
    public static List<List<Object>> tables(Connection connection, String schema) throws SQLException {

        DatabaseMetaData metaData = connection.getMetaData();
        boolean hasSchemas;
        try (ResultSet rs = metaData.getSchemas()) {
            hasSchemas = rs.next();
        }
        String catalog = hasSchemas ? connection.getCatalog() : schema;
        String schemaPattern = hasSchemas ? schema : null;
        String schemaColumn = hasSchemas ? "TABLE_SCHEM" : "TABLE_CAT";

        List<List<Object>> table = new ArrayList<>();
        table.add(Arrays.asList("name", "type"));
        // Type names differ between drivers, so all types are requested and filtered here
        try (ResultSet rs = metaData.getTables(catalog, schemaPattern, "%", null)) {
            while (rs.next()) {
                String rowSchema = rs.getString(schemaColumn);
                String name = rs.getString("TABLE_NAME");
                String type = tableType(rs.getString("TABLE_TYPE"));
                // '_' and '%' in the schema name act as wildcards, hence the exact comparison
                if (type != null && (schema == null || schema.equals(rowSchema))) {
                    table.add(Arrays.asList(name, type));
                }
            }
        }
        return table;
    }

    /** TABLE, VIEW or MATERIALIZED VIEW; null for other objects such as indexes and sequences. */
    private static String tableType(String jdbcType) {
        if (jdbcType == null) return null;
        String type = jdbcType.trim().toUpperCase(Locale.ROOT);
        if (type.endsWith("MATERIALIZED VIEW")) return "MATERIALIZED VIEW";
        if (type.endsWith("VIEW")) return "VIEW"; // also SYSTEM VIEW, TEMPORARY VIEW
        // also BASE TABLE, PARTITIONED TABLE, FOREIGN TABLE, SYSTEM TABLE
        if (type.endsWith("TABLE") && !type.contains("TOAST")) return "TABLE";
        return null;
    }

    private static void addColumn(List<List<Object>> table, ResultSet rs, String column) throws SQLException {
        while (rs.next()) {
            table.add(Collections.singletonList(rs.getString(column)));
        }
    }

    // ====================== Text ======================

    private static final int MAX_COLUMN_WIDTH = 60;

    /** Aligned plain-text table for console output; long values are truncated. */
    public static String toText(List<List<Object>> table) {
        if (table == null || table.isEmpty()) return "";

        int cols = table.get(0).size();
        int[] widths = new int[cols];
        List<String[]> cells = new ArrayList<>(table.size());
        for (List<Object> row : table) {
            String[] line = new String[cols];
            for (int c = 0; c < cols; c++) {
                line[c] = textCell(row.get(c));
                widths[c] = Math.max(widths[c], line[c].length());
            }
            cells.add(line);
        }

        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < cells.size(); r++) {
            for (int c = 0; c < cols; c++) {
                if (c > 0) sb.append(" | ");
                String cell = cells.get(r)[c];
                sb.append(cell);
                pad(sb, ' ', widths[c] - cell.length());
            }
            sb.append('\n');

            if (r == 0) {
                for (int c = 0; c < cols; c++) {
                    if (c > 0) sb.append("-+-");
                    pad(sb, '-', widths[c]);
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    private static String textCell(Object value) {
        if (value == null) return "NULL";
        String s = formatValue(value)
                .replace("\r", "").replace("\n", "\\n").replace('\t', ' ');
        return s.length() <= MAX_COLUMN_WIDTH
                ? s
                : s.substring(0, MAX_COLUMN_WIDTH - 3) + "...";
    }

    private static void pad(StringBuilder sb, char ch, int count) {
        for (int i = 0; i < count; i++) sb.append(ch);
    }

    // ====================== CSV ======================

    /** Разделитель полей. Поменяйте на ';' при необходимости. */
    private static final char CSV_DELIMITER = ',';

    public static String toCsv(List<List<Object>> table) {
        if (table == null || table.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        for (List<Object> row : table) {
            for (int c = 0; c < row.size(); c++) {
                if (c > 0) sb.append(CSV_DELIMITER);
                sb.append(csvEscape(row.get(c)));
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String csvEscape(Object value) {
        if (value == null) return "";

        // Даты/время — в предсказуемом формате, иначе Timestamp.toString() может содержать пробел
        String s = formatValue(value);

        boolean needQuotes = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == CSV_DELIMITER || ch == '"' || ch == '\n' || ch == '\r') {
                needQuotes = true;
                break;
            }
        }
        if (!needQuotes) return s;

        // RFC 4180: удваиваем кавычки и оборачиваем в кавычки
        StringBuilder out = new StringBuilder(s.length() + 2);
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"') out.append('"');
            out.append(ch);
        }
        out.append('"');
        return out.toString();
    }

    // ====================== Markdown ======================

    public static String toMarkdown(List<List<Object>> table) {
        if (table == null || table.isEmpty()) return "";

        List<Object> header = table.get(0);
        int cols = header.size();

        StringBuilder sb = new StringBuilder();

        // Заголовок
        sb.append('|');
        for (int c = 0; c < cols; c++) {
            sb.append(' ').append(mdEscape(header.get(c))).append(" |");
        }
        sb.append('\n');

        // Разделитель
        sb.append('|');
        for (int c = 0; c < cols; c++) {
            sb.append(" --- |");
        }
        sb.append('\n');

        // Данные
        for (int r = 1; r < table.size(); r++) {
            List<Object> row = table.get(r);
            sb.append('|');
            for (int c = 0; c < cols; c++) {
                Object v = c < row.size() ? row.get(c) : null;
                sb.append(' ').append(mdEscape(v)).append(" |");
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String mdEscape(Object value) {
        if (value == null) return "";

        String s = formatValue(value);

        // В Markdown-таблице ломают разметку: | и переводы строк
        // Плюс экранируем обратный слэш, чтобы не сломать уже добавленные экранирования
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '\\': out.append("\\\\"); break;
                case '|':  out.append("\\|");  break;
                case '\n': out.append("<br>"); break;
                case '\r': /* skip */          break;
                default:   out.append(ch);
            }
        }
        return out.toString();
    }

    // ====================== Общее форматирование значений ======================

    private static String formatValue(Object value) {
        if (value == null) return "";

        // Для дат/времени лучше свой формат, а не Timestamp.toString() с пробелом
        if (value instanceof java.sql.Timestamp) {
            return ((java.sql.Timestamp) value).toInstant().toString();
        }
        // java.sql.Date and java.sql.Time do not support toInstant()
        if (value instanceof java.sql.Date || value instanceof java.sql.Time) {
            return value.toString();
        }
        if (value instanceof java.time.LocalDateTime
                || value instanceof java.time.LocalDate
                || value instanceof java.time.LocalTime) {
            return value.toString();
        }
        return value.toString();
    }
}

