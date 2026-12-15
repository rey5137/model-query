package com.rey.modelquery.tck.differential;

import com.rey.modelquery.jpa.MysqlStreamingMode;
import com.rey.modelquery.jpa.vendor.VendorResolver;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTarget;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;

/** Seeded data in a database isolated from the fixed TCK fixture (R-QA-13). */
public final class GeneratedFixture implements AutoCloseable {

    static final List<Long> PR_SEEDS = List.of(29L, 177L, 266L);

    /** The small and medium generated fixture sizes (R-QA-13). */
    public enum Scale {
        S(2_400, 256, 64),
        M(50_000, 2_048, 256);

        final int items;
        final int orders;
        final int customers;

        Scale(int items, int orders, int customers) {
            this.items = items;
            this.orders = orders;
            this.customers = customers;
        }
    }

    private final String context;
    private final Scale scale;
    private final Map<String, Map<Long, Integer>> childCounts;
    private final DifferentialDatabases databases;
    private final Duration loadTime;

    private GeneratedFixture(String context, Scale scale, DifferentialDatabases databases, Duration loadTime,
            Map<String, Map<Long, Integer>> childCounts) {
        this.context = context;
        this.scale = scale;
        this.childCounts = childCounts;
        this.databases = databases;
        this.loadTime = loadTime;
    }

    /** Loads a generated fixture on the bundled H2 database (R-QA-13). */
    public static GeneratedFixture of(long seed, Scale scale) throws SQLException {
        return of(TckTarget.h2(), seed, scale);
    }

    /** Loads a generated fixture on the given TCK target (R-QA-13). */
    public static GeneratedFixture of(TckTarget target, long seed, Scale scale) throws SQLException {
        String context = "seed=" + seed + " scale=" + scale + " vendor=" + target;
        DifferentialDatabases databases = null;
        try {
            databases = DifferentialDatabases.open(target);
            long start = System.nanoTime();
            Map<String, Map<Long, Integer>> childCounts;
            try (var connection = databases.database().getConnection()) {
                create(connection);
                connection.setAutoCommit(false);
                populate(connection, seed, scale);
                correlated(connection, seed, scale);
                connection.commit();
                childCounts = childCounts(connection);
            }
            return new GeneratedFixture(context, scale, databases, Duration.ofNanos(System.nanoTime() - start),
                    childCounts);
        } catch (Throwable failure) {
            if (databases != null) {
                try {
                    databases.close();
                } catch (SQLException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw new SQLException("Cannot load generated fixture " + context, failure);
        }
    }

    /** Gives access to the populated scratch database (R-QA-13). */
    public TckDatabase database() {
        return databases.database();
    }

    /** Returns the elapsed time for schema creation and committed inserts (R-QA-13). */
    public Duration loadTime() {
        return loadTime;
    }

    /** Identifies this fixture in failure messages (R-QA-13). */
    public String context() {
        return context;
    }

    Scale scale() {
        return scale;
    }

    Map<Long, Integer> childCounts(String table) {
        return childCounts.get(table);
    }

    Set<Long> parentPageKeys(int page, int size) {
        long first = (long) page * size + 1;
        return LongStream.range(first, Math.min(first + size, 20))
                .boxed().collect(Collectors.toUnmodifiableSet());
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
        var profile = VendorResolver.resolve(factory, Optional.empty(), MysqlStreamingMode.ROW_BY_ROW).profile();
        return Integer.highestOneBit(Math.min(profile.maxInListSize(), profile.maxBindParameters()));
    }

    SessionFactory sessionFactory(DataSource source, Map<String, Object> settings) {
        var configuration = new Configuration();
        for (var entity : GeneratedEntities.mappings()) {
            configuration.addAnnotatedClass(entity);
        }
        configuration.getProperties().put(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, source);
        configuration.getProperties().put(AvailableSettings.HBM2DDL_AUTO, "none");
        configuration.getProperties().putAll(settings);
        return configuration.buildSessionFactory();
    }

    SessionFactory sessionFactory() {
        return sessionFactory(JoinTestSupport.dataSource(database()), Map.of());
    }

    private static void create(Connection connection) throws SQLException {
        List<String> ddl = List.of(
                "create table diff_store (id bigint primary key)",
                "create table diff_sale (id bigint primary key, store_id bigint, sold integer, alternate bigint, "
                        + "promotion_id bigint)",
                "create table diff_promotion (id bigint primary key, store_id bigint, starts integer, ends integer)",
                "create table diff_customer (id bigint primary key, code varchar(80), segment integer, "
                        + "visible boolean not null)",
                "create table diff_order (id bigint primary key, customer_id bigint, second_customer_id bigint, "
                        + "sort_key integer, status varchar(80), amount decimal(12,2), placed_at timestamp(6), "
                        + "group_key integer)",
                "create table diff_item (id bigint primary key, order_id bigint, group_key integer, "
                        + "product_code varchar(80), amount decimal(12,2), key_tenant bigint)",
                "create table diff_order_tags (order_id bigint not null, tag varchar(80))",
                "create table diff_order_labels (order_id bigint not null, label_key varchar(80) not null, "
                        + "label_value varchar(80))",
                "create table diff_key (tenant bigint, code varchar(80), label varchar(80), primary key(tenant, code))",
                "create table diff_product (id bigint primary key, kind varchar(31) not null, label varchar(80))");
        try (var statement = connection.createStatement()) {
            for (String sql : ddl) {
                statement.execute(sql);
            }
        }
    }

    /**
     * RFC 0032 Part E's correlated shape: promotions with overlapping periods per store, so one promotion matches many
     * sales and some sales match none, all inserted in a shuffled physical order. A sale's model key swaps adjacent
     * ids, so it collides with another sale's id.
     */
    private static void correlated(Connection connection, long seed, Scale scale) throws SQLException {
        var random = new Random(seed);
        int stores = scale.customers / 4;
        var ids = new ArrayList<Integer>();
        for (int i = 1; i <= stores; i++) ids.add(i);
        Collections.shuffle(ids, random);
        batch(connection, "insert into diff_store values (?)", stores, (s, i) -> s.setLong(1, ids.get(i - 1)));

        // The last store has no promotions. Days 3-5 match both periods and days 8-9 match neither.
        for (int i = stores + 1; i <= 2 * (stores - 1); i++) ids.add(i);
        Collections.shuffle(ids, random);
        batch(connection, "insert into diff_promotion values (?,?,?,?)", ids.size(), (s, i) -> {
            int id = ids.get(i - 1);
            s.setLong(1, id);
            s.setLong(2, (id + 1) / 2);
            s.setInt(3, 1 + 2 * (id % 2));
            s.setInt(4, 5 + 2 * (id % 2));
        });
        int sales = 9 * stores + 1;
        for (int i = ids.size() + 1; i <= sales; i++) ids.add(i);
        Collections.shuffle(ids, random);
        batch(connection, "insert into diff_sale values (?,?,?,?,?)", sales, (s, i) -> {
            int id = ids.get(i - 1);
            int store = (id - 1) % stores + 1;
            s.setLong(1, id);
            if (id == sales) s.setNull(2, Types.BIGINT);
            else s.setLong(2, store);
            s.setInt(3, (id - 1) / stores + 1);
            s.setLong(4, id == sales ? id : (id % 2 == 0 ? id - 1 : id + 1));
            if (store == stores || id == sales) s.setNull(5, Types.BIGINT);
            else s.setLong(5, 2L * store - (id - 1) / stores % 2);
        });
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
        batch(connection, "insert into diff_order_tags values (?,?)", 5, (s, i) -> {
            s.setLong(1, i <= 3 ? 2 : 3);
            s.setString(2, switch (i) {
                case 1, 2 -> "same";
                case 3 -> "z";
                case 4 -> "other";
                default -> null;
            });
        });
        batch(connection, "insert into diff_order_labels values (?,?,?)", 4, (s, i) -> {
            s.setLong(1, i <= 2 ? 2 : 3);
            s.setString(2, "label-" + i);
            s.setString(3, i == 4 ? null : "value-" + i);
        });
        int tail = scale == Scale.S ? 2_048 : 4_096;
        batch(connection, "insert into diff_item values (?,?,?,?,?,?)", scale.items, (s, i) -> {
            s.setLong(1, i);
            s.setObject(2, i == scale.items ? null : i == 1 ? 2L : i <= tail + 1 ? 3L
                    : (long) (4 + random.nextInt(scale.orders - 4)));
            s.setObject(3, i % 17 == 0 ? null : i == 2 ? 99 : i % 4);
            s.setString(4, i == 1 ? "case" : i == 2 ? "tail " : i % 19 == 0 ? null : twins[i % twins.length]);
            s.setBigDecimal(5, i % 23 == 0 ? null : BigDecimal.valueOf(random.nextInt(10_000), 2));
            s.setObject(6, switch (i) {
                case 1 -> Long.valueOf(3);
                case 2 -> Long.valueOf(5);
                default -> null;
            });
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

    /** Reclaims the populated database (R-QA-13). */
    @Override
    public void close() throws SQLException {
        try {
            databases.close();
        } catch (SQLException failure) {
            throw new SQLException("Cannot close generated fixture " + context, failure);
        }
    }
}
