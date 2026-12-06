package com.rey.modelquery.tck.differential;

import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTarget;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.hibernate.cfg.AvailableSettings;

/** Seeded data with deliberately dense counterexamples, independent of the snapshot fixture. */
public final class GeneratedFixture implements AutoCloseable {
    public enum Scale {
        S(2_400, 256, 64), M(50_000, 2_048, 256);

        final int items;
        final int orders;
        final int customers;

        Scale(int items, int orders, int customers) {
            this.items = items;
            this.orders = orders;
            this.customers = customers;
        }
    }

    static final long[] PR_SEEDS = {29, 177, 266};
    private final long seed;
    private final Scale scale;
    private final DifferentialDatabases databases;
    private final Duration loadTime;
    private final Map<String, Map<Long, Integer>> childCounts;

    private GeneratedFixture(long seed, Scale scale, DifferentialDatabases databases, Duration loadTime,
            Map<String, Map<Long, Integer>> childCounts) {
        this.seed = seed;
        this.scale = scale;
        this.databases = databases;
        this.loadTime = loadTime;
        this.childCounts = childCounts;
    }

    public static GeneratedFixture of(long seed, Scale scale) throws SQLException {
        return of(TckTarget.h2(), seed, scale);
    }

    public static GeneratedFixture of(TckTarget target, long seed, Scale scale) throws SQLException {
        var databases = DifferentialDatabases.open(target);
        long start = System.nanoTime();
        try {
            Map<String, Map<Long, Integer>> counts;
            try (var connection = databases.database().getConnection()) {
                create(connection);
                connection.setAutoCommit(false);
                populate(connection, seed, scale);
                counts = childCounts(connection);
                connection.commit();
            }
            return new GeneratedFixture(seed, scale, databases, Duration.ofNanos(System.nanoTime() - start), counts);
        } catch (Throwable failure) {
            try {
                databases.close();
            } catch (SQLException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw new SQLException("generated fixture seed=" + seed + " scale=" + scale, failure);
        }
    }

    Map<Long, Integer> childCounts(String table) {
        return childCounts.get(table);
    }

    Set<Long> parentPageKeys(int page, int size) {
        long first = (long) page * size + 1;
        return java.util.stream.LongStream.range(first, Math.min(first + size, 20))
                .boxed().collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static Map<String, Map<Long, Integer>> childCounts(Connection connection) throws SQLException {
        var result = new LinkedHashMap<String, Map<Long, Integer>>();
        for (String table : List.of("diff_item", "diff_order_tags", "diff_order_labels", "diff_order")) {
            var counts = new LinkedHashMap<Long, Integer>();
            String key = table.equals("diff_order") ? "customer_id" : "order_id";
            try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                    "select " + key + ", count(*) from " + table + " where " + key + " is not null group by " + key)) {
                while (rows.next()) counts.put(rows.getLong(1), rows.getInt(2));
            }
            result.put(table, Map.copyOf(counts));
        }
        return Map.copyOf(result);
    }

    static int childKeyLimit(SessionFactory factory) {
        var profile = com.rey.modelquery.jpa.vendor.VendorResolver.resolve(factory, java.util.Optional.empty(),
                com.rey.modelquery.jpa.MysqlStreamingMode.ROW_BY_ROW).profile();
        return Integer.highestOneBit(Math.min(profile.maxInListSize(), profile.maxBindParameters()));
    }

    public TckDatabase database() {
        return databases.database();
    }

    public Duration loadTime() {
        return loadTime;
    }

    Scale scale() {
        return scale;
    }

    public String context() {
        return "seed=" + seed + " scale=" + scale + " vendor=" + database().target();
    }

    public SessionFactory sessionFactory(DataSource source, Map<String, Object> settings) {
        var configuration = new Configuration();
        for (var entity : GeneratedEntities.mappings()) {
            configuration.addAnnotatedClass(entity);
        }
        configuration.getProperties().put(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, source);
        configuration.getProperties().put(AvailableSettings.HBM2DDL_AUTO, "none");
        configuration.getProperties().putAll(settings);
        return configuration.buildSessionFactory();
    }

    public SessionFactory sessionFactory() {
        return sessionFactory(JoinTestSupport.dataSource(database()), Map.of());
    }

    private static void create(Connection connection) throws SQLException {
        List<String> ddl = List.of(
                "create table diff_customer (id bigint primary key, code varchar(80), segment integer, "
                        + "visible boolean not null)",
                "create table diff_order (id bigint primary key, customer_id bigint, second_customer_id bigint, "
                        + "sort_key integer, status varchar(80), amount decimal(12,2), placed_at timestamp(6), "
                        + "group_key integer)",
                "create table diff_item (id bigint primary key, order_id bigint, group_key integer, "
                        + "product_code varchar(80), amount decimal(12,2))",
                "create table diff_order_tags (order_id bigint, tag varchar(80))",
                "create table diff_order_labels (order_id bigint, label_key varchar(80), label_value varchar(80))",
                "create table diff_key (tenant bigint, code varchar(80), label varchar(80), primary key(tenant, code))",
                "create table diff_product (id bigint primary key, kind varchar(31) not null, label varchar(80))");
        try (var statement = connection.createStatement()) {
            for (String sql : ddl) {
                statement.execute(sql);
            }
        }
    }

    private static void populate(Connection connection, long seed, Scale scale) throws SQLException {
        var random = new SplittableRandom(seed);
        String[] twins = {"Case", "case", "tail", "tail ", "%", "_", "\\"};
        batch(connection, "insert into diff_customer values (?,?,?,?)", scale.customers, (s, i) -> {
            s.setLong(1, i);
            s.setString(2, i <= twins.length ? twins[i - 1] : i % 11 == 0 ? null : "customer-" + i);
            s.setObject(3, i % 7 == 0 ? null : random.nextInt(4));
            s.setBoolean(4, i != 2);
        });
        batch(connection, "insert into diff_order values (?,?,?,?,?,?,?,?)", scale.orders, (s, i) -> {
            s.setLong(1, i);
            s.setObject(2, i == 1 ? null : i == 2 ? 999_999L : i == 3 ? 2L
                    : (long) (4 + random.nextInt(scale.customers / 2 - 4)));
            s.setObject(3, i % 3 == 0 ? null : 1L);
            s.setObject(4, i <= 160 ? Integer.valueOf(7) : i % 7 == 0 ? null : random.nextInt(10));
            s.setString(5, i % 7 == 0 ? null : "status-" + random.nextInt(4));
            s.setBigDecimal(6, i % 11 == 0 ? null : BigDecimal.valueOf(random.nextInt(100_000), 2));
            s.setTimestamp(7, i % 13 == 0 ? null : Timestamp.valueOf(
                    LocalDateTime.of(2024, 1, 1, 0, 0).plusSeconds(i).withNano(123_456_000)));
            s.setObject(8, i % 13 == 0 ? null : i % 4);
        });
        try (var statement = connection.createStatement()) {
            statement.executeUpdate("insert into diff_order_tags values (2,'same'),(2,'same'),(2,'z'),(3,'other')");
            statement.executeUpdate("insert into diff_order_labels values (2,'first','one'),(2,'second','two'),"
                    + "(3,'third','three')");
        }
        int tail = scale == Scale.S ? 2_048 : 4_096;
        batch(connection, "insert into diff_item values (?,?,?,?,?)", scale.items, (s, i) -> {
            s.setLong(1, i);
            s.setObject(2, i == scale.items ? null : i == 1 ? 2L : i <= tail + 1 ? 3L
                    : (long) (4 + random.nextInt(scale.orders - 4)));
            s.setObject(3, i % 17 == 0 ? null : i == 2 ? 99 : i % 4);
            s.setString(4, i % 19 == 0 ? null : twins[i % twins.length]);
            s.setBigDecimal(5, i % 23 == 0 ? null : BigDecimal.valueOf(random.nextInt(10_000), 2));
        });
        batch(connection, "insert into diff_key values (?,?,?)", twins.length + 2, (s, i) -> {
            s.setLong(1, i <= 2 ? 1L : i);
            s.setString(2, i <= 2 ? "key-" + i : twins[i - 3]);
            s.setString(3, i == 1 ? null : "label-" + i);
        });
        batch(connection, "insert into diff_product values (?,?,?)", 2, (s, i) -> {
            s.setLong(1, i);
            s.setString(2, i == 1 ? "physical" : "digital");
            s.setString(3, i == 1 ? "product" : null);
        });
    }

    private interface Bind {
        void row(PreparedStatement statement, int index) throws SQLException;
    }

    private static void batch(Connection connection, String sql, int count, Bind bind) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 1; i <= count; i++) {
                bind.row(statement, i);
                statement.addBatch();
                if (i % 512 == 0 || i == count) {
                    statement.executeBatch();
                    statement.clearBatch();
                }
            }
        }
    }

    public Map<String, Long> census() throws SQLException {
        var counts = new LinkedHashMap<String, Long>();
        try (var connection = database().getConnection()) {
            Map<String, List<String>> nullable = Map.of(
                    "diff_customer", List.of("code", "segment"),
                    "diff_order", List.of("customer_id", "second_customer_id", "sort_key", "status", "amount",
                            "placed_at", "group_key"),
                    "diff_item", List.of("order_id", "group_key", "product_code", "amount"),
                    "diff_key", List.of("label"), "diff_product", List.of("label"));
            for (var table : nullable.entrySet()) {
                for (String column : table.getValue()) {
                    counts.put("null " + table.getKey() + "." + column,
                            scalar(connection, "select count(*) from " + table.getKey() + " where " + column
                                    + " is null"));
                }
            }
            counts.put("items", scalar(connection, "select count(*) from diff_item"));
            counts.put("ties", scalar(connection, "select max(n) from "
                    + "(select count(*) n from diff_order group by sort_key) t"));
            counts.put("zero children", scalar(connection, "select count(*) from diff_order o where not exists "
                    + "(select 1 from diff_item i where i.order_id=o.id)"));
            counts.put("one child", scalar(connection, "select count(*) from diff_order o where "
                    + "(select count(*) from diff_item i where i.order_id=o.id)=1"));
            counts.put("long tail", scalar(connection, "select max(n) from "
                    + "(select count(*) n from diff_item group by order_id) t"));
            counts.put("customers without orders", scalar(connection, "select count(*) from diff_customer c "
                    + "where not exists (select 1 from diff_order o where o.customer_id=c.id)"));
            counts.put("composite first-column collisions", scalar(connection, "select count(*) from "
                    + "(select tenant from diff_key group by tenant having count(*)>1) t"));
            counts.put("dangling foreign keys", scalar(connection, "select count(*) from diff_order o where "
                    + "o.customer_id is not null and not exists"
                    + "(select 1 from diff_customer c where c.id=o.customer_id)"));
            counts.put("children outside group", scalar(connection, "select count(*) from diff_item i join "
                    + "diff_order o on o.id=i.order_id where i.group_key<>o.group_key"));
            for (String table : List.of("diff_customer", "diff_key")) {
                var strings = new java.util.HashSet<String>();
                try (var statement = connection.createStatement();
                        var rows = statement.executeQuery("select code from " + table)) {
                    while (rows.next()) {
                        strings.add(rows.getString(1));
                    }
                }
                // Java equality proves the actual bytes even under a case/space-insensitive database collation.
                counts.put(table + " case twins", List.of("Case", "case").stream().filter(strings::contains).count());
                counts.put(table + " trailing twins",
                        List.of("tail", "tail ").stream().filter(strings::contains).count());
                counts.put(table + " wildcards", List.of("%", "_", "\\").stream().filter(strings::contains).count());
            }
            counts.put("hidden targets", scalar(connection, "select count(*) from diff_order o join "
                    + "diff_customer c on c.id=o.customer_id where c.visible=false"));
            counts.put("present subtypes", scalar(connection, "select count(distinct kind) from diff_product"));
            counts.put("absent subtype", scalar(connection, "select count(*) from diff_product where kind='absent'"));
            counts.put("groups before having", scalar(connection, "select count(*) from "
                    + "(select group_key from diff_order group by group_key) t"));
            counts.put("groups after impossible having", scalar(connection, "select count(*) from "
                    + "(select group_key from diff_order group by group_key having count(*)<0) t"));
        }
        return counts;
    }

    private static long scalar(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }

    @Override
    public void close() throws SQLException {
        databases.close();
    }
}
