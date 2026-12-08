package com.rey.modelquery.tck.harness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Vendor-specific expectations for differential tests (AC-QA-06 and AC-QA-08). */
public final class DifferentialDatabaseAssertions {
    private DifferentialDatabaseAssertions() {}

    /** Whether a relation stream requires a transaction (AC-QA-06). */
    public static boolean relationStreamingRequiresTransaction(TckTarget target) {
        return target.vendor() == TckVendor.POSTGRESQL;
    }

    /** The SQLState class for a scalar subquery returning multiple rows (AC-QA-06). */
    public static String scalarCardinalitySqlStateClass(TckTarget target) {
        return target.vendor() == TckVendor.H2 ? "90" : "21";
    }

    /** Checks raw key variants and MySQL's SQL equality of their complete keys (AC-QA-08). */
    public static void assertCompleteKeyVariants(TckDatabase db, String context) throws SQLException {
        List<KeyVariant> expected = List.of(new KeyVariant(3, "Case", "case"), new KeyVariant(5, "tail", "tail "));
        String sql = """
                select p.tenant, p.code, i.product_code
                from diff_key p join diff_item i on p.tenant=i.key_tenant
                """;
        try (var connection = db.getConnection()) {
            assertThat(keyVariants(connection, sql)).as("%s raw complete key variants", context)
                    .containsExactlyInAnyOrderElementsOf(expected);
            if (db.vendor() == TckVendor.MYSQL) {
                assertThat(keyVariants(connection, sql + " and p.code=i.product_code"))
                        .as("%s SQL equality for complete keys on MySQL", context)
                        .containsExactlyInAnyOrderElementsOf(expected);
                assertThat(count(connection, "select count(*) from diff_customer where code='Case'"))
                        .as("%s case-insensitive customer codes", context).isEqualTo(2);
                assertThat(count(connection, "select count(*) from diff_customer where code='tail'"))
                        .as("%s trailing-space-insensitive customer codes", context).isEqualTo(2);
            }
        }
    }

    private record KeyVariant(long tenant, String parentCode, String childCode) {}

    private static List<KeyVariant> keyVariants(Connection connection, String sql) throws SQLException {
        var variants = new ArrayList<KeyVariant>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                variants.add(new KeyVariant(rows.getLong(1), rows.getString(2), rows.getString(3)));
            }
        }
        return variants;
    }

    /** Checks that closing the scratch database reclaimed its schema (AC-QA-08). */
    public static void assertReclaimed(TckDatabase db, String context) throws SQLException {
        switch (db.vendor()) {
            case H2 -> {
                try (var connection = db.getConnection()) {
                    assertThat(count(connection, """
                            select count(*) from information_schema.tables where table_name='DIFF_ORDER'
                            """)).as("%s reclaimed H2 database", context).isZero();
                }
            }
            case POSTGRESQL, MYSQL -> assertThatThrownBy(() -> {
                try (var connection = db.getConnection()) {
                    connection.isValid(1);
                }
            }).as("%s reclaimed scratch database", context).isInstanceOfSatisfying(SQLException.class, failure -> {
                if (db.vendor() == TckVendor.POSTGRESQL) {
                    assertThat(failure.getSQLState()).as(context).isEqualTo("3D000");
                } else {
                    assertThat(failure.getErrorCode()).as(context).isEqualTo(1049);
                }
            });
        }
    }

    private static long count(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
