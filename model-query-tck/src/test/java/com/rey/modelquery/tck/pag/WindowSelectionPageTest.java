package com.rey.modelquery.tck.pag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Correlated;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Enricher;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.WindowField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.spring.data.ModelQueryRepository;
import com.rey.modelquery.spring.data.ModelQueryRepositoryFactoryBean;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.src.KeyJoinFixture;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.querydsl.EntityPathResolver;
import org.springframework.data.repository.Repository;

/**
 * AC-PAG-27 for a window: a to-many join that only its argument, partition key or order key is read through repeats
 * the primary key as a selected column's does.
 */
class WindowSelectionPageTest {

    @Entity(name = "WindowPageNode")
    @Table(name = "mq_window_page_nodes")
    static class Node {
        @Id
        Long id;
        Long amount;
        Long linkId;
        @ManyToOne(fetch = FetchType.LAZY)
        Node parent;
        @OneToMany(mappedBy = "parent")
        List<Node> children;

        Node() {}

        Node(long id, Long linkId, Node parent) {
            this.id = id;
            this.amount = id * 10;
            this.linkId = linkId;
            this.parent = parent;
        }
    }

    interface NodeRepository extends Repository<Node, Long>, ModelQueryRepository<Node> {}

    record View(Long id, Object value) {}

    record Inner(Long id) {}

    private static final TableField<Node, Node> ROOT = TableField.root(Node.class);
    private static final TableField<Node, Node> CHILDREN = TableField.join(ROOT, "children", JoinType.LEFT);
    private static final OrderedColumnField<View, Node, Long> ID = column(ROOT, "id");
    private static final OrderedColumnField<View, Node, Long> AMOUNT = column(ROOT, "amount");
    private static final OrderedColumnField<View, Node, Long> CHILD_AMOUNT = column(CHILDREN, "amount");
    private static final OrderedColumnField<View, Node, Long> PARENT_AMOUNT =
            column(TableField.join(ROOT, "parent", JoinType.LEFT), "amount");
    private static final EntityJoin<View, Node> LINK = EntityJoin.of("link", Node.class, JoinKind.INNER,
            List.of(EntityJoin.on(column(ROOT, "linkId"), "id")));

    /** Six roots. A LEFT join to the children makes 8 rows, and the INNER link keeps 4 roots of 6 rows. */
    private static List<Node> nodes() {
        var first = new Node(1L, 1L, null);
        var fifth = new Node(5L, 1L, null);
        return List.of(first, fifth, new Node(2L, 1L, first), new Node(3L, 2L, first), new Node(4L, null, first),
                new Node(6L, 99L, fifth));
    }

    private static long roots(boolean linked) {
        var nodes = nodes();
        return nodes.stream().filter(n -> !linked || nodes.stream().anyMatch(l -> l.id.equals(n.linkId))).count();
    }

    private static long joinedRows(boolean linked) {
        var nodes = nodes();
        return nodes.stream().filter(n -> !linked || nodes.stream().anyMatch(l -> l.id.equals(n.linkId)))
                .mapToLong(n -> Math.max(1, nodes.stream().filter(child -> child.parent == n).count())).sum();
    }

    private static OrderedColumnField<View, Node, Long> column(TableField<Node, Node> table, String attribute) {
        return ColumnField.of(View.class, table, attribute, Long.class);
    }

    /** One window per operand position, reading {@code read} there and only the root's id elsewhere. */
    private static Map<String, SelectField<View, ?>> windows(OrderedColumnField<View, Node, Long> read) {
        var windows = new LinkedHashMap<String, SelectField<View, ?>>();
        windows.put("argument", max(read));
        windows.put("expression argument", max(Expr.coalesce(read, 0L)));
        windows.put("lag argument", window(WindowFunction.LAG, read, List.of(), ID));
        windows.put("partition key", window(WindowFunction.ROW_NUMBER, null, List.of(read), ID));
        windows.put("order key", window(WindowFunction.ROW_NUMBER, null, List.of(), read));
        return windows;
    }

    /** The two windows whose default is {@code read}. */
    private static Map<String, SelectField<View, ?>> defaults(OrderedColumnField<View, Node, Long> read) {
        return Map.of("lag default", window(WindowFunction.LAG, ID, List.of(), ID).withFallback(read),
                "lead default", window(WindowFunction.LEAD, ID, List.of(), ID).withFallback(read));
    }

    private static WindowField<View, Long> max(SelectField<View, Long> argument) {
        return WindowField.of(View.class, WindowFunction.MAX, Long.class, argument, List.of(ID), List.of(),
                WindowFrame.NONE);
    }

    private static WindowField<View, Long> window(WindowFunction function, SelectField<View, Long> argument,
            List<SelectField<View, ?>> partitionBy, OrderedColumnField<View, Node, Long> order) {
        return WindowField.of(View.class, function, Long.class, argument, partitionBy, List.of(order.asc()),
                WindowFrame.NONE);
    }

    private static ModelQuery.Builder<Node, Long, View> selecting(SelectField<View, ?> value, boolean linked) {
        var query = ModelQuery.builder(ROOT, row -> new View(row.get(ID), row.get(value)))
                .select(SelectSet.of(ID, value)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc());
        return linked ? query.joinEntity(LINK) : query;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_pag_27_key_paging_and_export_over_a_window_reading_a_to_many_join_throw_mq2204(TckTarget target)
            throws SQLException {
        withNodes(target, (session, sql) -> {
            var x = ModelQueryExecutor.create(session, Node.class, ModelQueryConfig.defaults());
            var softly = new SoftAssertions();
            for (boolean linked : List.of(false, true)) {
                windows(CHILD_AMOUNT).forEach((operand, window) -> {
                    var label = operand + (linked ? " beside an INNER entity join" : "");
                    var plain = selecting(window, linked).build();
                    var keyset = selecting(window, linked).keyset().build();
                    var keyFirst = selecting(window, linked).primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0))
                            .build();
                    refused(softly, label, "keyset paging", () -> x.page(keyset, KeysetSpec.first(2)));
                    refused(softly, label, "primary-key-first paging",
                            () -> x.page(keyFirst, PageSpec.of(1, 2), CountMode.COUNT));
                    refused(softly, label, "offset export",
                            () -> x.export(plain, ExportOptions.of(2), Function.identity(), row -> {}));
                    refused(softly, label, "keyset paging",
                            () -> x.export(keyset, ExportOptions.of(2), Function.identity(), row -> {}));
                    softly.assertThat(sql).as("%s: refused before any query runs", label).isEmpty();
                    sql.clear();
                });
            }
            softly.assertAll();
        });
    }

    private static void refused(SoftAssertions softly, String label, String operation, ThrowingCallable call) {
        softly.assertThatThrownBy(call).as(label + ", " + operation)
                .isInstanceOf(ModelQueryExecutionException.class)
                .hasMessageStartingWith("MQ2204: View: " + operation + " reads a column of a window through the "
                        + "to-many join Node.children");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_pag_27_every_count_over_a_window_reading_a_to_many_join_counts_its_rows(TckTarget target)
            throws SQLException {
        assertThat(List.of(roots(false), joinedRows(false), roots(true), joinedRows(true)))
                .as("the join repeats a root").containsExactly(6L, 8L, 4L, 6L);
        withNodes(target, (session, sql) -> {
            var x = ModelQueryExecutor.create(session, Node.class, ModelQueryConfig.defaults());
            var repository = repository(session);
            var softly = new SoftAssertions();
            for (boolean linked : List.of(false, true)) {
                windows(CHILD_AMOUNT).forEach((operand, window) -> {
                    var label = operand + (linked ? " beside an INNER entity join" : "");
                    var query = selecting(window, linked).build();
                    long rows = joinedRows(linked);
                    softly.assertThat(x.list(query, Limit.unlimited())).as(label).hasSize((int) rows);
                    softly.assertThat(x.count(query)).as(label + ", count").isEqualTo(rows);
                    softly.assertThat(x.page(query, PageSpec.of(0, 3), CountMode.COUNT).total())
                            .as(label + ", page").hasValue(rows);
                    softly.assertThat(x.page(query, PageSpec.of(0, 3), CountMode.ONLY_COUNT).total())
                            .as(label + ", count-only page").hasValue(rows);
                    softly.assertThat(repository.findPage(query, PageRequest.of(0, 3), CountMode.COUNT)
                            .getTotalElements()).as(label + ", findPage").isEqualTo(rows);
                    sql.clear();
                    softly.assertThat(x.page(query, PageSpec.of(0, 3), CountMode.INLINE_COUNT).total())
                            .as(label + ", inline total").hasValue(rows);
                    softly.assertThat(sql).as(label + ", inline total")
                            .satisfiesExactly(only -> assertThat(only).contains("count(1) over()"));
                });
            }
            softly.assertAll();
        });
    }

    /** Fetch work, byKeys and one all need a unique key (R-PAG-26). */
    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_pag_27_a_key_repeated_by_a_window_s_to_many_join_is_refused_as_a_selected_column_s(TckTarget target)
            throws SQLException {
        withNodes(target, (session, sql) -> {
            var x = ModelQueryExecutor.create(session, Node.class, ModelQueryConfig.defaults());
            var fields = windows(CHILD_AMOUNT);
            fields.put("column", CHILD_AMOUNT);
            var softly = new SoftAssertions();
            fields.forEach((label, field) -> {
                var query = selecting(field, false).build();
                var plan = FetchPlan.of(query.select()).enrich(Enricher.of(rows -> {
                    throw new AssertionError("repeated keys must be refused before enrichment");
                }));
                var enriched = selecting(field, false).fetch(plan).build();
                for (ThrowingCallable call : List.<ThrowingCallable>of(() -> x.byKeys(query, List.of(1L)),
                        () -> x.one(query, 1L), () -> x.list(enriched, Limit.unlimited()))) {
                    softly.assertThatThrownBy(call).as(label)
                            .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ2213))
                            .hasMessageStartingWith("MQ2213: ");
                }
            });
            softly.assertAll();
        });
    }

    /**
     * A window over the root, a to-one path or a correlated value is no to-many selection, so nothing is refused and
     * a to-many join only a filter or a customizer makes counts as before. This holds without the rule for windows.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_pag_27_a_window_reading_no_to_many_join_pages_exports_and_counts_the_roots(TckTarget target)
            throws SQLException {
        var windows = new LinkedHashMap<String, SelectField<View, ?>>();
        for (var read : List.of(AMOUNT, PARENT_AMOUNT)) {
            windows(read).forEach((operand, window) -> windows.put(operand + " " + read.path(), window));
            defaults(read).forEach((operand, window) -> windows.put(operand + " " + read.path(), window));
        }
        // The sub-query's own to-many join repeats its rows, never the enclosing statement's.
        var innerAmount = ColumnField.of(Inner.class, CHILDREN, "amount", Long.class);
        var innerId = ColumnField.of(Inner.class, ROOT, "id", Long.class);
        windows.put("correlated argument", max(Correlated.max(View.class, SubSelect.of(innerAmount),
                (f, outer) -> f.compare(innerId, Op.EQ, outer.column(ID)))));
        var ids = nodes().stream().map(n -> n.id).sorted().toList();
        withNodes(target, (session, sql) -> {
            var x = ModelQueryExecutor.create(session, Node.class, ModelQueryConfig.defaults());
            windows.forEach((label, window) -> {
                var filtered = selecting(window, false)
                        .where(f -> f.or(o -> o.gt(ID, 0L), o -> o.gt(CHILD_AMOUNT, 0L)));
                sql.clear();
                assertThat(x.count(filtered.build())).as(label).isEqualTo(ids.size());
                assertThat(sql).as(label).singleElement().asString().doesNotContain("distinct");
                assertThat(x.page(filtered.build(), PageSpec.of(0, 3), CountMode.INLINE_COUNT).total()).as(label)
                        .hasValue(ids.size());

                var exported = new ArrayList<View>();
                x.export(filtered.build(), ExportOptions.of(2), Function.identity(), exported::add);
                assertThat(exported).as(label).extracting(View::id).isEqualTo(ids);
                var keyset = filtered.keyset().build();
                var byKeyset = new ArrayList<View>();
                x.export(keyset, ExportOptions.of(2), Function.identity(), byKeyset::add);
                assertThat(byKeyset).as(label).extracting(View::id).isEqualTo(ids);
                assertThat(x.page(keyset, KeysetSpec.first(4)).content()).as(label).extracting(View::id)
                        .isEqualTo(ids.subList(0, 4));

                var keyFirst = selecting(window, false).primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
                assertThat(x.page(keyFirst, PageSpec.of(1, 2), CountMode.COUNT).content()).as(label)
                        .extracting(View::id).isEqualTo(ids.subList(2, 4));

                var customized = selecting(window, false).customize((spec, joins, query, cb, phase) ->
                        query.getRoots().iterator().next().join("children", JoinType.LEFT)).build();
                sql.clear();
                assertThat(x.count(customized)).as(label).isEqualTo(ids.size());
                assertThat(sql).as(label).singleElement().asString().contains("count(distinct ");
            });
        });
    }

    /** So no {@code lag} or {@code lead} default reads one: a path through a collection has no known mapping. */
    @Test
    void ac_pag_27_a_window_default_through_a_to_many_join_is_refused_at_definition() {
        for (var function : List.of(WindowFunction.LAG, WindowFunction.LEAD)) {
            var window = window(function, ID, List.of(), ID);
            assertThatThrownBy(() -> window.withFallback(CHILD_AMOUNT)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(function + ": invalid fallback field");
        }
    }

    /** A lift through a to-many join is refused inside a window as it is as a bare correlated value (R-FLT-27). */
    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_pag_27_a_correlated_value_lifting_a_to_many_column_is_mq1311_inside_a_window_too(TckTarget target)
            throws SQLException {
        var innerId = ColumnField.of(Inner.class, ROOT, "id", Long.class);
        var lifting = Correlated.max(View.class, SubSelect.of(innerId),
                (f, outer) -> f.compare(innerId, Op.EQ, outer.column(CHILD_AMOUNT)));
        withNodes(target, (session, sql) -> {
            var x = ModelQueryExecutor.create(session, Node.class, ModelQueryConfig.defaults());
            for (SelectField<View, ?> field : List.of(lifting, max(lifting))) {
                assertThatThrownBy(() -> x.count(selecting(field, false).build()))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1311));
            }
            assertThat(sql).isEmpty();
        });
    }

    // ---- support

    static Stream<TckTarget> targets() {
        return TckTarget.selected().stream();
    }

    @FunctionalInterface
    private interface Work {
        void run(Session session, List<String> sql);
    }

    private static void withNodes(TckTarget target, Work work) throws SQLException {
        var sql = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(JoinTestSupport.dataSource(scratch.database()), statement -> {
                    sql.add(statement);
                    return statement;
                }, Node.class)) {
            factory.inTransaction(session -> nodes().forEach(session::persist));
            factory.inTransaction(session -> {
                sql.clear();
                work.run(session, sql);
            });
        }
    }

    private static NodeRepository repository(Session session) {
        var beans = new DefaultListableBeanFactory();
        var bean = new ModelQueryRepositoryFactoryBean<NodeRepository, Node, Long>(NodeRepository.class);
        bean.setEntityManager(session);
        bean.setBeanFactory(beans);
        bean.setEntityPathResolver(beans.getBeanProvider(EntityPathResolver.class));
        bean.afterPropertiesSet();
        return bean.getObject();
    }
}
