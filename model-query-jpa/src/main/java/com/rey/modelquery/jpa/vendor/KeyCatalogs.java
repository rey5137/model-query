package com.rey.modelquery.jpa.vendor;

import com.rey.modelquery.jpa.spi.ProviderSupport.PhysicalKey;
import com.rey.modelquery.jpa.spi.VendorProfile.KeyCatalog.Target;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

final class KeyCatalogs {

    private static final int QUERY_TIMEOUT_SECONDS = 2;
    private static final String ASCII_NAME = "[A-Za-z_][A-Za-z_0-9$]*";
    private static final String PG_IDENTIFIER = "(?:" + ASCII_NAME + "|\"(?:[^\"]|\"\")+\")";
    private static final String MYSQL_IDENTIFIER = "(?:" + ASCII_NAME + "|`(?:[^`]|``)+`)";
    private static final Pattern PG_NAME = Pattern.compile(PG_IDENTIFIER);
    private static final Pattern MYSQL_NAME = Pattern.compile(MYSQL_IDENTIFIER);
    private static final Pattern PG_TABLE = qualifiedName(PG_IDENTIFIER);
    private static final Pattern MYSQL_TABLE = qualifiedName(MYSQL_IDENTIFIER);

    private static final String POSTGRES_TARGET = """
            select a.attrelid, a.attnum
            from pg_catalog.pg_attribute a
            where a.attrelid = pg_catalog.to_regclass(?) and a.attnum > 0 and not a.attisdropped
              and cast(a.attname as text) = any (?)
            """;
    private static final String POSTGRES_UNIQUE_KEY = """
            select i.indexrelid, a.attnum
            from pg_catalog.pg_index i
            join pg_catalog.pg_class t on t.oid = i.indrelid
            cross join lateral unnest(i.indkey) with ordinality k(attnum, position)
            join pg_catalog.pg_attribute a on a.attrelid = i.indrelid and a.attnum = k.attnum
            join pg_catalog.pg_opclass op on op.oid = i.indclass[cast(k.position as integer) - 1]
            where i.indrelid = cast(? as oid)
              and i.indisunique and i.indisvalid and i.indisready and i.indislive and i.indimmediate
              and i.indpred is null and i.indexprs is null and i.indnkeyatts = ?
              and k.position <= i.indnkeyatts
              and i.indcollation[cast(k.position as integer) - 1] = a.attcollation and op.opcdefault
              and t.relpersistence <> 't'
              and (t.relkind = 'p' or (t.relkind = 'r' and not exists (
                  select 1 from pg_catalog.pg_inherits h where h.inhparent = t.oid)))
            """;
    private static final String MYSQL_UNIQUE_KEY = """
            select index_name, column_name, sub_part, expression
            from information_schema.statistics
            where non_unique = 0
              and case when @@lower_case_table_names = 0 then
                  cast(table_schema as binary) = cast(coalesce(?, database()) as binary)
                  and cast(table_name as binary) = cast(? as binary)
              else
                  cast(lower(table_schema) as binary) = cast(lower(coalesce(?, database())) as binary)
                  and cast(lower(table_name) as binary) = cast(lower(?) as binary)
              end
            """;

    private KeyCatalogs() {}

    private static Pattern qualifiedName(String identifier) {
        return Pattern.compile("(?:(" + identifier + ")\\.)?(" + identifier + ")");
    }

    static Optional<Target> postgres(Connection connection, PhysicalKey key) throws SQLException {
        if (!PG_TABLE.matcher(key.table()).matches()) {
            return Optional.empty();
        }
        var columns = new HashSet<String>();
        for (String column : key.columns()) {
            if (!PG_NAME.matcher(column).matches()) {
                return Optional.empty();
            }
            columns.add(column.charAt(0) == '"' ? unquote(column, '"') : column.toLowerCase(Locale.ROOT));
        }
        if (columns.isEmpty() || columns.size() != key.columns().size()) {
            return Optional.empty();
        }
        var names = connection.createArrayOf("text", columns.toArray(String[]::new));
        try (var statement = connection.prepareStatement(POSTGRES_TARGET)) {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            statement.setString(1, key.table());
            statement.setArray(2, names);
            try (var rows = statement.executeQuery()) {
                long oid = 0;
                var attributes = new HashSet<Short>();
                while (rows.next()) {
                    oid = rows.getLong(1);
                    attributes.add(rows.getShort(2));
                }
                return attributes.size() == columns.size()
                        ? Optional.of(new PostgresTarget(oid, Set.copyOf(attributes))) : Optional.empty();
            }
        } finally {
            names.free();
        }
    }

    static Optional<Target> mysql(Connection connection, PhysicalKey key) {
        var table = MYSQL_TABLE.matcher(key.table());
        if (!table.matches() || key.columns().isEmpty()) {
            return Optional.empty();
        }
        var columns = new HashSet<String>();
        for (String column : key.columns()) {
            if (!MYSQL_NAME.matcher(column).matches()) {
                return Optional.empty();
            }
            columns.add(mysqlColumn(unquote(column, '`')));
        }
        String schema = table.group(1) == null ? null : unquote(table.group(1), '`');
        return columns.size() == key.columns().size()
                ? Optional.of(new MysqlTarget(schema, unquote(table.group(2), '`'), Set.copyOf(columns)))
                : Optional.empty();
    }

    private static String mysqlColumn(String name) {
        return name.chars().allMatch(character -> character < 128) ? name.toLowerCase(Locale.ROOT) : name;
    }

    private record PostgresTarget(long oid, Set<Short> attributes) implements Target {
        @Override
        public boolean hasUniqueIndex(Connection connection) throws SQLException {
            var indexes = new HashMap<Long, Set<Short>>();
            try (var statement = connection.prepareStatement(POSTGRES_UNIQUE_KEY)) {
                statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                statement.setLong(1, oid);
                statement.setInt(2, attributes.size());
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        indexes.computeIfAbsent(rows.getLong(1), ignored -> new HashSet<>()).add(rows.getShort(2));
                    }
                }
            }
            return indexes.containsValue(attributes);
        }
    }

    private record MysqlTarget(String schema, String table, Set<String> columns) implements Target {
        @Override
        public boolean hasUniqueIndex(Connection connection) throws SQLException {
            var indexes = new HashMap<String, List<String>>();
            try (var statement = connection.prepareStatement(MYSQL_UNIQUE_KEY)) {
                statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                // Bound in the WHERE clause: MySQL 8.0 truncates a derived-table column built from a parameter.
                for (int offset = 0; offset <= 2; offset += 2) {
                    statement.setString(offset + 1, schema);
                    statement.setString(offset + 2, table);
                }
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        String name = rows.getString(2);
                        String column = name != null && rows.getString(3) == null && rows.getString(4) == null
                                ? mysqlColumn(name) : null;
                        indexes.computeIfAbsent(rows.getString(1), ignored -> new ArrayList<>()).add(column);
                    }
                }
            }
            return indexes.values().stream()
                    .anyMatch(index -> index.size() == columns.size() && new HashSet<>(index).equals(columns))
                    && resolvesToPermanentTable(connection);
        }

        private boolean resolvesToPermanentTable(Connection connection) throws SQLException {
            // STATISTICS sees the permanent index even when the session resolves the name to a temporary table.
            String name = schema == null ? quoteMysql(table) : quoteMysql(schema) + "." + quoteMysql(table);
            try (var statement = connection.prepareStatement("show create table " + name)) {
                statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                try (var rows = statement.executeQuery()) {
                    return rows.next() && rows.getString(2).startsWith("CREATE TABLE ");
                }
            }
        }
    }

    private static String quoteMysql(String identifier) {
        return "`" + identifier.replace("`", "``") + "`";
    }

    private static String unquote(String identifier, char quote) {
        if (identifier.charAt(0) != quote) {
            return identifier;
        }
        String delimiter = String.valueOf(quote);
        return identifier.substring(1, identifier.length() - 1).replace(delimiter.repeat(2), delimiter);
    }
}
