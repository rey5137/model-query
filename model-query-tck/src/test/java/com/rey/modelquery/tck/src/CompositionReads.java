package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.fch.FetchTestSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.hibernate.SessionFactory;

/** Compare every admitted read of a source composition with the same independent, ordered SQL result (R-SRC-12). */
final class CompositionReads implements AutoCloseable {

    static final int SIZE = 2;

    private final TckDatabase db;
    private final SessionFactory factory;
    private final List<String> sql = new ArrayList<>();

    CompositionReads(TckDatabase db) {
        this.db = db;
        var ds = ProxyDataSourceBuilder.create(JoinTestSupport.dataSource(db))
                .afterQuery((info, queries) -> queries.forEach(query -> sql.add(query.getQuery()))).build();
        factory = JoinTestSupport.sessionFactory(ds);
    }

    @Override
    public void close() {
        factory.close();
    }

    @FunctionalInterface
    interface Read<M> {
        M read(ResultSet result) throws SQLException;
    }

    <M> List<M> rows(String statement, Read<M> read) throws SQLException {
        var expected = new ArrayList<M>();
        try (var jdbc = db.getConnection(); var s = jdbc.createStatement(); var r = s.executeQuery(statement)) {
            while (r.next()) {
                expected.add(read.read(r));
            }
        }
        assertThat(expected).as(statement).hasSizeGreaterThan(SIZE);
        return expected;
    }

    <E> void withExecutor(Class<E> root, ModelQueryConfig config, Consumer<ModelQueryExecutor<E>> work) {
        factory.inTransaction(em -> work.accept(ModelQueryExecutor.create(em, root, config)));
    }

    <E, K, M> void keyed(Class<E> root, ModelQuery.Builder<E, K, M> builder, List<M> expected, Function<M, K> key) {
        var query = builder.build();
        var seek = builder.keyset().build();
        var pk = builder.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        withExecutor(root, ModelQueryConfig.defaults(), executor -> {
            content(executor, query, expected);
            assertThat(export(executor, query, expected.size())).isEqualTo(expected);
            keyset(executor, seek, expected);
            for (boolean back : List.of(false, true)) {
                assertThat(offset(executor, pk, expected.size(), CountMode.NO_COUNT, back)).isEqualTo(expected);
            }
            assertThat(offset(executor, pk, expected.size(), CountMode.INLINE_COUNT, false))
                    .isEqualTo(expected);
            assertThat(export(executor, seek, expected.size())).isEqualTo(expected);
            assertThat(export(executor, pk, expected.size())).isEqualTo(expected);
        });
        lookups(root, query, expected, key);
    }

    <E, M> void content(ModelQueryExecutor<E> executor, ModelQuery<E, ?, M> query, List<M> expected) {
        assertThat(executor.list(query, Limit.unlimited())).isEqualTo(expected);
        assertThat(executor.count(query)).isEqualTo(expected.size());
        for (var mode : List.of(CountMode.NO_COUNT, CountMode.COUNT, CountMode.INLINE_COUNT)) {
            assertThat(offset(executor, query, expected.size(), mode, false)).as(mode.name()).isEqualTo(expected);
        }
        if (query.fetch().isPresent()) {
            sql.clear();
            assertThatThrownBy(() -> executor.stream(query, Limit.unlimited(), Stream::toList))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2605));
            assertThat(sql).isEmpty();
        } else {
            List<M> streamed = executor.stream(query, Limit.unlimited(), Stream::toList);
            assertThat(streamed).isEqualTo(expected);
        }
    }

    <E, K, M> void lookups(Class<E> root, ModelQuery<E, K, M> query, List<M> expected, Function<M, K> key) {
        var keys = expected.stream().map(key).toList();
        var chunked = ModelQueryConfig.defaults().vendorProfiles(List.of(FetchTestSupport.limited(db, SIZE)));
        withExecutor(root, chunked, executor -> {
            assertThat(executor.one(query, keys.get(0))).contains(expected.get(0));
            sql.clear();
            var matches = executor.byKeys(query, keys);
            assertThat(matches).hasSize(keys.size());
            assertThat(keys.stream().map(matches::get).toList()).isEqualTo(expected);
            assertThat(parents()).hasSize((keys.size() + SIZE - 1) / SIZE);
        });
    }

    private List<String> parents() {
        // Only the child plan joins customers. Its statements cannot stand in for a parent read.
        return sql.stream().map(s -> s.toLowerCase(Locale.ROOT)).filter(s -> !s.contains("customers")).toList();
    }

    private <E, M> List<M> offset(ModelQueryExecutor<E> executor, ModelQuery<E, ?, M> query, int size,
            CountMode mode, boolean back) {
        var rows = new ArrayList<M>();
        int last = (size - 1) / SIZE * SIZE;
        for (int i = 0; i <= last; i += SIZE) {
            int start = back ? last - i : i;
            var content = page(executor, query, size, mode, start);
            rows.addAll(back ? 0 : rows.size(), content);
        }
        return rows;
    }

    <E, M> List<M> page(ModelQueryExecutor<E> executor, ModelQuery<E, ?, M> query, int size, CountMode mode,
            int start) {
        sql.clear();
        var page = executor.page(query, PageSpec.ofOffset(start, SIZE), mode);
        if (mode == CountMode.INLINE_COUNT) {
            assertParentReads(mode, query.primaryKeyFirst().isPresent() && start > 0 ? 2 : 1);
        }
        if (mode != CountMode.NO_COUNT) {
            assertThat(page.total()).hasValue(size);
        }
        assertThat(page.content()).hasSize(Math.min(SIZE, size - start));
        assertThat(page.hasNext()).isEqualTo(start + SIZE < size);
        return page.content();
    }

    void assertParentReads(CountMode mode, int count) {
        var statements = parents();
        assertThat(statements).hasSize(count);
        String window = "count\\([^)]*\\) over";
        if (mode == CountMode.INLINE_COUNT) {
            assertThat(statements.get(0)).containsPattern(window);
        } else {
            assertThat(statements.get(0)).doesNotContainPattern(window);
        }
        if (count == 2) {
            assertThat(statements.get(1)).doesNotContainPattern(window);
        }
    }

    static <E, M> void keyset(ModelQueryExecutor<E> executor, ModelQuery<E, ?, M> query, List<M> expected) {
        var page = executor.page(query, KeysetSpec.first(SIZE));
        var rows = new ArrayList<>(page.content());
        for (int i = SIZE; i < expected.size(); i += SIZE) {
            assertThat(page.hasNext()).isTrue();
            page = executor.page(query, KeysetSpec.after(page.nextCursor().orElseThrow(), SIZE));
            rows.addAll(page.content());
        }
        assertThat(page.hasNext()).isFalse();
        assertThat(rows).isEqualTo(expected);
        rows.clear();
        rows.addAll(page.content());
        for (int i = SIZE; i < expected.size(); i += SIZE) {
            assertThat(page.hasPrevious()).isTrue();
            page = executor.page(query, KeysetSpec.before(page.previousCursor().orElseThrow(), SIZE));
            rows.addAll(0, page.content());
        }
        assertThat(page.hasPrevious()).isFalse();
        assertThat(rows).isEqualTo(expected);
    }

    static <E, M> List<M> export(ModelQueryExecutor<E> executor, ModelQuery<E, ?, M> query, int size) {
        var rows = new ArrayList<M>();
        executor.export(query, ExportOptions.of(SIZE), page -> page, row -> {
            assertThat(rows.size()).isLessThan(size);
            rows.add(row);
        });
        return rows;
    }
}
