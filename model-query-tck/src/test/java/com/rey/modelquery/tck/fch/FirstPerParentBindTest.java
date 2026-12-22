package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.fch.FetchTestSupport.grouped;
import static com.rey.modelquery.tck.fch.FetchTestSupport.limited;
import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChildQuery;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.portability.NoNullPrecedenceProviderSupport;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import org.hibernate.cfg.AvailableSettings;

class FirstPerParentBindTest {
    private static ModelQuery<OrderEntity, Long, OrderLines> orders(long last, UnaryOperator<ChildQuery<Line>> child) {
        var plan = FetchPlan.of(QOrderLines.ALL).child(QOrderLines.ITEMS, FetchPlan.of(QLine.ALL), child);
        return QOrderLines.query().where(f -> f.lte(QOrderLines.ID, last)).orderBy(QOrderLines.ID.asc())
                .fetch(plan).build();
    }

    private static ModelQuery<OrderEntity, Long, OrderPeers> peers(long last) {
        var plan = FetchPlan.of(QOrderPeers.ALL).child(QOrderPeers.LATER, FetchPlan.of(QOrderRef.ALL),
                (f, outer) -> f.compare(QOrderRef.ID, Op.GTE, outer.column(QOrderPeers.ID)).lte(QOrderRef.ID, 6L),
                c -> c.where(f -> f.gte(QOrderRef.ID, 1L)).firstPerParent(1));
        return QOrderPeers.query().where(f -> f.lte(QOrderPeers.ID, last)).orderBy(QOrderPeers.ID.asc())
                .fetch(plan).build();
    }

    @TckTest
    void ac_fch_60_correlated_keys_rebind_in_both_matches_at_the_bind_limit(TckDatabase db) {
        var query = peers(6);
        for (boolean reference : List.of(false, true)) {
            // Each copy binds a filter, a correlation operand and the keys. Add the rank and the limit.
            int limit = reference ? 8 : 10;
            var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, limit)));
            var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor -> {
                var reader = reference
                        ? DifferentialHooks.reference(executor, DifferentialHooks.Reference.CORRELATED_CHILD)
                        : executor;
                var parents = reader.list(query, Limit.unlimited());
                assertThat(parents).extracting(OrderPeers::id).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
                for (var parent : parents) {
                    assertThat(parent.later()).extracting(OrderRef::id).containsExactly(parent.id());
                }
            }));
            assertThat(sql).hasSize(reference ? 7 : 4);
            assertThat(sql.subList(1, sql.size())).allSatisfy(round ->
                    assertThat(FetchTestSupport.binds(round)).isEqualTo(limit));
        }
    }

    @TckTest
    void ac_fch_60_correlated_one_key_check_charges_both_correlations_before_an_empty_page(TckDatabase db) {
        var query = peers(0);
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 7)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor ->
                assertThatThrownBy(() -> executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1307))
                        .hasMessageContaining("8 values, more than the 7 bind")));
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_fch_60_group_when_sizes_and_rebinds_three_catch_all_rounds(TckDatabase db) {
        var minimum = QueryParam.of("minimum", Long.class);
        // At two keys per round the two groups of three need four rounds, so the rule runs.
        var groups = KeyGroups.by(Long.class, (Long key) -> key % 2)
                .bind(minimum, group -> group == 2 ? 0L : Long.MAX_VALUE)
                .groupWhen(KeyGroups.GroupingRule.maxGroups(1), 2L).assumeInRange();
        var query = orders(6, c -> c.where(f -> f.compare(QLine.ID, Op.GTE, Expr.param(minimum)))
                .keyGroups(groups).firstPerParent(1));
        var expected = grouped(db, "select order_id, id from order_items where order_id <= 6 order by order_id, id");
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 8)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor -> {
            var orders = executor.list(query, Limit.unlimited());
            assertThat(orders).extracting(OrderLines::id).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
            for (var order : orders) {
                assertThat(order.items()).extracting(Line::id).containsExactly(expected.get(order.id()).get(0));
            }
        }));
        assertThat(sql).hasSize(4);
        assertThat(sql.subList(1, 4)).extracting(FetchTestSupport::binds).containsExactly(8L, 8L, 8L);
    }

    @TckTest
    void ac_fch_60_two_binds_per_key_and_both_key_matches_rebound_in_each_round(TckDatabase db) {
        var expected = grouped(db, "select order_id, id from order_items where order_id <= 6"
                + " order by order_id, quantity desc, id");
        var query = orders(6, c -> c.orderBy(QLine.QUANTITY.desc()).firstPerParent(2));
        // The rank and the statement limit leave four binds for the two copies of the keys.
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 6)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor -> {
            var orders = executor.list(query, Limit.unlimited());
            assertThat(orders).extracting(OrderLines::id).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
            for (var order : orders) {
                assertThat(order.items()).as("order %s", order.id()).extracting(Line::id)
                        .containsExactlyElementsOf(expected.get(order.id()).subList(0, 2));
            }
        }));
        assertThat(sql).hasSize(4);
        assertThat(sql.subList(1, 4)).extracting(FetchTestSupport::binds).containsExactly(6L, 6L, 6L);
    }

    @TckTest
    void ac_fch_60_expression_order_binds_only_in_the_window_and_the_outer_selection(TckDatabase db) {
        var quantity = Expr.coalesce(QLine.QUANTITY, 0);
        var query = orders(1, c -> c.orderBy(quantity.asc()).firstPerParent(2));
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 6)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor ->
                assertThat(executor.list(query, Limit.unlimited())).singleElement()
                        .satisfies(order -> assertThat(order.items()).hasSize(2))));
        assertThat(sql).hasSize(2);
        assertThat(FetchTestSupport.binds(sql.get(1))).isEqualTo(6);
    }

    @TckTest
    void ac_fch_60_explicit_nulls_last_charges_both_discriminators_when_emulated(TckDatabase db) {
        var order = Expr.coalesce(QLine.QUANTITY, 0).asc().nullsLast();
        assertOrderBudget(db, orders(1, c -> c.orderBy(order).firstPerParent(2)), Map.of());
    }

    @TckTest
    void ac_fch_60_explicit_nulls_first_costs_no_extra_binds_when_it_matches_the_dialect(TckDatabase db) {
        var order = Expr.coalesce(QLine.QUANTITY, 0).asc().nullsFirst();
        assertOrderBudget(db, orders(1, c -> c.orderBy(order).firstPerParent(2)), Map.of());
    }

    @TckTest
    void ac_fch_60_portable_null_test_charges_both_repeated_operands(TckDatabase db) {
        var order = Expr.coalesce(QLine.QUANTITY, 0).asc().nullsLast();
        var query = orders(1, c -> c.orderBy(order).firstPerParent(2));
        // The portable CASE also budgets its two results in each order.
        NoNullPrecedenceProviderSupport.serving(() -> assertBudget(db, query, Map.of(), 12));
    }

    @TckTest
    void ac_fch_60_configured_nulls_last_charges_both_discriminators_when_emulated(TckDatabase db) {
        var order = Expr.coalesce(QLine.QUANTITY, 0).asc();
        assertOrderBudget(db, orders(1, c -> c.orderBy(order).firstPerParent(2)),
                Map.of(AvailableSettings.DEFAULT_NULL_ORDERING, "last"));
    }

    @TckTest
    void ac_fch_60_declined_order_charges_the_portable_case(TckDatabase db) {
        var order = Expr.coalesce(QLine.QUANTITY, 0).asc().nullsLast();
        var query = orders(1, c -> c.orderBy(order).firstPerParent(2));
        NoNullPrecedenceProviderSupport.declining(() -> assertBudget(db, query, Map.of(), 12));
    }

    @TckTest
    void ac_fch_60_configured_default_without_renderer_limits_preflight_and_rounds(TckDatabase db) {
        var order = Expr.coalesce(QLine.QUANTITY, 0).asc();
        var query = orders(2, c -> c.orderBy(order).firstPerParent(2));
        var settings = Map.<String, Object>of(AvailableSettings.DEFAULT_NULL_ORDERING, "last");
        NoNullPrecedenceProviderSupport.serving(() -> {
            assertRefused(db, query, settings, 8);
            var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 8)));
            var sql = SqlSnapshots.capture(db, ds -> {
                try (var factory = JoinTestSupport.sessionFactory(ds, settings)) {
                    factory.inSession(em -> assertThat(ModelQueryExecutor.create(em, OrderEntity.class, config)
                            .list(query, Limit.unlimited())).extracting(OrderLines::id).containsExactly(1L, 2L));
                }
            });
            assertThat(sql).hasSize(3);
            assertThat(sql.subList(1, 3)).allSatisfy(round -> {
                assertThat(round).contains("dense_rank()");
                assertThat(FetchTestSupport.binds(round)).isEqualTo(round.contains("case when") ? 8 : 6);
            });
        });
    }

    private static void assertOrderBudget(TckDatabase db, ModelQuery<OrderEntity, Long, OrderLines> query,
            Map<String, Object> settings) {
        var sql = rankedSql(db, query, settings, ModelQueryConfig.defaults());
        assertThat(sql).hasSize(2);
        String round = sql.get(1);
        int renderings = round.contains("case when") ? 4 : 2;
        assertThat(round).contains("dense_rank()");
        assertThat(round.split("coalesce\\(", -1)).hasSize(renderings + 1);
        assertBudget(db, query, settings, 4 + renderings);
    }

    @TckTest
    void ac_fch_60_padding_fits_both_ranked_key_lists_or_splits_the_round(TckDatabase db) {
        var query = orders(3, c -> c.orderBy(QLine.QUANTITY.desc()).firstPerParent(2));
        // One rank bound and one statement limit, plus the keys in both copies of the child query.
        int fixed = 2;
        for (int limit : List.of(fixed + 2 * 4, fixed + 2 * 4 - 1)) {
            var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, limit)));
            var sql = SqlSnapshots.capture(db, ds -> {
                try (var factory = JoinTestSupport.sessionFactory(ds,
                        Map.of(AvailableSettings.IN_CLAUSE_PARAMETER_PADDING, true))) {
                    factory.inSession(em -> {
                        var rows = ModelQueryExecutor.create(em, OrderEntity.class, config)
                                .list(query, Limit.unlimited());
                        assertThat(rows).extracting(OrderLines::id).containsExactly(1L, 2L, 3L);
                        assertThat(rows).allSatisfy(row -> assertThat(row.items()).hasSize(2));
                    });
                }
            });
            var rounds = sql.subList(1, sql.size());
            if (limit == fixed + 2 * 4) {
                assertThat(rounds).extracting(FetchTestSupport::binds).containsExactly(10L);
                var padded = Pattern.compile("\\bin\\s*\\(\\s*\\?(?:\\s*,\\s*\\?){3}\\s*\\)");
                assertThat(padded.matcher(rounds.get(0)).results().count()).isEqualTo(2);
            } else {
                assertThat(rounds).extracting(FetchTestSupport::binds).containsExactly(6L, 4L);
            }
        }
    }

    @TckTest
    void ac_fch_60_an_ordinary_in_filter_charges_padding_in_both_copies(TckDatabase db) {
        var query = orders(1, c -> c.where(f -> f.in(QLine.QUANTITY, List.of(1, 2, 3))).firstPerParent(2));
        assertBudget(db, query, Map.of(AvailableSettings.IN_CLAUSE_PARAMETER_PADDING, true), 12);
    }

    private static List<String> rankedSql(TckDatabase db, ModelQuery<OrderEntity, Long, OrderLines> query,
            Map<String, Object> settings, ModelQueryConfig config) {
        return SqlSnapshots.capture(db, ds -> {
            try (var factory = JoinTestSupport.sessionFactory(ds, settings)) {
                factory.inSession(em -> assertThat(ModelQueryExecutor.create(em, OrderEntity.class, config)
                        .list(query, Limit.unlimited())).singleElement()
                        .satisfies(order -> assertThat(order.items()).hasSize(2)));
            }
        });
    }

    private static void assertBudget(TckDatabase db, ModelQuery<OrderEntity, Long, OrderLines> query,
            Map<String, Object> settings, int binds) {
        var tight = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, binds)));
        var sql = rankedSql(db, query, settings, tight);
        assertThat(sql).hasSize(2);
        assertThat(FetchTestSupport.binds(sql.get(1))).isEqualTo(binds);

        assertRefused(db, query, settings, binds);
    }

    private static void assertRefused(TckDatabase db, ModelQuery<OrderEntity, Long, OrderLines> query,
            Map<String, Object> settings, int binds) {
        var refused = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, binds - 1)));
        var statements = SqlSnapshots.capture(db, ds -> {
            try (var factory = JoinTestSupport.sessionFactory(ds, settings)) {
                factory.inSession(em -> {
                    var executor = ModelQueryExecutor.create(em, OrderEntity.class, refused);
                    assertThatThrownBy(() -> executor.list(query, Limit.unlimited()))
                            .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ1307))
                            .hasMessageContaining("OrderLines.items: a statement binds " + binds + " values");
                });
            }
        });
        assertThat(statements).isEmpty();
    }

    @TckTest
    void ac_fch_60_one_key_fits_with_two_filter_binds_and_both_bounds(TckDatabase db) {
        var query = orders(1, c -> c.where(f -> f.lte(QLine.QUANTITY, 3)).firstPerParent(2));
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 6)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor -> {
            var orders = executor.list(query, Limit.unlimited());
            assertThat(orders).hasSize(1);
            assertThat(orders.get(0).items()).extracting(Line::id).containsExactly(1L, 10001L);
        }));
        assertThat(sql).hasSize(2);
        assertThat(FetchTestSupport.binds(sql.get(1))).isEqualTo(6);
    }

    @TckTest
    void ac_fch_60_group_parameters_count_twice_before_the_empty_page(TckDatabase db) {
        var minimum = QueryParam.of("minimum", Long.class);
        var groups = KeyGroups.by(Long.class, (Long key) -> key).bind(minimum, key -> key).assumeInRange();
        var query = orders(0, c -> c.where(f -> f.compare(QLine.ID, Op.GTE, Expr.param(minimum)))
                .keyGroups(groups).firstPerParent(1));
        assertOneKeyOverBudget(db, query);
    }

    @TckTest
    void ac_fch_60_one_key_over_budget_is_mq1307_before_the_empty_page(TckDatabase db) {
        var query = orders(0, c -> c.where(f -> f.lte(QLine.QUANTITY, 3)).firstPerParent(2));
        assertOneKeyOverBudget(db, query);
    }

    private static void assertOneKeyOverBudget(TckDatabase db, ModelQuery<OrderEntity, Long, OrderLines> query) {
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 5)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor ->
                assertThatThrownBy(() -> executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1307))
                        .hasMessageContaining("OrderLines.items: a statement binds 6 values, more than the 5 bind")));
        assertThat(sql).isEmpty();
    }
}
