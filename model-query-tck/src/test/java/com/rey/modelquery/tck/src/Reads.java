package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.CountJoins;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.LongStream;
import org.assertj.core.api.SoftAssertions;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;

/**
 * The reads of {@code root}, {@code key} its id in native SQL; the paged ones take {@code from} to {@code to}, and
 * {@code mapped} are the entities the fixture's factory doesn't map.
 */
record Reads<E>(Class<E> type, TableField<E, E> root, OrderedColumnField<Object, E, Long> id, String key,
        long from, long to, Class<?>... mapped) {

    static final int PAGE = 7;

    /** {@code sql}'s rows where {@code condition}, which {@code where} says, by every read. */
    @SuppressWarnings("unchecked")
    void assertEvery(TckDatabase db, SoftAssertions soft, List<SelectField<Object, ?>> select,
            UnaryOperator<Filters<Object>> where, String condition, String sql) throws SQLException {
        String whole = sql + " where " + condition;
        List<String> all = SourceJoinExecutionTest.rows(db, whole + " order by " + key);
        String window = whole + " and " + key + " between " + from + " and " + to + " order by " + key;
        List<String> rows = SourceJoinExecutionTest.rows(db, window);
        assertThat(rows).as(window).hasSizeGreaterThan(PAGE);
        Supplier<ModelQuery.Builder<E, Long, Object>> builder = () -> ModelQuery.builder(root,
                        row -> (Object) SourceJoinExecutionTest.text(select.stream().map(row::get).toArray()))
                .select(SelectSet.of(select.toArray(SelectField[]::new))).primaryKey(PrimaryKey.of(id))
                .orderBy(id.asc());
        var every = builder.get().where(where).build();
        assertCountJoins(db, every, mapped);
        try (var sf = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db), mapped)) {
            sf.inSession(em -> {
                var x = ModelQueryExecutor.create(em, type, ModelQueryConfig.defaults());
                soft.assertThat(x.list(every, Limit.unlimited())).as("list of %s", whole).isEqualTo(all);
                soft.assertThat(x.count(every)).as("count of %s", whole).isEqualTo(all.size());
                assertPaged(x, soft, () -> builder.get().where(f -> where.apply(f).gte(id, from).lte(id, to)),
                        rows, LongStream.rangeClosed(from, to).boxed().toList(), PAGE, true, window);
            });
        }
    }

    /**
     * A count, the second page by every {@link CountMode}, both keyset walks, each export and the reads by {@code keys}
     * of the queries {@code builder} starts return {@code rows}, in pages of {@code size}. Unless
     * {@code keyset}, the keyset reads are {@code MQ4016} instead, whichever page is asked for (R-VND-26).
     */
    static <E> void assertPaged(ModelQueryExecutor<E> x, SoftAssertions soft,
            Supplier<ModelQuery.Builder<E, Long, Object>> builder, List<?> rows, List<Long> keys, int size,
            boolean keyset, String shape) {
        var plain = builder.get().build();
        var keyFirst = builder.get().primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0L)).build();
        var walked = builder.get().keyset().build();
        soft.assertThat(x.count(plain)).as("count of %s", shape).isEqualTo(rows.size());
        for (var query : List.of(plain, keyFirst)) {
            for (var mode : CountMode.values()) {
                var page = x.page(query, PageSpec.of(1, size), mode);
                if (mode == CountMode.ONLY_COUNT) {
                    soft.assertThat(page.total()).as("%s of %s", mode, shape).hasValue(rows.size());
                    continue;
                }
                soft.assertThat((List<?>) page.content()).as("%s of %s", mode, shape)
                        .isEqualTo(rows.subList(Math.min(size, rows.size()), Math.min(2 * size, rows.size())));
                if (mode == CountMode.COUNT || mode == CountMode.INLINE_COUNT) {
                    soft.assertThat(page.total()).as("%s of %s", mode, shape).hasValue(rows.size());
                }
            }
        }
        for (boolean forward : new boolean[] {true, false}) {
            if (keyset) {
                soft.assertThat((List<?>) keysetPages(x, walked, forward, size))
                        .as("keyset, forward %s, of %s", forward, shape).isEqualTo(rows);
            } else {
                assertRefused(soft, "keyset, forward %s, of %s".formatted(forward, shape),
                        () -> keysetPages(x, walked, forward, size));
            }
        }
        for (var query : List.of(plain, keyFirst, walked)) {
            var exported = new ArrayList<Object>();
            if (query == walked && !keyset) {
                assertRefused(soft, "keyset export of " + shape,
                        () -> x.export(walked, ExportOptions.of(size), page -> page, exported::add));
                continue;
            }
            x.export(query, ExportOptions.of(size), page -> page, exported::add);
            soft.assertThat((List<?>) exported).as("export of %s", shape).isEqualTo(rows);
        }
        soft.assertThat(List.<Object>copyOf(x.byKeys(plain, keys).values())).as("byKeys of %s", shape)
                .containsExactlyInAnyOrderElementsOf(rows);
        soft.assertThat(x.first(plain)).as("first of %s", shape).isEqualTo(rows.stream().findFirst());
    }

    /** Every read of the query {@code builder} starts, by name, where a refused query's is refused too. */
    static <E> Map<String, Supplier<Object>> refusable(ModelQueryExecutor<E> x,
            Supplier<ModelQuery.Builder<E, Long, Object>> builder, List<Long> keys, int size) {
        var plain = builder.get().build();
        var keyFirst = builder.get().primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0L)).build();
        var walked = builder.get().keyset().build();
        var reads = new LinkedHashMap<String, Supplier<Object>>();
        reads.put("list", () -> x.list(plain, Limit.unlimited()));
        reads.put("first", () -> x.first(plain));
        reads.put("count only", () -> x.count(plain));
        reads.put("byKeys", () -> x.byKeys(plain, keys));
        Map.of("plain", plain, "key first", keyFirst).forEach((name, query) -> {
            for (var mode : CountMode.values()) {
                reads.put(mode == CountMode.ONLY_COUNT ? name + " page, count only" : name + " page, " + mode, () -> {
                    var page = x.page(query, PageSpec.of(1, size), mode);
                    return mode == CountMode.ONLY_COUNT ? page.total().getAsLong() : page.content();
                });
            }
        });
        reads.put("keyset", () -> keysetPages(x, walked, true, size));
        reads.put("keyset back", () -> keysetPages(x, walked, false, size));
        Map.of("export", plain, "key-first export", keyFirst, "keyset export", walked).forEach((name, query) ->
                reads.put(name, () -> {
                    var exported = new ArrayList<Object>();
                    x.export(query, ExportOptions.of(size), page -> page, exported::add);
                    return exported;
                }));
        return reads;
    }

    private static void assertRefused(SoftAssertions soft, String read, ThrowingCallable call) {
        soft.assertThatThrownBy(call).as(read).isExactlyInstanceOf(ModelQueryConfigurationException.class)
                .hasMessageContaining(MqCode.MQ4016.name());
    }

    /** A keyset walk's rows from the first page on, or from the last page back, in the query's order. */
    static <E> List<Object> keysetPages(ModelQueryExecutor<E> x, ModelQuery<E, Long, Object> query, boolean forward,
            int size) {
        var rows = new ArrayList<Object>();
        Optional<KeysetSpec> next = Optional.of(forward ? KeysetSpec.first(size) : KeysetSpec.last(size));
        while (next.isPresent()) {
            var page = x.page(query, next.get());
            rows.addAll(forward ? rows.size() : 0, page.content());
            next = forward ? page.nextCursor().map(cursor -> KeysetSpec.after(cursor, size))
                    : page.previousCursor().map(cursor -> KeysetSpec.before(cursor, size));
        }
        return rows;
    }

    /** The count that a treated root would take keeps these joins too, since a treat changes none of them. */
    static void assertCountJoins(TckDatabase db, ModelQuery<?, ?, ?> query, Class<?>... mapped) {
        try (var sf = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db), mapped)) {
            CountJoins.assertAsListed(sf, query);
        }
    }
}
