package com.rey.modelquery.tck.src;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;
import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.WindowField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.SourceFeature;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.LabelEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.portability.LegacyWindowProviderSupport;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.AttributeConverter;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;

/**
 * The window fields of a source, read by an outer model (spec api/17 R-SRC-04). Each case reads the rows the
 * hand-written SQL reads, with the source key appended per R-SRC-04, and pins the SQL per vendor, and
 * the top-N case pages its rows by keyset and by primary-key-first over a partition whose timestamp ties.
 */
class WindowFieldExecutionTest {

    /**
     * {@link WindowSource}'s CTE, written by hand: the same window per function and frame, with the source key appended
     * to the order of those R-SRC-04 makes total. The order-sensitivity is readable off each line: the key appears
     * after {@code placed_at} exactly where the window's values need it, and the {@code idOrder} window orders by the
     * key alone, which is not repeated.
     */
    private static final String WINDOWS_SQL = "select id,"
            + " row_number() over (partition by status order by placed_at, id),"
            + " row_number() over (partition by status order by id),"
            + " rank() over (partition by status order by placed_at),"
            + " dense_rank() over (partition by status order by placed_at),"
            + " lag(total) over (partition by status order by placed_at, id),"
            + " lead(total) over (partition by status order by placed_at, id),"
            + " first_value(total) over (partition by status order by placed_at, id"
            + " rows between unbounded preceding and unbounded following),"
            + " last_value(total) over (partition by status order by placed_at, id"
            + " rows between unbounded preceding and unbounded following),"
            + " sum(total) over (partition by status order by placed_at, id"
            + " rows between unbounded preceding and current row),"
            + " sum(total) over (partition by status order by placed_at"
            + " range between unbounded preceding and current row),"
            + " avg(id) over (partition by status order by placed_at, id"
            + " rows between unbounded preceding and unbounded following),"
            + " min(total) over (partition by status order by placed_at"
            + " range between unbounded preceding and unbounded following),"
            + " max(total) over (partition by status order by placed_at"
            + " range between unbounded preceding and unbounded following),"
            + " count(total) over (partition by status order by placed_at, id"
            + " rows between current row and unbounded following)"
            + " from orders order by id";

    private static final String STATUS_ORDER = " over (order by status, id)";
    private static final String MORE_WINDOWS_SQL = "select id, ntile(7)" + STATUS_ORDER
            + ", percent_rank() over (order by status), cume_dist() over (order by status)"
            + ", nth_value(id, 2) over (order by status, id rows between unbounded preceding and unbounded following)"
            + ", lag(id, 4)" + STATUS_ORDER + ", lead(id, 3)" + STATUS_ORDER
            + ", lag(referrer_id, 2, id)" + STATUS_ORDER + ", lead(referrer_id, 2, id)" + STATUS_ORDER
            + ", lag(total, 4, -7)" + STATUS_ORDER + ", lead(status, 1, 'end')" + STATUS_ORDER
            + " from orders order by id";

    /** The first three rows of each partition, as the CTE's own window orders them (R-SRC-04). */
    private static final String TOP_N_SQL = "select id, sort_int, rk from (select id, sort_int,"
            + " row_number() over (partition by sort_int order by sort_ts desc, id) rk from nullable_sort_rows"
            + " where sort_int is not null and sort_ts is not null) t where rk <= 3 order by sort_int, rk";

    private static final int PAGE = 5;

    // ---- AC-SRC-05

    @TckTest
    void ac_src_05_every_window_function_reads_the_values_its_hand_written_sql_reads(TckDatabase db)
            throws SQLException {
        var feed = QWindowFeed.query(QWindowSource.source().build()).select(QWindowFeed.ALL)
                .orderBy(QWindowFeed.ID.asc()).build();
        List<WindowFeed> rows = new ArrayList<>();
        List<String> sql = SqlSnapshots.assertMatches(db, "src-05-window-functions", ds -> withExecutor(ds,
                WindowSource.class, executor -> rows.addAll(executor.list(feed, Limit.unlimited()))));

        assertThat(sql).isNotEmpty();
        assertThat(rows).hasSize(5_000);
        assertThat(windows(rows)).isEqualTo(rows(db, WINDOWS_SQL));
    }

    @TckTest
    void ac_src_05_distribution_position_and_offset_windows_match_hand_written_sql(TckDatabase db)
            throws SQLException {
        var feed = QWindowMoreFeed.query(QWindowMoreSource.source().build()).select(QWindowMoreFeed.ALL)
                .orderBy(QWindowMoreFeed.ID.asc()).build();
        List<WindowMoreFeed> rows = new ArrayList<>();
        List<String> sql = SqlSnapshots.assertMatches(db, "src-05-more-window-functions", ds -> withExecutor(ds,
                WindowMoreSource.class, executor -> rows.addAll(executor.list(feed, Limit.unlimited()))));

        assertThat(sql).isNotEmpty();
        assertThat(rows).hasSize(5_000);
        assertThat(rows).extracting(WindowMoreFeed::lagRef).containsNull();
        assertThat(rows.stream().map(row -> text(row.id(), row.bucketNumber(), row.peerRank(), row.distribution(),
                row.secondId(), row.lagId(), row.leadId(), row.lagRef(), row.leadRef(), row.lagAmount(),
                row.leadStatus())).toList()).isEqualTo(rows(db, MORE_WINDOWS_SQL));
    }

    @TckTest
    void ac_src_05_legacy_renderers_accept_default_lag_and_refuse_extensions_before_sql(TckDatabase db) {
        var id = QWindowMoreSource.ID;
        var lag = WindowField.of(WindowMoreSource.class, WindowFunction.LAG, Long.class, id, List.of(),
                List.of(id.asc()), WindowFrame.NONE);
        var tile = WindowField.of(WindowMoreSource.class, WindowFunction.NTILE, Long.class, null, List.of(),
                List.of(id.asc()), WindowFrame.NONE).withBuckets(2);
        LegacyWindowProviderSupport.serving(() -> {
            for (var plain : List.of(lag, lag.withOffset(1))) {
                List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, WindowMoreSource.class, executor -> {
                    var rows = executor.list(singleWindow(plain), Limit.of(2));
                    assertThat(rows).hasSize(2);
                    assertThat(rows.get(0).lagId()).isNull();
                    assertThat(rows.get(1).lagId()).isEqualTo(rows.get(0).id());
                }));
                assertThat(sql).isNotEmpty();
            }
            for (var extended : List.of(lag.withOffset(4), lag.withFallback(0L), lag.withFallback(id), tile)) {
                refusedBeforeSql(db, extended, ModelQueryConfig.defaults(), MqCode.MQ4014);
            }
            var config = ModelQueryConfig.defaults().vendorProfiles(List.of(
                    SourceQueryExecutionTest.withoutSourceFeature(db, SourceFeature.WINDOW)));
            refusedBeforeSql(db, lag.withOffset(4), config, MqCode.MQ4015);
        });
        withExecutor(db, WindowMoreSource.class, executor -> {
            var offset = executor.list(singleWindow(lag.withOffset(4)), Limit.of(5));
            assertThat(offset).hasSize(5);
            assertThat(offset.get(0).lagId()).isNull();
            assertThat(offset.get(4).lagId()).isEqualTo(offset.get(0).id());
            var literal = executor.list(singleWindow(lag.withFallback(0L)), Limit.of(2));
            assertThat(literal).extracting(WindowMoreFeed::lagId).containsExactly(0L, offset.get(0).id());
            var field = executor.list(singleWindow(lag.withFallback(id)), Limit.of(2));
            assertThat(field).extracting(WindowMoreFeed::lagId).containsExactly(offset.get(0).id(), offset.get(0).id());
            assertThat(executor.list(singleWindow(tile), Limit.of(1))).extracting(WindowMoreFeed::lagId)
                    .containsExactly(1L);
        });
    }

    private static ModelQuery<WindowMoreSource, Long, WindowMoreFeed> singleWindow(
            WindowField<WindowMoreSource, Long> window) {
        var fields = SelectSet.of(QWindowMoreSource.ID, window.named("lagId"));
        var source = SourceQuery.builder(WindowMoreSource.class, QWindowMoreSource.ROOT, fields, QWindowMoreSource.KEY)
                .build();
        return QWindowMoreFeed.query(source).select(SelectSet.of(QWindowMoreFeed.ID, QWindowMoreFeed.LAG_ID))
                .orderBy(QWindowMoreFeed.ID.asc()).build();
    }

    private static void refusedBeforeSql(TckDatabase db, WindowField<WindowMoreSource, Long> window,
            ModelQueryConfig config, MqCode expected) {
        var query = singleWindow(window);
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, WindowMoreSource.class, config, executor ->
                assertThatExceptionOfType(ModelQueryConfigurationException.class)
                        .isThrownBy(() -> executor.list(query, Limit.of(2)))
                        .withMessageContaining(expected == MqCode.MQ4015 ? "SourceFeature.WINDOW" : "extended window")
                        .satisfies(error -> assertThat(error.code()).isEqualTo(expected))));
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_src_05_auto_applied_converter_refuses_a_field_fallback_before_execution(TckDatabase db) {
        var query = QWindowTermFeed.query(QWindowTermSource.source().build()).select(QWindowTermFeed.ALL).build();
        List<String> sql = SqlSnapshots.capture(db, ds -> {
            try (var factory = convertedFactory(ds)) {
                factory.inSession(session -> {
                    var executor = ModelQueryExecutor.create(session, WindowTermSource.class,
                            ModelQueryConfig.defaults());
                    assertThatExceptionOfType(ModelQueryDefinitionException.class)
                            .isThrownBy(() -> executor.list(query, Limit.of(1)))
                            .satisfies(error -> assertThat(error.code()).isEqualTo(MqCode.MQ1508));
                });
            }
        });
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_src_05_auto_applied_converter_refuses_a_literal_before_execution(TckDatabase db) {
        var query = QWindowMoreFeed.query(QWindowMoreSource.source().build()).select(QWindowMoreFeed.ALL).build();
        List<String> sql = SqlSnapshots.capture(db, ds -> {
            try (var factory = convertedFactory(ds)) {
                factory.inSession(session -> {
                    var executor = ModelQueryExecutor.create(session, WindowMoreSource.class,
                            ModelQueryConfig.defaults());
                    assertThatExceptionOfType(ModelQueryDefinitionException.class)
                            .isThrownBy(() -> executor.list(query, Limit.of(1)))
                            .satisfies(error -> assertThat(error.code()).isEqualTo(MqCode.MQ1508));
                });
            }
        });
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_src_05_customers_literal_fallbacks_match_hand_written_sql(TckDatabase db) throws SQLException {
        var query = QWindowCustomerSource.query(QWindowCustomerSource.source().build())
                .select(QWindowCustomerSource.Rows.ALL).orderBy(QWindowCustomerSource.Rows.ID.asc()).build();
        List<WindowCustomerSource> rows = new ArrayList<>();
        SqlSnapshots.assertMatches(db, "src-05-customers-fallbacks", ds -> withExecutor(ds,
                WindowCustomerSource.class, executor -> rows.addAll(executor.list(query, Limit.unlimited()))));

        assertThat(rows).isNotEmpty();
        assertThat(rows.stream().map(row -> text(row.id(), row.previousVip() ? 1 : 0, row.nextVip() ? 1 : 0))
                .toList()).isEqualTo(rows(db, "select id"
                + ", case when lag(vip, 1, true) over (order by id) then 1 else 0 end"
                + ", case when lead(vip, 1, false) over (order by id) then 1 else 0 end"
                + " from customers order by id"));
    }

    @TckTest
    void ac_src_05_order_items_literal_fallbacks_match_hand_written_sql(TckDatabase db) throws SQLException {
        var query = QWindowItemSource.query(QWindowItemSource.source().build())
                .select(QWindowItemSource.Rows.ALL).orderBy(QWindowItemSource.Rows.ID.asc()).build();
        List<WindowItemSource> rows = new ArrayList<>();
        SqlSnapshots.assertMatches(db, "src-05-order-items-fallbacks", ds -> withExecutor(ds,
                WindowItemSource.class, executor -> rows.addAll(executor.list(query, Limit.unlimited()))));

        assertThat(rows).isNotEmpty();
        assertThat(rows.stream().map(row -> text(row.id(),
                row.previousQuantity(), row.nextQuantity(), row.previousId(), row.nextId()))
                .toList()).isEqualTo(rows(db, "select id"
                + ", lag(quantity, 1, -8) over (order by id)"
                + ", lead(quantity, 1, -9) over (order by id)"
                + ", lag(id, 1, -5000000000) over (order by id)"
                + ", lead(id, 1, 5000000000) over (order by id)"
                + " from order_items order by id"));
    }

    @TckTest
    void ac_src_05_a_grouped_source_ranks_its_groups_by_the_aggregate_its_window_names(TckDatabase db)
            throws SQLException {
        var feed = QRankedQuantityFeed.query(QRankedQuantitySource.source().build()).select(QRankedQuantityFeed.ALL)
                .orderBy(QRankedQuantityFeed.QUANTITY.asc()).build();
        List<RankedQuantityFeed> rows = new ArrayList<>();
        List<String> sql = SqlSnapshots.assertMatches(db, "src-05-grouped-window", ds -> withExecutor(ds,
                RankedQuantitySource.class, executor -> rows.addAll(executor.list(feed, Limit.unlimited()))));

        assertThat(sql).isNotEmpty();
        assertThat(rows).hasSize(9);
        assertThat(places(rows)).isEqualTo(rows(db, "select quantity, count(id), sum(unit_price),"
                + " rank() over (order by sum(unit_price) desc) from order_items group by quantity order by quantity"));
    }

    // ---- AC-SRC-76

    @TckTest
    void ac_src_76_positional_windows_repeat_and_distributions_keep_status_peers(TckDatabase db)
            throws SQLException {
        var feed = QWindowMoreFeed.query(QWindowMoreSource.source().build()).select(QWindowMoreFeed.ALL)
                .orderBy(QWindowMoreFeed.ID.asc()).build();
        List<WindowMoreFeed> first = new ArrayList<>();
        SqlSnapshots.assertMatches(db, "src-05-more-window-functions", ds -> withExecutor(ds,
                WindowMoreSource.class, executor -> first.addAll(executor.list(feed, Limit.unlimited()))));
        withExecutor(db, WindowMoreSource.class, executor ->
                assertThat(executor.list(feed, Limit.unlimited())).isEqualTo(first));

        List<String> status = rows(db, "select status from orders order by id");
        assertThat(first).hasSize(5_000).hasSameSizeAs(status);
        var peers = IntStream.range(0, first.size()).boxed().collect(groupingBy(status::get,
                mapping(first::get, toList())));
        assertThat(peers.size()).isBetween(2, first.size() - 1);
        for (var group : peers.values()) {
            assertThat(group).extracting(WindowMoreFeed::peerRank).containsOnly(group.get(0).peerRank());
            assertThat(group).extracting(WindowMoreFeed::distribution).containsOnly(group.get(0).distribution());
        }
        assertThat(first).extracting(WindowMoreFeed::bucketNumber).containsOnly(1L, 2L, 3L, 4L, 5L, 6L, 7L);
        assertThat(first).extracting(WindowMoreFeed::secondId)
                .containsOnly(first.get(0).secondId()).doesNotContainNull();
    }

    // ---- AC-SRC-06

    @TckTest
    void ac_src_06_a_top_n_source_over_tied_timestamps_reads_the_rows_its_hand_written_sql_reads(TckDatabase db)
            throws SQLException {
        var feed = topN().build();
        List<RankedSort> rows = new ArrayList<>();
        List<String> sql = SqlSnapshots.assertMatches(db, "src-06-top-n", ds -> withExecutor(ds, RankedSortRow.class,
                executor -> rows.addAll(executor.list(feed, Limit.unlimited()))));

        assertThat(sql).isNotEmpty();
        assertThat(values(rows)).isEqualTo(rows(db, TOP_N_SQL));
        // Every row of a partition ties on the timestamp the window orders by, so the rank of a row is decided by the
        // source key alone: without it appended, the three rows a partition keeps would differ between runs.
        assertThat(rows.stream().collect(groupingBy(RankedSort::sortInt, mapping(RankedSort::sortTs, toSet()))))
                .allSatisfy((partition, timestamps) -> assertThat(timestamps).hasSize(1));
        Set<Integer> partitions = rows.stream().map(RankedSort::sortInt).collect(toSet());
        assertThat(partitions).isNotEmpty();
        assertThat(rows).hasSize(3 * partitions.size());
    }

    @TckTest
    void ac_src_06_a_top_n_source_paged_by_keyset_and_by_primary_key_first_loses_and_repeats_no_row(TckDatabase db) {
        var keyset = topN().keyset().build();
        var twoStep = topN().primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        List<RankedSort> all = new ArrayList<>();
        List<RankedSort> exported = new ArrayList<>();
        List<RankedSort> paged = new ArrayList<>();
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, RankedSortRow.class, executor -> {
            all.addAll(executor.list(keyset, Limit.unlimited()));
            executor.export(keyset, ExportOptions.of(PAGE), page -> page, exported::add);
        }));

        assertThat(all).isNotEmpty();
        assertThat(exported).extracting(RankedSort::id).containsExactlyInAnyOrderElementsOf(ids(all));
        assertThat(values(exported)).isEqualTo(values(all));
        // A second read walks the same rows a page at a time, again through primary-key-first paging: a page that
        // repeated a row of the page before is MQ2205 (R-PAG-14), and every page's rows are compared to the whole
        // read's, so a row lost or repeated between pages fails here.
        int pages = (all.size() + PAGE - 1) / PAGE;
        withExecutor(db, RankedSortRow.class, executor -> {
            for (int page = 0; page < pages; page++) {
                paged.addAll(executor.page(twoStep, PageSpec.of(page, PAGE), CountMode.NO_COUNT).content());
            }
        });

        assertThat(values(paged)).isEqualTo(values(all));
        assertThat(sql).isNotEmpty()
                .allSatisfy(statement -> assertThat(statement).containsIgnoringCase("nullable_sort_rows"));
    }

    /** The top-N read: the first three rows of each partition, ordered by the partition and the rank. */
    private static ModelQuery.Builder<RankedSortRow, Long, RankedSort> topN() {
        SourceQuery<RankedSortRow> source = QRankedSortRow.source()
                .where(f -> f.isNotNull(QRankedSortRow.SORT_INT).isNotNull(QRankedSortRow.SORT_TS)).build();
        return QRankedSort.query(source).select(QRankedSort.ALL)
                .where(f -> f.lte(QRankedSort.RANKING, Long.valueOf(3)))
                .orderBy(QRankedSort.SORT_INT.asc(), QRankedSort.RANKING.asc());
    }

    // ---- helpers

    private static List<Long> ids(List<RankedSort> rows) {
        return rows.stream().map(RankedSort::id).toList();
    }

    /** Every field of {@link WindowFeed} as {@code id} plus its window values, comparable with a hand-written SQL's. */
    private static List<String> windows(List<WindowFeed> rows) {
        return rows.stream().map(row -> text(row.id(), row.rowIndex(), row.idOrder(), row.ranking(), row.denseRanking(),
                row.previousTotal(), row.nextTotal(), row.firstTotal(), row.lastTotal(), row.runningTotal(),
                row.rangeTotal(), row.averageId(), row.smallestTotal(), row.largestTotal(), row.remaining())).toList();
    }

    /** The groups {@link RankedQuantitySource} read: the quantity, its two aggregates and its rank. */
    private static List<String> places(List<RankedQuantityFeed> rows) {
        return rows.stream().map(row -> text(row.quantity(), row.lineCount(), row.revenue(), row.ranking())).toList();
    }

    /** The top-N rows as {@code id|sortInt|ranking} texts, the order the window and the query agree on. */
    private static List<String> values(List<RankedSort> rows) {
        return rows.stream().map(row -> text(row.id(), row.sortInt(), row.ranking())).toList();
    }

    private static String text(Object... values) {
        StringBuilder row = new StringBuilder();
        for (Object value : values) {
            row.append(row.isEmpty() ? "" : "|").append(normalised(value));
        }
        return row.toString();
    }

    /** {@code sql}'s rows, each as its values joined with {@code |} and {@link #normalised}. */
    private static List<String> rows(TckDatabase db, String sql) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = db.getConnection(); Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            int columns = result.getMetaData().getColumnCount();
            while (result.next()) {
                StringBuilder row = new StringBuilder();
                for (int column = 1; column <= columns; column++) {
                    row.append(column == 1 ? "" : "|").append(normalised(result.getObject(column)));
                }
                rows.add(row.toString());
            }
        }
        return rows;
    }

    /** A value as text: a number without a decimal point or trailing zeros, so vendors and types compare alike. */
    private static String normalised(Object value) {
        if (value instanceof Number number) {
            return new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
        }
        return String.valueOf(value);
    }

    private static <E> void withExecutor(TckDatabase db, Class<E> root, Consumer<ModelQueryExecutor<E>> work) {
        withExecutor(JoinTestSupport.dataSource(db), root, work);
    }

    private static <E> void withExecutor(DataSource ds, Class<E> root, Consumer<ModelQueryExecutor<E>> work) {
        withExecutor(ds, root, ModelQueryConfig.defaults(), work);
    }

    private static <E> void withExecutor(DataSource ds, Class<E> root, ModelQueryConfig config,
            Consumer<ModelQueryExecutor<E>> work) {
        try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
            sf.inSession(em -> work.accept(ModelQueryExecutor.create(em, root, config)));
        }
    }

    private static SessionFactory convertedFactory(DataSource ds) {
        var configuration = new Configuration();
        configuration.getProperties().put(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, ds);
        configuration.addAnnotatedClass(OrderEntity.class)
                .addAnnotatedClass(CustomerEntity.class)
                .addAnnotatedClass(OrderItemEntity.class)
                .addAnnotatedClass(LabelEntity.class);
        configuration.addAttributeConverter(Prefix.class, true);
        return configuration.buildSessionFactory();
    }

    public static class Prefix implements AttributeConverter<String, String> {
        @Override
        public String convertToDatabaseColumn(String value) {
            return value == null ? null : "prefix:" + value;
        }

        @Override
        public String convertToEntityAttribute(String value) {
            return value == null ? null : value.substring(7);
        }
    }
}
