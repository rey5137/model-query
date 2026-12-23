package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CommonAbstractCriteria;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.persistence.metamodel.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;

/** Statement-specific sites are checked without building or running a Criteria statement (R-VND-26). */
class TreatSitesTest {

    static class Payment {}
    static class Card extends Payment {}
    static class Bank extends Payment {}
    static class View {}
    static class Source {}

    private static final TableField<Payment, Payment> ROOT = TableField.root(Payment.class);
    private static final ColumnField<View, Payment, Long> ID = ColumnField.of(View.class, ROOT, "id", Long.class);
    private static final ColumnField<View, Payment, String> STATUS =
            ColumnField.of(View.class, ROOT, "status", String.class);
    private static final ColumnField<View, Card, String> NUMBER =
            ColumnField.of(View.class, ROOT.treat(Card.class), "number", String.class);
    private static final ColumnField<View, Card, String> NUMBER2 =
            ColumnField.of(View.class, ROOT.treat(Card.class), "number", String.class);

    @Test
    void ac_vnd_17_each_read_keeps_its_statement_and_enclosing_uses() {
        var query = ModelQuery.builder(ROOT, row -> new View())
                .select(SelectSet.of(ID, Expr.coalesce(NUMBER, "unknown")))
                .orderBy(NUMBER.asc())
                .where(f -> f.or(a -> a.not(n -> n.isNull(NUMBER)), a -> a.eq(ID, 1L))).build();
        var sites = sites(query, StatementShape.CONTENT, false);
        // An order key is selected too (R-QRY-04), so it reads in the select list as well.
        assertThat(sites).containsExactly(
                site(StatementShape.CONTENT, true, TreatUse.SELECT, TreatUse.EXPRESSION),
                site(StatementShape.CONTENT, true, TreatUse.SELECT),
                site(StatementShape.CONTENT, true, TreatUse.ORDER),
                site(StatementShape.CONTENT, true, TreatUse.NULL_TEST, TreatUse.NEGATED, TreatUse.DISJUNCTION));
        assertThatThrownBy(sites::clear).isExactlyInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void ac_col_52_count_sites_drop_selection_and_order_but_keep_predicates() {
        var selected = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, NUMBER))
                .orderBy(NUMBER.asc()).build();
        assertThat(sites(selected, StatementShape.COUNT, false)).isEmpty();
        var filtered = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, NUMBER))
                .orderBy(NUMBER.asc()).where(f -> f.not(n -> n.isNotNull(NUMBER))).build();
        assertThat(sites(filtered, StatementShape.COUNT, false)).containsExactly(
                site(StatementShape.COUNT, true, TreatUse.NULL_TEST, TreatUse.NEGATED));
    }

    @Test
    void ac_vnd_17_a_custom_predicate_reports_no_site_so_its_treated_reads_are_refused_at_render() {
        // add(...) records no column, so it can't report even the null-accepting set: JoinContext refuses (D-156).
        var custom = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                .where(f -> f.add((ctx, cb) -> cb.conjunction()).add("card", (ctx, cb) -> cb.conjunction()))
                .build();
        for (var shape : List.of(StatementShape.CONTENT, StatementShape.COUNT)) {
            assertThat(sites(custom, shape, false)).isEmpty();
        }
        var beside = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                .where(f -> f.or(a -> a.add((ctx, cb) -> cb.conjunction()), b -> b.eq(NUMBER, "1"))).build();
        assertThat(sites(beside, StatementShape.COUNT, false)).containsExactly(
                site(StatementShape.COUNT, true, TreatUse.PREDICATE, TreatUse.DISJUNCTION));
    }

    @Test
    void ac_vnd_17_ne_and_not_in_carry_their_is_null_branch_as_null_test_and_disjunction() {
        for (var shape : List.of(StatementShape.CONTENT, StatementShape.COUNT)) {
            var ne = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                    .where(f -> f.ne(NUMBER, "1")).build();
            assertThat(sites(ne, shape, false)).containsExactly(
                    site(shape, true, TreatUse.PREDICATE, TreatUse.NULL_TEST, TreatUse.DISJUNCTION));
            var notIn = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                    .where(f -> f.not(n -> n.notIn(NUMBER, List.of("1", "2")))).build();
            assertThat(sites(notIn, shape, false)).containsExactly(site(shape, true, TreatUse.PREDICATE,
                    TreatUse.NULL_TEST, TreatUse.DISJUNCTION, TreatUse.NEGATED));
            var eq = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                    .where(f -> f.not(n -> n.eq(NUMBER, "1"))).build();
            assertThat(sites(eq, shape, false)).containsExactly(
                    site(shape, true, TreatUse.PREDICATE, TreatUse.NEGATED));
        }
    }

    @Test
    void ac_vnd_17_null_safe_equality_sites_follow_the_sql_each_form_renders() {
        for (var shape : List.of(StatementShape.CONTENT, StatementShape.COUNT)) {
            var distinct = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                    .where(f -> f.distinctFrom(NUMBER, "1")).build();
            assertThat(sites(distinct, shape, false)).containsExactly(
                    site(shape, true, TreatUse.PREDICATE, TreatUse.NULL_TEST, TreatUse.DISJUNCTION));
            var negatedDistinct = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                    .where(f -> f.not(n -> n.distinctFrom(NUMBER, "1"))).build();
            var negatedNe = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                    .where(f -> f.not(n -> n.ne(NUMBER, "1"))).build();
            assertThat(sites(negatedDistinct, shape, false)).isEqualTo(sites(negatedNe, shape, false))
                    .containsExactly(site(shape, true, TreatUse.PREDICATE, TreatUse.NULL_TEST,
                            TreatUse.DISJUNCTION, TreatUse.NEGATED));
            var same = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                    .where(f -> f.notDistinctFrom(NUMBER, "1")).build();
            assertThat(sites(same, shape, false)).containsExactly(
                    site(shape, true, TreatUse.PREDICATE, TreatUse.NULL_TEST));
            var sameNull = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                    .where(f -> f.notDistinctFrom(NUMBER, (String) null)).build();
            var isNull = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                    .where(f -> f.isNull(NUMBER)).build();
            assertThat(sites(sameNull, shape, false)).isEqualTo(sites(isNull, shape, false))
                    .containsExactly(site(shape, true, TreatUse.NULL_TEST));
            var distinctNull = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                    .where(f -> f.distinctFrom(NUMBER, (String) null)).build();
            assertThat(sites(distinctNull, shape, false)).containsExactly(site(shape, true, TreatUse.NULL_TEST));
            var column = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                    .where(f -> f.notDistinctFromColumn(NUMBER, NUMBER2).distinctFromColumn(NUMBER, NUMBER2)).build();
            assertThat(sites(column, shape, false)).containsExactly(site(shape, true, TreatUse.PREDICATE,
                    TreatUse.NULL_TEST, TreatUse.DISJUNCTION));
        }
    }

    @Test
    void ac_vnd_17_later_keyset_pages_are_checked_before_the_first_page() {
        var query = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, NUMBER))
                .primaryKey(PrimaryKey.of(ID)).orderBy(NUMBER.asc().nullsLast()).keyset().build();
        var sites = sites(query, StatementShape.CONTENT, true);
        assertThat(sites).contains(
                site(StatementShape.CONTENT, true, TreatUse.NULL_TEST),
                site(StatementShape.CONTENT, true, TreatUse.PREDICATE, TreatUse.DISJUNCTION),
                site(StatementShape.CONTENT, true, TreatUse.PREDICATE, TreatUse.DISJUNCTION, TreatUse.NULL_TEST));
        assertThat(sites(query, StatementShape.CONTENT, false)).doesNotContain(
                site(StatementShape.CONTENT, true, TreatUse.NULL_TEST),
                site(StatementShape.CONTENT, true, TreatUse.PREDICATE, TreatUse.DISJUNCTION));
        // Without an explicit precedence a NULL key is MQ2202, so no page resumes after one.
        var defaultNulls = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, NUMBER))
                .primaryKey(PrimaryKey.of(ID)).orderBy(NUMBER.asc()).keyset().build();
        assertThat(sites(defaultNulls, StatementShape.CONTENT, true))
                .contains(site(StatementShape.CONTENT, true, TreatUse.PREDICATE, TreatUse.DISJUNCTION))
                .doesNotContain(site(StatementShape.CONTENT, true, TreatUse.NULL_TEST),
                        site(StatementShape.CONTENT, true, TreatUse.PREDICATE, TreatUse.DISJUNCTION,
                                TreatUse.NULL_TEST));
    }

    @Test
    void ac_vnd_17_a_primary_key_tie_breaker_is_an_order_key_and_a_later_page_key() {
        var query = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(STATUS))
                .primaryKey(PrimaryKey.of(NUMBER)).orderBy(STATUS.asc()).keyset().build();
        assertThat(sites(query, StatementShape.CONTENT, true)).containsExactly(
                site(StatementShape.CONTENT, true, TreatUse.SELECT),
                site(StatementShape.CONTENT, true, TreatUse.ORDER),
                site(StatementShape.CONTENT, true, TreatUse.PREDICATE, TreatUse.DISJUNCTION));
        assertThat(sites(query, StatementShape.CONTENT, false)).containsExactly(
                site(StatementShape.CONTENT, true, TreatUse.SELECT),
                site(StatementShape.CONTENT, true, TreatUse.ORDER));
        // A key the order already holds is not appended again.
        var ordered = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(STATUS))
                .primaryKey(PrimaryKey.of(NUMBER)).orderBy(NUMBER.desc()).keyset().build();
        assertThat(sites(ordered, StatementShape.CONTENT, true)).containsExactly(
                site(StatementShape.CONTENT, true, TreatUse.SELECT),
                site(StatementShape.CONTENT, true, TreatUse.ORDER),
                site(StatementShape.CONTENT, true, TreatUse.PREDICATE, TreatUse.DISJUNCTION));
    }

    @Test
    void ac_vnd_17_a_correlated_value_reads_its_own_root_unanchored() {
        var innerId = ColumnField.of(Source.class, ROOT, "id", Long.class);
        var innerStatus = ColumnField.of(Source.class, ROOT, "status", String.class);
        var innerNumber = ColumnField.of(Source.class, ROOT.treat(Card.class), "number", String.class);
        var rows = SubSelect.of(innerId).where(f -> f.isNull(innerNumber));
        var count = Correlated.count(View.class, rows,
                (s, outer) -> s.compare(innerStatus, Op.EQ, outer.column(STATUS)));
        var query = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, count)).build();
        assertThat(sites(query, StatementShape.CONTENT, false)).containsExactly(
                site(StatementShape.CONTENT, false, TreatUse.SELECT, TreatUse.NULL_TEST, TreatUse.SUBQUERY));
        var max = Correlated.max(View.class, SubSelect.of(innerStatus).where(f -> f.isNull(innerNumber)),
                (s, outer) -> s.compare(innerStatus, Op.EQ, outer.column(STATUS)));
        var maxQuery = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, max)).build();
        assertThat(sites(maxQuery, StatementShape.CONTENT, false)).containsExactly(
                site(StatementShape.CONTENT, false, TreatUse.SELECT, TreatUse.NULL_TEST, TreatUse.SUBQUERY));
    }

    @Test
    void ac_vnd_17_a_correlated_count_over_its_own_treated_root_is_anchored() {
        var treatedId = ColumnField.of(Source.class, ROOT.treat(Card.class), "id", Long.class);
        var rows = SubSelect.of(treatedId);
        var count = Correlated.count(View.class, rows,
                (s, outer) -> s.compare(treatedId, Op.EQ, outer.column(ID)));
        var query = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, count)).build();
        // The counted column reads the sub-select's own treated root, so its count site is anchored and not refused
        // as an aggregate (R-COL-31); the correlation's inner treated column stays inside the unanchored sub-select.
        assertThat(sites(query, StatementShape.CONTENT, false)).containsExactly(
                site("id", StatementShape.CONTENT, true, TreatUse.SELECT, TreatUse.AGGREGATE, TreatUse.SUBQUERY),
                site("id", StatementShape.CONTENT, false, TreatUse.SELECT, TreatUse.PREDICATE, TreatUse.SUBQUERY));
    }

    @Test
    void ac_col_46_group_keys_and_aggregate_arguments_are_refused_even_by_an_accepting_renderer() {
        var grouped = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(NUMBER, Agg.count(ID)))
                .groupBy(NUMBER).build();
        var aggregated = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(STATUS, Agg.count(NUMBER)))
                .groupBy(STATUS).build();
        for (var query : List.of(grouped, aggregated)) {
            assertRefused(() -> sites(query, StatementShape.CONTENT, false), "group key or aggregate");
            assertRefused(() -> sites(query, StatementShape.COUNT, false), "group key or aggregate");
        }
        // A treated predicate on a grouped query is a GROUPED site, unanchored, for the renderer to decide.
        var filtered = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(STATUS, Agg.count(ID)))
                .groupBy(STATUS).where(f -> f.eq(NUMBER, "1")).build();
        assertThat(sites(filtered, StatementShape.CONTENT, false)).containsExactly(
                site(StatementShape.GROUPED, false, TreatUse.PREDICATE));
    }

    @Test
    void ac_agg_21_a_treated_inner_join_in_an_aggregate_filter_is_judged_as_the_left_join_it_renders() {
        var viaInner = ColumnField.of(View.class, TableField.join(ROOT, "views", JoinType.INNER).treat(Card.class),
                "number", String.class);
        var query = ModelQuery.builder(ROOT, row -> new View())
                .select(SelectSet.of(STATUS, Agg.count(ID).filter(f -> f.eq(viaInner, "1"))))
                .groupBy(STATUS).build();
        // The join's target is the metamodel's to name: a stand-in that maps every association to Payment.
        Metamodel metamodel = (Metamodel) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {Metamodel.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getEntities")) {
                        return java.util.List.of(Payment.class, Card.class).stream()
                                .map(type -> java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                                        new Class<?>[] {jakarta.persistence.metamodel.EntityType.class},
                                        (t, g, y) -> switch (g.getName()) {
                                            case "getJavaType" -> type;
                                            case "hashCode" -> System.identityHashCode(t);
                                            case "equals" -> t == y[0];
                                            default -> null;
                                        }))
                                .collect(java.util.stream.Collectors.toSet());
                    }
                    if (!method.getName().equals("managedType")) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                            new Class<?>[] {ManagedType.class}, (type, getter, none) -> {
                                var singular = java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                                        new Class<?>[] {SingularAttribute.class}, (a, m, x) -> m.getName()
                                                .equals("getType") ? java.lang.reflect.Proxy.newProxyInstance(
                                                getClass().getClassLoader(), new Class<?>[] {Type.class},
                                                (t, g, y) -> Payment.class) : null);
                                return singular;
                            });
                });
        assertThatThrownBy(() -> TreatChecks.check(query, RenderOptions.portable().withTreatRenderer(new Renderer()),
                metamodel, StatementShape.CONTENT, false, true))
                .isInstanceOf(ModelQueryConfigurationException.class)
                .hasMessageContaining("LEFT_JOIN").hasMessageNotContaining("INNER_JOIN");
    }

    @Test
    void ac_col_52_a_treated_node_is_found_in_the_statement_but_not_in_its_source_or_children() {
        var plain = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, STATUS)).build();
        var selected = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, NUMBER)).build();
        var filtered = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                .where(f -> f.isNull(NUMBER)).build();
        var ordered = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                .orderBy(NUMBER.asc()).build();
        assertThat(TreatChecks.treated(plain)).isFalse();
        assertThat(TreatChecks.treated(selected)).isTrue();
        assertThat(TreatChecks.treated(filtered)).isTrue();
        assertThat(TreatChecks.treated(ordered)).isTrue();
        assertThat(TreatChecks.selectsRootId(List.of(ID, NUMBER), "id")).isTrue();
        assertThat(TreatChecks.selectsRootId(List.of(STATUS, NUMBER), "id")).isFalse();
        var treatedId = ColumnField.of(View.class, ROOT.treat(Card.class), "id", Long.class);
        assertThat(TreatChecks.selectsRootId(List.of(treatedId), "id")).isFalse();
    }

    @Test
    void ac_vnd_17_source_statements_keep_their_own_shape() {
        var sourceId = ColumnField.of(Source.class, ROOT, "id", Long.class).named("id");
        var number = ColumnField.of(Source.class, ROOT.treat(Card.class), "number", String.class).named("number");
        var source = SourceQuery.builder(Source.class, ROOT, SelectSet.of(sourceId, number), PrimaryKey.of(sourceId))
                .build();
        var sourceRoot = TableField.source(Source.class);
        var outer = ColumnField.over(View.class, sourceRoot, sourceId);
        var query = ModelQuery.builder(sourceRoot, row -> new View(), source).select(SelectSet.of(outer)).build();
        // An ungrouped body over an entity root selects its root id, so its sites are anchored (R-SRC-20).
        assertThat(sites(query, StatementShape.CONTENT, false)).containsExactly(
                site(StatementShape.SOURCE_BODY, true, TreatUse.SELECT));
        assertThat(source.treated()).isTrue();
        assertThat(TreatChecks.treated(query)).isFalse();
    }

    @Test
    void ac_col_46_a_treated_group_key_or_window_argument_in_a_source_body_is_refused() {
        var sourceId = ColumnField.of(Source.class, ROOT, "id", Long.class).named("id");
        var number = ColumnField.of(Source.class, ROOT.treat(Card.class), "number", String.class).named("number");
        var sourceRoot = TableField.source(Source.class);
        var outer = ColumnField.over(View.class, sourceRoot, sourceId);
        var grouped = SourceQuery.builder(Source.class, ROOT, SelectSet.of(number), PrimaryKey.of(number),
                SelectSet.of(number)).build();
        var groupedQuery = ModelQuery.builder(sourceRoot, row -> new View(), grouped)
                .select(SelectSet.of(ColumnField.over(View.class, sourceRoot, number))).build();
        assertRefused(() -> sites(groupedQuery, StatementShape.CONTENT, false), "group key or aggregate argument");
        var lagged = WindowField.of(Source.class, WindowFunction.LAG, String.class, number, List.of(),
                List.of(sourceId.asc()), WindowFrame.NONE).named("lagged");
        var windowed = SourceQuery.builder(Source.class, ROOT, SelectSet.of(sourceId, lagged), PrimaryKey.of(sourceId))
                .build();
        var windowedQuery = ModelQuery.builder(sourceRoot, row -> new View(), windowed).select(SelectSet.of(outer))
                .build();
        assertRefused(() -> sites(windowedQuery, StatementShape.CONTENT, false), "group key or aggregate argument");
    }

    @Test
    void ac_col_46_a_treated_window_argument_in_a_query_is_refused() {
        // No cell measured a window over a treated argument in any statement shape (D-162).
        var lagged = WindowField.of(View.class, WindowFunction.LAG, String.class, NUMBER, List.of(),
                List.of(ID.asc()), WindowFrame.NONE).named("lagged");
        var query = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, lagged)).build();
        assertRefused(() -> sites(query, StatementShape.CONTENT, false), "group key or aggregate argument");
    }

    @Test
    void ac_col_52_a_distinct_set_operation_over_a_treated_branch_without_the_root_id_is_refused() {
        var sourceId = ColumnField.of(Source.class, ROOT, "id", Long.class).named("id");
        var number = ColumnField.of(Source.class, ROOT.treat(Card.class), "number", String.class).named("number");
        var status = ColumnField.of(Source.class, ROOT, "status", String.class).named("number");
        var treated = SourceQuery.builder(Source.class, ROOT, SelectSet.of(sourceId, number), PrimaryKey.of(sourceId))
                .build();
        var plain = SourceQuery.builder(Source.class, ROOT, SelectSet.of(sourceId, status), PrimaryKey.of(sourceId))
                .build();
        var sourceRoot = TableField.source(Source.class);
        var outer = ColumnField.over(View.class, sourceRoot, sourceId);
        for (var combined : List.of(treated.union(plain), plain.intersect(treated), treated.except(plain))) {
            var query = ModelQuery.builder(sourceRoot, row -> new View(), combined).select(SelectSet.of(outer))
                    .build();
            // Without a metamodel the root id is unknown, so the branch is refused, failing closed.
            assertRefused(() -> sites(query, StatementShape.CONTENT, false), "unionAll");
        }
        var all = ModelQuery.builder(sourceRoot, row -> new View(), treated.unionAll(plain))
                .select(SelectSet.of(outer)).build();
        assertThat(sites(all, StatementShape.CONTENT, false)).isNotEmpty();
    }

    private static void assertRefused(Runnable check, String reason) {
        assertThatThrownBy(check::run).isExactlyInstanceOf(ModelQueryConfigurationException.class)
                .hasMessageContaining(reason)
                .extracting(failure -> ((ModelQueryConfigurationException) failure).code())
                .isEqualTo(MqCode.MQ4016);
    }

    @Test
    void ac_vnd_17_renderer_refusals_are_rechecked_for_each_call_and_name_the_site() {
        var query = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(NUMBER)).build();
        var renderer = new Renderer() {
            @Override public Optional<String> refusal(TreatSite site) { return Optional.of("unmeasured cell"); }
        };
        for (int call = 0; call < 2; call++) {
            assertThatThrownBy(() -> TreatChecks.check(query, RenderOptions.portable().withTreatRenderer(renderer),
                    null, StatementShape.CONTENT, false, true))
                    .isExactlyInstanceOf(ModelQueryConfigurationException.class)
                    .hasMessageContaining("number").hasMessageContaining("CONTENT")
                    .hasMessageContaining("SELECT").hasMessageContaining("unmeasured cell")
                    .extracting(failure -> ((ModelQueryConfigurationException) failure).code())
                    .isEqualTo(MqCode.MQ4016);
        }
    }

    @Test
    void ac_vnd_20_treated_write_predicates_are_refused_even_by_an_accepting_renderer() {
        var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(STATUS, "paid")
                .where(f -> f.eq(NUMBER, "x")).build();
        var delete = ModelDelete.builder(ROOT).primaryKey(PrimaryKey.of(ID))
                .where(f -> f.eq(NUMBER, "x")).build();
        for (Object definition : List.of(update, delete)) {
            assertThatThrownBy(() -> TreatChecks.check(definition,
                    RenderOptions.portable().withTreatRenderer(new Renderer()), null,
                    StatementShape.WRITE, false, false))
                    .isExactlyInstanceOf(ModelQueryConfigurationException.class)
                    .extracting(failure -> ((ModelQueryConfigurationException) failure).code())
                    .isEqualTo(MqCode.MQ4016);
        }
    }

    @Test
    void ac_col_48_sibling_attribute_indexes_keep_the_treat_chain() {
        var bank = ColumnField.of(View.class, ROOT.treat(Bank.class), "number", String.class);
        var selected = FieldIndex.builder(View.class).select(NUMBER, bank).build();
        var filtered = FieldIndex.builder(View.class).filterOnly(NUMBER, bank).build();
        String cardPath = "treat(" + Card.class.getName() + ").number";
        String bankPath = "treat(" + Bank.class.getName() + ").number";
        assertThat(selected.filter(cardPath)).contains(NUMBER);
        assertThat(selected.filter(bankPath)).contains(bank);
        assertThat(filtered.filter(cardPath)).contains(NUMBER);
        assertThat(filtered.filter(bankPath)).contains(bank);
        assertThat(NUMBER.path()).isEqualTo("number");
    }

    @Test
    void ac_vnd_17_an_exists_nested_under_a_treated_exists_path_is_a_correlation_site_but_a_sibling_is_not() {
        TableField<Payment, Card> treated = ROOT.treat(Card.class);
        TableField<Card, View> nested = TableField.join(treated, "views", JoinType.INNER);
        TableField<Card, View> sibling = TableField.join(treated, "views", JoinType.LEFT);
        var nesting = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                .where(f -> f.exists(treated, e -> e.exists(nested))).build();
        var siblings = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                .where(f -> f.exists(treated).exists(sibling)).build();
        assertThat(sites(nesting, StatementShape.CONTENT, false))
                .anySatisfy(site -> assertThat(site.uses()).contains(TreatUse.CORRELATION, TreatUse.SUBQUERY));
        assertThat(sites(siblings, StatementShape.CONTENT, false))
                .isNotEmpty().allSatisfy(site -> assertThat(site.uses()).doesNotContain(TreatUse.CORRELATION));
    }

    @Test
    void ac_vnd_17_an_exists_in_a_sub_select_under_a_treated_exists_correlates_on_the_sub_selects_root() {
        TableField<Payment, Card> treated = ROOT.treat(Card.class);
        var cardId = ColumnField.of(View.class, treated, "id", Long.class);
        var innerId = ColumnField.of(Source.class, ROOT, "id", Long.class);
        TableField<Card, View> innerViews = TableField.join(ROOT.treat(Card.class), "views", JoinType.INNER);
        var rows = SubSelect.of(innerId).where(s -> s.exists(innerViews));
        var query = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                .where(f -> f.exists(treated, e -> e.in(cardId, rows))).build();
        // The sub-select's exists correlates on the sub-select's own root, not on the enclosing treated path.
        assertThat(sites(query, StatementShape.CONTENT, false))
                .isNotEmpty().allSatisfy(site -> assertThat(site.uses()).doesNotContain(TreatUse.CORRELATION));
    }

    @Test
    void ac_vnd_21_a_treated_node_in_a_source_body_branch_or_inner_source_is_reached_not_anchored() {
        var sourceId = ColumnField.of(Source.class, ROOT, "id", Long.class).named("id");
        var number = ColumnField.of(Source.class, ROOT.treat(Card.class), "number", String.class).named("number");
        var treated = SourceQuery.builder(Source.class, ROOT, SelectSet.of(sourceId, number), PrimaryKey.of(sourceId))
                .build();
        var untreatedNumber = ColumnField.of(Source.class, ROOT, "status", String.class).named("number");
        var plain = SourceQuery.builder(Source.class, ROOT, SelectSet.of(sourceId, untreatedNumber),
                PrimaryKey.of(sourceId)).build();
        var sourceRoot = TableField.source(Source.class);
        var outerId = ColumnField.over(View.class, sourceRoot, sourceId);
        assertThat(reaches(treated, sourceRoot, outerId)).isTrue();
        assertThat(reaches(plain, sourceRoot, outerId)).isFalse();
        // A set-operation branch, on either side, and a source over a treated inner source, at depth.
        assertThat(reaches(plain.unionAll(treated), sourceRoot, outerId)).isTrue();
        assertThat(reaches(treated.unionAll(plain), sourceRoot, outerId)).isTrue();
        assertThat(reaches(plain.unionAll(plain), sourceRoot, outerId)).isFalse();
        var middleId = ColumnField.over(Source.class, sourceRoot, sourceId).named("id");
        var over = SourceQuery.builder(Source.class, sourceRoot, SelectSet.of(middleId), PrimaryKey.of(middleId),
                treated).build();
        assertThat(reaches(over, sourceRoot, outerId)).isTrue();
        // The outer query has no treated node of its own, so the anchor decision is unchanged.
        var query = ModelQuery.builder(sourceRoot, row -> new View(), treated).select(SelectSet.of(outerId)).build();
        assertThat(TreatChecks.treated(query)).isFalse();
        assertThat(TreatChecks.reachesTreat(query)).isTrue();
        // An own treated node is reached too.
        assertThat(TreatChecks.reachesTreat(ModelQuery.builder(ROOT, row -> new View())
                .select(SelectSet.of(ID, NUMBER)).build())).isTrue();
    }

    private static final ColumnField<Source, Payment, Long> S_ID =
            ColumnField.of(Source.class, ROOT, "id", Long.class).named("id");
    private static final ColumnField<Source, Payment, String> S_STATUS =
            ColumnField.of(Source.class, ROOT, "status", String.class).named("status");
    private static final OrderedColumnField<Source, Card, String> S_NUMBER =
            ColumnField.of(Source.class, ROOT.treat(Card.class), "number", String.class).named("number");
    private static final OrderedColumnField<Source, Payment, String> S_PLAIN =
            ColumnField.of(Source.class, ROOT, "reference", String.class).named("number");
    private static final TableField<Source, Source> SOURCE_ROOT = TableField.source(Source.class);

    private static <C> ModelQuery.Builder<Payment, Object, View> joining(String name,
            ColumnField<View, ?, C> outer, ColumnField<Source, ?, C> key, SourceQuery<Source> body) {
        return ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                .joinSource(joined(name, outer, key), body);
    }

    private static <C> SourceJoin<View, Source> joined(String name, ColumnField<View, ?, C> outer,
            ColumnField<Source, ?, C> key) {
        return SourceJoin.of(name, Source.class, JoinKind.LEFT, List.of(SourceJoin.on(outer, key)));
    }

    @SafeVarargs
    private static SourceQuery<Source> body(ColumnField<Source, ?, ?>... fields) {
        return SourceQuery.builder(Source.class, ROOT, SelectSet.of(fields), PrimaryKey.of(fields[0])).build();
    }

    @Test
    void ac_src_86_a_joined_grouped_source_with_a_treated_key_or_aggregate_is_refused_as_a_root_one_is() {
        var counted = Agg.count(S_NUMBER).named("counted");
        var aggregated = SourceQuery.builder(Source.class, ROOT, SelectSet.of(S_STATUS, counted),
                PrimaryKey.of(S_STATUS), SelectSet.of(S_STATUS)).build();
        var keyed = SourceQuery.builder(Source.class, ROOT, SelectSet.of(S_NUMBER), PrimaryKey.of(S_NUMBER),
                SelectSet.of(S_NUMBER)).build();
        for (var query : List.of(joining("totals", STATUS, S_STATUS, aggregated).build(),
                joining("totals", STATUS, S_NUMBER, keyed).build())) {
            for (var shape : List.of(StatementShape.CONTENT, StatementShape.COUNT)) {
                assertRefused(() -> sites(query, shape, false), "group key or aggregate argument");
            }
        }
    }

    @Test
    void ac_src_86_a_joined_body_reports_its_own_anchored_sites_and_leaves_the_outer_statement_untreated() {
        var selected = joining("rows", ID, S_ID, body(S_ID, S_NUMBER)).build();
        var filtered = joining("rows", ID, S_ID, SourceQuery.builder(Source.class, ROOT, SelectSet.of(S_ID),
                PrimaryKey.of(S_ID)).where(f -> f.isNull(S_NUMBER)).build()).build();
        for (var shape : List.of(StatementShape.CONTENT, StatementShape.COUNT)) {
            assertThat(sites(selected, shape, false)).containsExactly(
                    site(StatementShape.SOURCE_BODY, true, TreatUse.SELECT));
            assertThat(sites(filtered, shape, false)).containsExactly(
                    site(StatementShape.SOURCE_BODY, true, TreatUse.NULL_TEST));
        }
        // The statement's own root-id anchor is decided from the statement alone; the preflight sees the body.
        for (var query : List.of(selected, filtered)) {
            assertThat(TreatChecks.treated(query)).isFalse();
            assertThat(TreatChecks.reachesTreat(query)).isTrue();
        }
        assertThat(TreatChecks.reachesTreat(joining("rows", ID, S_ID, body(S_ID, S_PLAIN)).build())).isFalse();
        // At depth too: a treat in the source the joined body reads.
        var over = ColumnField.over(Source.class, SOURCE_ROOT, S_ID).named("id");
        assertThat(TreatChecks.reachesTreat(joining("rows", ID, over, SourceQuery.builder(Source.class, SOURCE_ROOT,
                SelectSet.of(over), PrimaryKey.of(over), body(S_ID, S_NUMBER)).build()).build())).isTrue();
    }

    @Test
    void ac_src_86_a_body_joined_twice_is_scanned_once_and_still_refused_as_a_distinct_branch() {
        var treated = body(S_ID, S_NUMBER);
        var twice = joining("one", ID, S_ID, treated).joinSource(joined("two", ID, S_ID), treated).build();
        assertThat(sites(twice, StatementShape.CONTENT, false)).containsExactly(
                site(StatementShape.SOURCE_BODY, true, TreatUse.SELECT));
        // Joined alone the body needs only its own anchor; as a branch, already scanned, it is refused still.
        var keyedByStatus = body(S_STATUS, S_NUMBER);
        var branches = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(STATUS))
                .joinSource(joined("one", STATUS, S_STATUS), keyedByStatus)
                .joinSource(joined("two", STATUS, S_STATUS), keyedByStatus.intersect(body(S_STATUS, S_PLAIN)))
                .build();
        assertRefused(() -> checked(branches), "a INTERSECT branch over Payment has a treated node");
    }

    @Test
    void ac_src_87_a_branch_that_selects_no_root_id_itself_needs_none_for_a_treat_in_its_inner_source() {
        var id = ColumnField.over(Source.class, SOURCE_ROOT, S_ID).named("id");
        var number = ColumnField.over(Source.class, SOURCE_ROOT, S_NUMBER).named("number");
        // The inner anchors itself in its own CTE, whether it selects its root id or needs the hidden one.
        for (var inner : List.of(body(S_ID, S_NUMBER), SourceQuery.builder(Source.class, ROOT,
                SelectSet.of(ColumnField.of(Source.class, ROOT, "ref", Long.class).named("id"), S_NUMBER),
                PrimaryKey.of(ColumnField.of(Source.class, ROOT, "ref", Long.class).named("id"))).build())) {
            var over = SourceQuery.builder(Source.class, SOURCE_ROOT, SelectSet.of(id, number), PrimaryKey.of(id),
                    inner).build();
            var grouped = SourceQuery.builder(Source.class, SOURCE_ROOT,
                    SelectSet.of(id, Agg.min(number).named("number")), PrimaryKey.of(id), SelectSet.of(id), inner)
                    .build();
            for (var left : List.of(over, grouped)) {
                for (var combined : operations(left, over)) {
                    assertThat(checked(combined)).containsExactly(
                            site(StatementShape.SOURCE_BODY, true, TreatUse.SELECT));
                    // Nested, the combination is a branch itself.
                    for (var nested : operations(combined, over)) {
                        assertThat(checked(nested)).hasSize(1);
                    }
                }
            }
        }
    }

    @Test
    void ac_src_87_a_grouped_branch_never_selects_the_anchor_so_its_where_is_left_to_the_renderer() {
        var grouped = SourceQuery.builder(Source.class, ROOT, SelectSet.of(S_ID, Agg.min(S_PLAIN).named("number")),
                PrimaryKey.of(S_ID), SelectSet.of(S_ID)).where(f -> f.isNull(S_NUMBER)).build();
        for (var combined : operations(grouped, body(S_ID, S_PLAIN))) {
            assertThat(checked(combined)).containsExactly(
                    site(StatementShape.GROUPED, false, TreatUse.NULL_TEST));
        }
    }

    @Test
    void ac_src_87_a_branch_that_needs_the_anchor_is_refused_in_every_distinct_operation_at_any_depth() {
        var needs = body(S_STATUS, S_NUMBER);
        var plain = body(S_STATUS, S_PLAIN);
        var distinct = List.of(needs.union(plain), plain.union(needs), needs.intersect(plain), plain.except(needs),
                needs.unionAll(plain).union(plain), plain.unionAll(plain).except(needs.unionAll(plain)),
                needs.union(plain).unionAll(plain), plain.intersect(plain).unionAll(needs));
        for (var combined : distinct) {
            assertRefused(() -> checked(combined), "hidden id anchor");
        }
        assertThat(checked(needs.unionAll(plain).unionAll(needs))).hasSize(1);
        // A treated branch that selects its root id needs no anchor, at any depth.
        var selects = body(S_ID, S_NUMBER);
        var untreated = body(S_ID, S_PLAIN);
        for (var combined : operations(selects, untreated)) {
            assertThat(checked(combined)).hasSize(1);
            for (var nested : operations(combined, untreated)) {
                assertThat(checked(nested)).hasSize(1);
            }
        }
        // Reading the id through the treat keeps no other row, so it is no anchor.
        var treatedId = ColumnField.of(Source.class, ROOT.treat(Card.class), "id", Long.class).named("id");
        assertRefused(() -> checked(body(treatedId, S_PLAIN).union(untreated)), "hidden id anchor");
    }

    private static List<SourceQuery<Source>> operations(SourceQuery<Source> left, SourceQuery<Source> right) {
        return List.of(left.union(right), left.intersect(right), left.except(right), left.unionAll(right));
    }

    /** The sites of a query over {@code source}, checked with a metamodel that names each entity's id. */
    private static List<TreatSite> checked(SourceQuery<Source> source) {
        var query = ModelQuery.builder(SOURCE_ROOT, row -> new View(), source)
                .select(SelectSet.of(ColumnField.over(View.class, SOURCE_ROOT, S_NUMBER))).build();
        return checked(query);
    }

    private static List<TreatSite> checked(ModelQuery<?, ?, ?> query) {
        return TreatChecks.check(query, RenderOptions.portable().withTreatRenderer(new Renderer()), payments(),
                StatementShape.CONTENT, false, true);
    }

    /** A metamodel mapping {@link Payment} and {@link Card}, each with the id {@code id}, and nothing else. */
    private static Metamodel payments() {
        return stub(Metamodel.class, (method, args) -> switch (method) {
            case "entity" -> payment((Class<?>) args[0]);
            case "getEntities" -> Set.of(payment(Payment.class), payment(Card.class));
            case "managedType" -> {
                var association = stub(Type.class, (m, a) -> Payment.class);
                var other = stub(SingularAttribute.class, (m, a) -> association);
                yield stub(ManagedType.class, (m, a) -> other);
            }
            default -> throw new AssertionError(method);
        });
    }

    private static EntityType<?> payment(Class<?> type) {
        if (!Payment.class.isAssignableFrom(type)) {
            throw new IllegalArgumentException("Not an entity: " + type.getName());
        }
        var basic = stub(Type.class, (m, a) -> Type.PersistenceType.BASIC);
        var id = stub(SingularAttribute.class, (m, a) -> switch (m) {
            case "isId" -> true;
            case "getName" -> "id";
            case "getJavaType" -> Long.class;
            case "getType" -> basic;
            default -> throw new AssertionError(m);
        });
        return stub(EntityType.class, (m, a) -> switch (m) {
            case "hasSingleIdAttribute" -> true;
            case "getSingularAttributes" -> Set.of(id);
            case "getJavaType" -> type;
            default -> throw new AssertionError(m);
        });
    }

    private static <T> T stub(Class<T> type, BiFunction<String, Object[], Object> answers) {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(TreatSitesTest.class.getClassLoader(),
                new Class<?>[] {type}, (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> answers.apply(method.getName(), args);
                }));
    }

    @Test
    void ac_col_77_a_treated_to_one_below_an_entity_join_is_the_site_of_an_association_join() {
        for (JoinKind kind : JoinKind.values()) {
            var paid = EntityJoin.of("paid", Payment.class, kind, List.of(EntityJoin.on(ID, "ref")));
            for (var join : List.of(JoinType.LEFT, JoinType.INNER)) {
                var below = ColumnField.of(View.class, TableField.<Payment, Payment>join(paid.root(), "other", join)
                        .treat(Card.class), "number", String.class);
                var query = ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, below))
                        .joinEntity(paid).build();
                assertThat(checked(query)).extracting(TreatSite::uses).containsExactly(Set.of(
                        TreatUse.SELECT, join == JoinType.LEFT ? TreatUse.LEFT_JOIN : TreatUse.INNER_JOIN));
            }
        }
    }

    private static boolean reaches(SourceQuery<Source> source, TableField<Source, Source> root,
            ColumnField<View, Source, Long> outerId) {
        return TreatChecks.reachesTreat(ModelQuery.builder(root, row -> new View(), source)
                .select(SelectSet.of(outerId)).build());
    }

    private static List<TreatSite> sites(ModelQuery<?, ?, ?> query, StatementShape shape, boolean laterPages) {
        var renderer = new Renderer();
        var sites = TreatChecks.check(query, RenderOptions.portable().withTreatRenderer(renderer), null,
                shape, laterPages, true);
        // The site check builds no statement, so it preflights none: the executor preflights the ones it builds.
        assertThat(renderer.preflighted).isEmpty();
        return sites;
    }

    private static TreatSite site(StatementShape shape, boolean anchored, TreatUse... uses) {
        return site("number", shape, anchored, uses);
    }

    private static TreatSite site(String attribute, StatementShape shape, boolean anchored, TreatUse... uses) {
        return new TreatSite(Payment.class, Card.class, Optional.of(attribute), shape, anchored, Set.of(uses));
    }

    private static class Renderer implements TreatRenderer {
        final List<StatementShape> preflighted = new ArrayList<>();

        @Override
        public <T, S extends T> From<?, S> treat(CriteriaBuilder cb, From<?, T> from, Class<S> subtype) {
            throw new AssertionError("sites require no Criteria rendering");
        }

        @Override public Optional<String> refusal(TreatSite site) { return Optional.empty(); }

        @Override
        public Optional<String> preflight(EntityManager em, CommonAbstractCriteria statement, StatementShape shape,
                List<ExpectedNarrowing> expected) {
            preflighted.add(shape);
            return Optional.empty();
        }
    }
}
