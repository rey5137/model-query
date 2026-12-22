package com.rey.modelquery.tck.gql;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Enricher;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.graphql.GraphQlModel;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.LabelEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.fch.OrderTwins;
import com.rey.modelquery.tck.fch.QCardMaps;
import com.rey.modelquery.tck.fch.QOrderPeers;
import com.rey.modelquery.tck.fch.QOrderRef;
import com.rey.modelquery.tck.fch.QOrderTwins;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.proc.CustomerView;
import com.rey.modelquery.tck.proc.QCustomerView;
import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import jakarta.persistence.EntityManager;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.src.GeneratedChildEntityJoinTest;
import com.rey.modelquery.tck.src.GeneratedChildEntityJoinTest.Order;
import com.rey.modelquery.tck.src.QJoinedOrder;
import com.rey.modelquery.tck.src.QTrustedLine;
import com.rey.modelquery.tck.src.GeneratedChildEntityJoinTest.JoinedOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;

class GqlSelectionTest {

    private static final GraphQlModel<OrderEntity, Long, GqlOrder> MODEL =
            GraphQlModel.<OrderEntity, Long, GqlOrder>of("Order", QGqlOrder.fields())
                    .child(QGqlOrder.LINES, GraphQlModel.of("Line", QGqlLine.fields()));
    private static final String SDL = """
            type Query { orders: [Order!]! }
            type Order {
              id: ID!
              status: String!
              customer: Customer
              lines(first: Int): [Line!]!
              tags: [String!]!
            }
            type Customer { name: String! }
            type Line { id: ID!, sku: String!, quantity: Int! }
            """;

    private record Probe(String id, String fields, String columns, String lineColumns) {
        ExecutionInput input() {
            String variable = id.startsWith("q8") ? "($show:Boolean!)" : "";
            String fragment = id.equals("q6") ? " fragment Fields on Order { status lines { sku } }" : "";
            return ExecutionInput.newExecutionInput().query("query" + variable + "{orders{" + fields + "}}" + fragment)
                    .variables(Map.of("show", !id.equals("q8-off"))).build();
        }
    }

    private static final String CONDITIONAL = "status @include(if:$show) lines @skip(if:$show) { sku }";
    private static final List<Probe> CASES = List.of(
            new Probe("q1", "status", "status id", ""),
            new Probe("q2", "customer { name }", "name id id", ""),
            new Probe("q3", "lines { sku }", "id", "order_id id product_code"),
            new Probe("q4", "id lines { sku }", "id", "order_id id product_code"),
            new Probe("q5", "a: status b: status", "status id", ""),
            new Probe("q6", "...Fields ... on Order { customer { name } }", "status name id id",
                    "order_id id product_code"),
            new Probe("q7", "__typename status", "status id", ""),
            new Probe("q8-on", CONDITIONAL, "status id", ""),
            new Probe("q8-off", CONDITIONAL, "id", "order_id id product_code"),
            new Probe("q10", "a: lines { quantity } b: lines { sku }", "id", "order_id id product_code quantity"));

    @TckTest
    void ac_gql_01_list_and_keyset_match_jpql_and_project_only_selected_columns_and_keys(TckDatabase db) {
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db); var session = inspecting(factory, sql)) {
            var reference = reference(session, 3);
            for (var probe : CASES) {
                compare(session, sql, probe, reference);
            }
        }
    }

    @TckTest
    void ac_gql_19_entity_joined_children_resolve_with_and_without_first(TckDatabase db)
            throws java.sql.SQLException {
        try (var scratch = DifferentialDatabases.open(db.target());
                var factory = GeneratedChildEntityJoinTest.orderFactory(scratch.database())) {
            GeneratedChildEntityJoinTest.seedOrders(factory);
            factory.inTransaction(session -> {
                var line = GraphQlModel.of("Line", QTrustedLine.fields());
                var model = GraphQlModel.<Order, Long, JoinedOrder>of("Order", QJoinedOrder.fields())
                        .child(QJoinedOrder.LINES, line).child(QJoinedOrder.LINKED, line);
                var executor = ModelQueryExecutor.create(session, Order.class, ModelQueryConfig.defaults());
                var application = QJoinedOrder.query().select(QJoinedOrder.ALL).orderBy(QJoinedOrder.ID.asc()).build();
                var schema = schema("""
                        type Query { orders: [Order!]! }
                        type Order { lines(first: Int): [Line!]! linked(first: Int): [Line!]! }
                        type Line { id: ID! detailId: ID }
                        """, env -> executor.list(model.select(env, application), Limit.unlimited()));
                model.check(schema);
                var graph = GraphQL.newGraphQL(schema).build();
                var checks = new SoftAssertions();
                for (String args : List.of("", "(first: 1)")) {
                    var result = graph.execute("{ orders { lines" + args + " { id detailId } linked" + args
                            + " { id detailId } } }");
                    assertThat(result.getErrors()).isEmpty();
                    Map<String, List<Map<String, List<Map<String, String>>>>> data = result.getData();
                    assertThat(data.get("orders")).hasSize(2);
                    int base = 10;
                    for (var order : data.get("orders")) {
                        var unmatched = new java.util.HashMap<String, String>();
                        unmatched.put("id", Integer.toString(base + 2));
                        unmatched.put("detailId", null);
                        var expected = List.of(
                                Map.of("id", Integer.toString(base), "detailId", Integer.toString(base + 100)),
                                Map.of("id", Integer.toString(base + 1),
                                        "detailId", Integer.toString(base + 101)),
                                unmatched);
                        for (String field : List.of("lines", "linked")) {
                            checks.assertThat(order.get(field)).as("%s%s from %s", field, args, base)
                                    .containsExactlyElementsOf(expected.subList(0, args.isEmpty() ? 3 : 1));
                        }
                        base += 10;
                    }
                }
                checks.assertAll();
            });
        }
    }

    @Test
    void ac_gql_01_scalar_collections_use_a_single_value_fetch_for_repeated_aliases() {
        var application = QGqlOrder.query().select(QGqlOrder.ALL).build();
        var selected = new ArrayList<String>();
        var schema = schema(SDL, env -> {
            var query = MODEL.select(env, application);
            query.fetch().orElseThrow().valueLoads().forEach(load -> selected.add(load.field().name()));
            return List.of();
        });
        execute(schema, new Probe("tags", "a: tags b: tags", "", ""));
        assertThat(selected).containsExactly("tags");
    }

    private static <E, K, M> FetchPlan<M> selected(GraphQlModel<E, K, M> model, ModelQuery<E, K, M> application,
            String types, String selection) {
        var plans = new ArrayList<FetchPlan<M>>();
        var schema = schema("type Query { orders: [Order] } " + types, env -> {
            plans.add(model.select(env, application).fetch().orElseThrow());
            return List.of();
        });
        model.check(schema);
        var result = GraphQL.newGraphQL(schema).build().execute("{ orders { " + selection + " } }");
        assertThat(result.getErrors()).isEmpty();
        assertThat(plans).hasSize(1);
        return plans.get(0);
    }

    @Test
    void ac_gql_15_keeps_restrictions_at_two_levels_of_child_selection() {
        var leaf = GraphQlModel.of("Leaf", QOrderTwins.fields());
        var branch = GraphQlModel.of("Branch", QOrderTwins.fields()).child(QOrderTwins.SAME, leaf);
        var model = GraphQlModel.<OrderEntity, Long, OrderTwins>of("Order", QOrderTwins.fields())
                .child(QOrderTwins.SAME, branch);
        var base = FetchPlan.of(QOrderTwins.ALL);
        var child = base.child(QOrderTwins.SAME, base, q -> q.where(f -> f.eq(QOrderTwins.ID, 1L)).maxPerParent(2));
        var application = QOrderTwins.query().fetch(base.child(QOrderTwins.SAME, child, q -> q.maxPerParent(3)))
                .build();
        var types = "type Order { same: [Branch] } type Branch { same: [Leaf] } type Leaf { id: ID }";
        var plan = selected(model, application, types, "same { same { id } }");
        var outer = plan.childLoads().get(0);
        assertThat(outer.maxPerParent()).isEqualTo(3);
        var inner = outer.query().fetch().orElseThrow().childLoads().get(0);
        assertThat(inner.maxPerParent()).isEqualTo(2);
        assertThat(inner.query().conditions().where()).hasSize(1);
        var capped = selected(model, application, types.replace("same:", "same(first: Int):"),
                "a: same(first: 2) { same(first: 1) { id } } b: same(first: 2) { same(first: 1) { id } }");
        assertThat(capped.childLoads()).hasSize(1);
        var load = capped.childLoads().get(0);
        assertThat(load.firstPerParent()).isEqualTo(2);
        assertThat(load.query().fetch().orElseThrow().childLoads().get(0).firstPerParent()).isOne();
    }

    @Test
    void ac_gql_15_correlated_and_map_loads_have_no_selection_path() {
        var peers = FetchPlan.of(QOrderPeers.ALL).child(QOrderPeers.LATER, FetchPlan.of(QOrderRef.ALL),
                (f, outer) -> f.compare(QOrderRef.ID, Op.GT, outer.column(QOrderPeers.ID)), q -> q.unbounded());
        var cards = FetchPlan.of(QCardMaps.ALL).map(QCardMaps.LABELS);
        assertThat(selected(GraphQlModel.of("Order", QOrderPeers.fields()), QOrderPeers.query().fetch(peers).build(),
                "type Order { id: ID }", "id").isSelectionOnly()).isTrue();
        assertThat(selected(GraphQlModel.of("Order", QCardMaps.fields()), QCardMaps.query().fetch(cards).build(),
                "type Order { id: ID }", "id").isSelectionOnly()).isTrue();
    }

    @Test
    void ac_gql_15_only_selected_value_loads_keep_the_application_bound() {
        var plan = FetchPlan.of(QGqlOrder.ALL).values(QGqlOrder.TAGS, q -> q.maxPerParent(3))
                .child(QGqlOrder.LINES, FetchPlan.of(QGqlLine.ALL));
        var application = QGqlOrder.query().fetch(plan).build();
        var model = GraphQlModel.<OrderEntity, Long, GqlOrder>of("Order", QGqlOrder.fields());
        var projected = selected(model, application, "type Order { tags: [String] }", "tags");
        assertThat(projected.childLoads()).isEmpty();
        assertThat(projected.valueLoads()).singleElement().satisfies(load -> {
            assertThat(load.field()).isSameAs(QGqlOrder.TAGS);
            assertThat(load.maxPerParent()).isEqualTo(3);
        });
        assertThat(selected(model, application, "type Order { id: ID }", "id").isSelectionOnly()).isTrue();
    }

    private static final String PAGE = SDL.replace("orders: [Order!]!", "orders(first: Int): Page!") + """
            type Page { edges: [Edge!]! }
            type Edge { node: Order! }
            """;

    // Same property, different query definitions. A grouped child must group its foreign key (R-AGG-08).
    private record TotalsField(boolean grouped) implements ChildField<GqlTotalsOrder, GqlSkuTotal> {
        @Override
        public String name() {
            return "skuTotals";
        }

        @Override
        public ColumnField<GqlTotalsOrder, ?, ?> key() {
            return QGqlTotalsOrder.ID;
        }

        @Override
        public Optional<ColumnField<GqlSkuTotal, ?, ?>> foreignKey() {
            return Optional.of(QGqlSkuTotal.ORDER_ID);
        }

        @Override
        public Optional<TableField<?, ?>> through() {
            return Optional.empty();
        }

        @Override
        public boolean isToMany() {
            return true;
        }

        @Override
        public ModelQuery.Builder<?, ?, GqlSkuTotal> query() {
            var query = QGqlSkuTotal.query();
            return grouped ? query.groupBy(QGqlSkuTotal.ORDER_ID, QGqlSkuTotal.SKU) : query.groupBy();
        }

        @Override
        public GqlTotalsOrder with(GqlTotalsOrder parent, List<GqlSkuTotal> children) {
            return QGqlTotalsOrder.SKU_TOTALS.with(parent, children);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof TotalsField;
        }

        @Override
        public int hashCode() {
            return name().hashCode();
        }
    }

    private static GraphQlModel<OrderEntity, Long, GqlTotalsOrder> totalsModel(TotalsField field) {
        var fields = FieldIndex.builder(GqlTotalsOrder.class).child(field, QGqlTotalsOrder.SAME).build();
        var total = GraphQlModel.of("Total", QGqlSkuTotal.fields());
        var branch = GraphQlModel.of("Branch", fields).child(field, total);
        return GraphQlModel.<OrderEntity, Long, GqlTotalsOrder>of("Order", fields)
                .child(field, total).child(QGqlTotalsOrder.SAME, branch);
    }

    private static final String TOTALS = """
            type Query { orders: [Order!]! }
            type Order { skuTotals: [Total!]!, same: [Branch!]! }
            type Branch { skuTotals: [Total!]! }
            type Total { sku: String!, items: ID! }
            """;

    private static void groupingError(ExecutionResult result, String path) {
        assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(
                ExceptionWhileDataFetching.class, error -> assertThat(error.getException())
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                            assertThat(e.code()).isEqualTo(MqCode.MQ1323);
                            assertThat(e).hasMessageContaining(path + ": selection would change grouping");
                        }));
    }

    @Test
    void ac_gql_17_capped_projection_checks_the_application_rank_key() {
        var base = FetchPlan.of(QGqlTotalsOrder.ALL);
        var sku = FetchPlan.of(SelectSet.of(QGqlSkuTotal.SKU));
        var application = base.child(new TotalsField(true), sku);
        var selection = base.child(new TotalsField(false), sku, q -> q.firstPerParent(1));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> application.projectCapped(selection))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715));
    }

    @Test
    void ac_gql_18_unindexed_registration_reports_each_unsupported_argument() {
        var model = GraphQlModel.of("Order", FieldIndex.builder(GqlOrder.class).select(QGqlOrder.ID).build())
                .child(QGqlOrder.LINES, GraphQlModel.of("Line", QGqlLine.fields()));
        var schema = schema(SDL.replace("first: Int", "after: ID, last: Int"), env -> List.of());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> model.check(schema))
                .isInstanceOfSatisfying(ModelQueryConfigurationException.class, e -> {
                    assertThat(e.code()).isEqualTo(MqCode.MQ4020);
                    assertThat(e.getMessage()).contains("Order.lines: registered child",
                            "Order.lines: unsupported child argument after: ID",
                            "Order.lines: unsupported child argument last: Int");
                });
    }

    @TckTest
    void ac_gql_15_child_selection_that_changes_grouping_is_mq1323_before_sql(TckDatabase db) {
        var groupedField = new TotalsField(true);
        var plainField = new TotalsField(false);
        var model = totalsModel(plainField);
        var groupedModel = totalsModel(groupedField);
        var base = FetchPlan.of(QGqlTotalsOrder.ALL);
        var totals = base.child(groupedField,
                FetchPlan.of(SelectSet.of(QGqlSkuTotal.SKU, QGqlSkuTotal.ITEMS)));
        var builder = QGqlTotalsOrder.query().where(f -> f.eq(QGqlTotalsOrder.ID, 1L))
                .orderBy(QGqlTotalsOrder.ID.asc());
        var grouped = builder.fetch(totals.child(QGqlTotalsOrder.SAME, totals)).build();
        var plain = builder.fetch(base.child(plainField,
                FetchPlan.of(SelectSet.of(QGqlSkuTotal.SKU)))).build();
        var page = builder.fetch(totals).keyset().build();
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db); var session = inspecting(factory, sql)) {
            var executor = ModelQueryExecutor.create(session, OrderEntity.class, ModelQueryConfig.defaults());
            var list = GraphQL.newGraphQL(schema(TOTALS, env ->
                    executor.list(model.select(env, grouped), Limit.unlimited()))).build();
            groupingError(list.execute("{ orders { skuTotals { sku } } }"), "Order.skuTotals");
            groupingError(list.execute("{ orders { same { skuTotals { sku } } } }"), "Order.same.skuTotals");
            var capped = schema(TOTALS.replace("skuTotals:", "skuTotals(first: Int):"),
                    env -> executor.list(groupedModel.select(env, plain), Limit.unlimited()));
            groupingError(GraphQL.newGraphQL(capped).build().execute("{ orders { skuTotals(first: 1) { sku } } }"),
                    "Order.skuTotals");
            var gain = schema(TOTALS, env -> executor.list(model.select(env, plain), Limit.unlimited()));
            groupingError(GraphQL.newGraphQL(gain).build().execute("{ orders { skuTotals { sku items } } }"),
                    "Order.skuTotals");
            var types = TOTALS.replace("orders: [Order!]!", "orders(first: Int): Page!")
                    + "type Page { edges: [Edge!]! } type Edge { node: Order! }";
            var connection = schema(types, env -> model.connection(env, executor, page, 5));
            groupingError(GraphQL.newGraphQL(connection).build()
                    .execute("{ orders(first: 1) { edges { node { skuTotals { sku } } } } }"), "Order.skuTotals");
            assertThat(sql).isEmpty();

            var counts = new HashMap<String, Integer>();
            reference(session, 1).get(0).lines().forEach(line -> counts.merge(line.sku(), 1, Integer::sum));
            assertThat(counts).isNotEmpty();
            var allowed = schema(TOTALS, env -> executor.list(groupedModel.select(env, grouped), Limit.unlimited()));
            var graph = GraphQL.newGraphQL(allowed).build();
            var keysOnly = graph.execute("{ orders { skuTotals { sku } } }");
            assertThat(keysOnly.getErrors()).isEmpty();
            Map<String, List<Map<String, List<Map<String, String>>>>> keys = keysOnly.getData();
            assertThat(keys.get("orders").get(0).get("skuTotals")).containsExactlyInAnyOrderElementsOf(
                    counts.keySet().stream().map(sku -> Map.of("sku", sku)).toList());
            var result = graph.execute("{ orders { skuTotals { sku items } } }");
            assertThat(result.getErrors()).isEmpty();
            Map<String, List<Map<String, List<Map<String, String>>>>> data = result.getData();
            assertThat(data.get("orders")).hasSize(1);
            assertThat(data.get("orders").get(0).get("skuTotals")).containsExactlyInAnyOrderElementsOf(
                    counts.entrySet().stream().map(e -> Map.of("sku", e.getKey(), "items", e.getValue().toString()))
                            .toList());
        }
    }

    @TckTest
    void ac_gql_15_select_and_connection_keep_only_allowed_lines_in_application_order(TckDatabase db) {
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db); var session = inspecting(factory, sql)) {
            var lines = reference(session, 1).get(0).lines();
            assertThat(lines).hasSize(4);
            var first = lines.get(0).id();
            var second = lines.get(1).id();
            var expected = Map.of("lines", List.of(Map.of("id", second.toString()), Map.of("id", first.toString())));
            var plan = FetchPlan.of(QGqlOrder.ALL).values(QGqlOrder.TAGS)
                    .child(QGqlOrder.LINES, FetchPlan.of(QGqlLine.ALL), q -> q
                            .where(f -> f.lte(QGqlLine.ID, second)).orderBy(QGqlLine.ID.desc()).maxPerParent(2));
            var builder = QGqlOrder.query().fetch(plan).where(f -> f.eq(QGqlOrder.ID, 1L)).orderBy(QGqlOrder.ID.asc());
            var list = builder.build();
            var page = builder.keyset().build();
            var executor = ModelQueryExecutor.create(session, OrderEntity.class, ModelQueryConfig.defaults());
            sql.clear();
            var result = execute(schema(SDL, env -> executor.list(MODEL.select(env, list), Limit.unlimited())),
                    new Probe("restricted", "lines { id }", "", ""));
            assertThat((Object) result.getData()).isEqualTo(Map.of("orders", List.of(expected)));
            assertThat(sql).hasSize(2);
            sql.clear();
            var graph = GraphQL.newGraphQL(schema(PAGE, env -> MODEL.connection(env, executor, page, 5))).build();
            var connection = graph.execute("{ orders(first: 1) { edges { node { lines { id } } } } }");
            assertThat(connection.getErrors()).isEmpty();
            assertThat((Object) connection.getData()).isEqualTo(
                    Map.of("orders", Map.of("edges", List.of(Map.of("node", expected)))));
            assertThat(sql).hasSize(2);
        }
    }

    @TckTest
    void ac_gql_16_join_plans_and_enrichers_even_on_unselected_children_fail_before_sql(TckDatabase db) {
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db); var session = inspecting(factory, sql)) {
            var executor = ModelQueryExecutor.create(session, OrderEntity.class, ModelQueryConfig.defaults());
            var base = FetchPlan.of(QGqlOrder.ALL);
            var join = base.join(QGqlOrder.CUSTOMER_JOIN, FetchPlan.of(SelectSet.of(QCustomerView.ID)));
            var enrich = base.enrich(Enricher.of(UnaryOperator.identity(), QGqlOrder.STATUS));
            var nested = base.child(QGqlOrder.LINES, FetchPlan.of(QGqlLine.ALL)
                    .enrich(Enricher.of(UnaryOperator.identity(), QGqlLine.SKU)));
            for (var plan : List.of(join, enrich, nested)) {
                var builder = QGqlOrder.query().fetch(plan).orderBy(QGqlOrder.ID.asc());
                var list = builder.build();
                var page = builder.keyset().build();
                sql.clear();
                var schema = schema(SDL, env -> executor.list(MODEL.select(env, list), Limit.unlimited()));
                var connection = schema(PAGE, env -> MODEL.connection(env, executor, page, 5));
                var request = "{ orders(first: 1) { edges { node { id } } } }";
                for (var result : List.of(GraphQL.newGraphQL(schema).build().execute("{ orders { id } }"),
                        GraphQL.newGraphQL(connection).build().execute(request))) {
                    assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(
                            ExceptionWhileDataFetching.class, error -> assertThat(error.getException())
                                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1323)));
                }
                assertThat(sql).isEmpty();
            }
        }
    }

    @TckTest
    void ac_gql_02_fifty_parents_and_their_children_take_two_statements(TckDatabase db) {
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db); var session = inspecting(factory, sql)) {
            var reference = reference(session, 50);
            assertThat(reference).hasSize(50).allSatisfy(order -> assertThat(order.lines()).hasSize(4));
            compare(session, sql, new Probe("q4", "id lines { sku }", "id", "order_id id product_code"), reference);
        }
    }

    @TckTest
    void ac_gql_03_typename_alone_distinguishes_a_missing_join_from_an_empty_payload(TckDatabase db) {
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db); var session = inspecting(factory, sql)) {
            var reference = reference(session, 3);
            assertThat(reference).extracting(order -> order.customer().isPresent()).containsExactly(false, false, true);
            compare(session, sql, new Probe("join", "customer { __typename }", "id id", ""), reference);
        }
    }

    @TckTest
    void ac_gql_17_first_caps_each_parent_and_keeps_application_restrictions(TckDatabase db) {
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db); var session = inspecting(factory, sql)) {
            var orders = reference(session, 2);
            var ids = new ArrayList<Long>();
            orders.get(0).lines().stream().limit(3).map(GqlLine::id).forEach(ids::add);
            ids.add(orders.get(1).lines().get(0).id());
            var executor = ModelQueryExecutor.create(session, OrderEntity.class, ModelQueryConfig.defaults());
            var base = FetchPlan.of(QGqlOrder.ALL);
            var lines = FetchPlan.of(QGqlLine.ALL);
            var loud = base.child(QGqlOrder.LINES, lines, q -> q.where(f -> f.in(QGqlLine.ID, ids)).maxPerParent(2));
            var quiet = base.child(QGqlOrder.LINES, lines, q -> q.firstPerParent(1));
            var builder = QGqlOrder.query().where(f -> f.lte(QGqlOrder.ID, 2L)).orderBy(QGqlOrder.ID.asc());
            var limited = builder.fetch(loud).build();
            var strict = builder.fetch(quiet).build();
            var schema = schema(SDL, env -> executor.list(MODEL.select(env, limited), Limit.unlimited()));
            var expected = orders.stream().map(order -> Map.of("lines", order.lines().stream()
                    .filter(line -> ids.contains(line.id())).limit(2).map(line -> Map.of("id", line.id().toString()))
                    .toList())).toList();
            assertThat(expected.get(0).get("lines")).hasSize(2);
            assertThat(expected.get(1).get("lines")).hasSize(1);
            var result = execute(schema, new Probe("cap", "lines(first: 2) { id }", "", ""));
            assertThat((Object) result.getData()).isEqualTo(Map.of("orders", expected));
            var one = orders.stream().map(order -> Map.of("lines",
                    List.of(Map.of("id", order.lines().get(0).id().toString())))).toList();
            var smaller = schema(SDL, env -> executor.list(MODEL.select(env, strict), Limit.unlimited()));
            for (var arg : List.of("", "(first: null)", "(first: 3)")) {
                var rows = execute(smaller, new Probe("strict", "lines" + arg + " { id }", "", ""));
                assertThat((Object) rows.getData()).isEqualTo(Map.of("orders", one));
            }
            var defaults = schema(SDL.replace("first: Int", "first: Int = 1"), fetcher(session, 2, false));
            var rows = execute(defaults, new Probe("default", "lines { id }", "", ""));
            assertThat((Object) rows.getData()).isEqualTo(Map.of("orders", one));
        }
    }

    @TckTest
    void ac_fch_63_first_across_a_collection_orders_by_columns_the_client_did_not_select(TckDatabase db) {
        var model = GraphQlModel.<LabelEntity, Long, GqlLabel>of("Label", QGqlLabel.fields())
                .child(QGqlLabel.ORDERS, GraphQlModel.of("Order", QGqlOrder.fields()));
        var application = QGqlLabel.query().orderBy(QGqlLabel.ID.asc())
                .fetch(FetchPlan.of(QGqlLabel.ALL).child(QGqlLabel.ORDERS, FetchPlan.of(QGqlOrder.ALL),
                        q -> q.orderBy(QGqlOrder.CUSTOMER_NAME.desc(), QGqlOrder.STATUS.asc()).unbounded())).build();
        var sdl = """
                type Query { labels: [Label!]! }
                type Label { id: ID!, orders(first: Int): [Order!]! }
                type Order { id: ID!, status: String! }
                """;
        try (var factory = JoinTestSupport.sessionFactory(db); var session = factory.openSession()) {
            var orders = new HashMap<Long, List<Map<String, String>>>();
            for (var row : session.createQuery("select l.id, o.id from LabelEntity l join l.orders o "
                    + "left join o.referrer r order by l.id, r.name desc, o.status, o.id", Object[].class)
                    .getResultList()) {
                orders.computeIfAbsent((Long) row[0], ignored -> new ArrayList<>())
                        .add(Map.of("id", row[1].toString()));
            }
            assertThat(orders.values()).anySatisfy(rows -> assertThat(rows).hasSizeGreaterThan(2));
            var expected = session.createQuery("select l.id from LabelEntity l order by l.id", Long.class)
                    .getResultList().stream().map(id -> Map.of("orders",
                            orders.getOrDefault(id, List.of()).stream().limit(2).toList())).toList();
            var executor = ModelQueryExecutor.create(session, LabelEntity.class, ModelQueryConfig.defaults());
            var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("labels",
                    env -> executor.list(model.select(env, application), Limit.unlimited())));
            var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), wiring.build());
            model.check(schema);
            var result = GraphQL.newGraphQL(schema).build().execute("{ labels { orders(first: 2) { id } } }");
            assertThat(result.getErrors()).isEmpty();
            assertThat((Object) result.getData()).isEqualTo(Map.of("labels", expected));
        }
    }

    @TckTest
    void ac_gql_17_conflicting_or_unsupported_arguments_fail_before_sql(TckDatabase db) {
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db); var session = inspecting(factory, sql)) {
            var plan = FetchPlan.of(QGqlOrder.ALL).child(QGqlOrder.LINES, FetchPlan.of(QGqlLine.ALL),
                    q -> q.maxPerParent(2));
            var application = QGqlOrder.query().fetch(plan).build();
            var executor = ModelQueryExecutor.create(session, OrderEntity.class, ModelQueryConfig.defaults());
            var schema = schema(SDL.replace("first: Int", "first: Int, after: String"),
                    env -> executor.list(MODEL.select(env, application), Limit.unlimited()));
            var graph = GraphQL.newGraphQL(schema).build();
            for (var fields : List.of("lines(first: 3)", "lines(first: 0)", "lines(after: null)",
                    "a: lines { id } b: lines(first: 1)", "a: lines(first: 1) { id } b: lines(first: 2)")) {
                sql.clear();
                var result = graph.execute("{ orders { " + fields + " { id } } }");
                assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(
                        ExceptionWhileDataFetching.class, error -> assertThat(error.getException())
                                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                                    assertThat(e.code()).isEqualTo(MqCode.MQ1323);
                                    assertThat(e.getMessage()).contains("Order.lines");
                                    if (fields.equals("lines(first: 3)")) {
                                        assertThat(e.getMessage()).contains("maxPerParent(2)");
                                    }
                                }));
                assertThat(sql).isEmpty();
            }
        }
    }

    @Test
    void ac_gql_18_check_accepts_only_integer_first_on_registered_child_lists() {
        MODEL.check(schema(SDL, env -> List.of()));
        MODEL.check(schema(SDL.replace("first: Int", "first: Int!"), env -> List.of()));
        for (var type : List.of("String", "[Int]", "Float!")) {
            var changed = SDL.replace("first: Int", "first: " + type + ", after: ID, last: Int")
                    .replace("tags:", "tags(first: Int):").replace("status: String!", "status: Int");
            var schema = schema(changed, env -> List.of());
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> MODEL.check(schema))
                    .isInstanceOfSatisfying(ModelQueryConfigurationException.class, e -> {
                        assertThat(e.code()).isEqualTo(MqCode.MQ4020);
                        assertThat(e.getMessage()).contains("Order.lines: unsupported child argument first: " + type,
                                "Order.lines: unsupported child argument after: ID",
                                "Order.lines: unsupported child argument last: Int", "Order.tags", "Order.status");
                    });
        }
    }

    @TckTest
    void ac_gql_04_child_arguments_and_changed_schema_fail_before_sql(TckDatabase db) {
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db); var session = inspecting(factory, sql)) {
            String changed = SDL.replace("first: Int", "first: String, after: String")
                    .replace("tags:", "tags(first: String):")
                    .replace("status: String!", "status: Int absent: String")
                    .replace("customer: Customer", "customer: Customer!");
            var schema = schema(changed, fetcher(session, 3, false));
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> MODEL.check(schema))
                    .isInstanceOfSatisfying(ModelQueryConfigurationException.class, e -> {
                        assertThat(e.code()).isEqualTo(MqCode.MQ4020);
                        assertThat(e.getMessage()).contains("Order.status", "Order.absent", "Order.customer");
                    });
            var graph = GraphQL.newGraphQL(schema).build();
            for (String fields : List.of("tags", "lines { id }", "lines(first: null) { id }",
                    "lines(after: \"x\") { sku }", "absent", "status", "customer { name }")) {
                sql.clear();
                var result = graph.execute("{ orders { " + fields + " } }");
                assertThat(result.getErrors()).singleElement().isInstanceOfSatisfying(
                        ExceptionWhileDataFetching.class, error -> assertThat(error.getException())
                                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1323)));
                assertThat(sql).isEmpty();
            }
        }
    }

    @TckTest
    void ac_gql_03_composite_keys_keep_a_null_payload_and_a_missing_ancestor_distinct(TckDatabase db) {
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db, GqlNodeEntity.class);
                var session = inspecting(factory, sql)) {
            var model = GraphQlModel.<GqlNodeEntity, List<Object>, GqlNode>of("Node", QGqlNode.fields());
            var executor = ModelQueryExecutor.create(session, GqlNodeEntity.class, ModelQueryConfig.defaults());
            var application = QGqlNode.query().select(com.rey.modelquery.core.SelectSet.of(QGqlNode.ID))
                    .orderBy(QGqlNode.ID.asc()).build();
            var schema = schema("""
                    type Query { orders: [Node!]! }
                    type Node { parent: Parent }
                    type Parent { payload: ID parent: Ancestor }
                    type Ancestor { id: ID }
                    """, env -> executor.list(model.select(env, application), Limit.unlimited()));
            model.check(schema);
            var graph = GraphQL.newGraphQL(schema).build();
            sql.clear();
            var result = graph.execute("{ orders { parent { parent { __typename } } } }");
            assertThat(result.getErrors()).isEmpty();
            assertThat(sql).hasSize(1);
            projection(sql.get(0), "tenant_id id tenant_id id tenant_id id");
            Map<String, List<Map<String, Object>>> data = result.getData();
            var missing = java.util.Collections.singletonMap("parent", (Object) null);
            var present = Map.of("parent", Map.of("__typename", "Ancestor"));
            assertThat(data.get("orders")).extracting(row -> row.get("parent"))
                    .containsExactly(null, missing, missing, present, present, present);
            var payload = graph.execute("{ orders { parent { payload } } }");
            assertThat(payload.getErrors()).isEmpty();
            data = payload.getData();
            assertThat(data.get("orders").get(1).get("parent"))
                    .isEqualTo(java.util.Collections.singletonMap("payload", null));
        }
    }

    @TckTest
    void ac_gql_03_inner_class_join_retains_its_presence_key(TckDatabase db) {
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db); var session = inspecting(factory, sql)) {
            var model = GraphQlModel.<OrderItemEntity, Long, GqlLine>of("Line", QGqlLine.fields());
            var executor = ModelQueryExecutor.create(session, OrderItemEntity.class, ModelQueryConfig.defaults());
            var application = QGqlLine.query().select(QGqlLine.ALL).where(f -> f.eq(QGqlLine.ID, 1L)).build();
            var schema = schema("type Query { orders: [Line!]! } type Line { order: Order } type Order { id: ID }",
                    env -> executor.list(model.select(env, application), Limit.unlimited()));
            model.check(schema);
            sql.clear();
            var result = GraphQL.newGraphQL(schema).build().execute("{ orders { order { __typename } } }");
            assertThat(result.getErrors()).isEmpty();
            assertThat(result.toSpecification()).isEqualTo(
                    Map.of("data", Map.of("orders", List.of(Map.of("order", Map.of("__typename", "Order"))))));
            assertThat(sql).hasSize(1);
            projection(sql.get(0), "id id");
        }
    }

    private static Session inspecting(SessionFactory factory, List<String> sql) {
        return factory.withOptions().statementInspector((StatementInspector) statement -> {
            sql.add(statement);
            return statement;
        }).openSession();
    }

    private static GraphQLSchema schema(String sdl, DataFetcher<?> orders) {
        var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("orders", orders));
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), wiring.build());
    }

    private static DataFetcher<?> fetcher(EntityManager em, int size, boolean page) {
        var executor = ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults());
        var builder = QGqlOrder.query().select(QGqlOrder.ALL).where(f -> f.lte(QGqlOrder.ID, (long) size))
                .orderBy(QGqlOrder.ID.asc());
        var application = (page ? builder.keyset() : builder).build();
        return env -> {
            var query = MODEL.select(env, application);
            return page ? executor.page(query, KeysetSpec.first(size)).content()
                    : executor.list(query, Limit.unlimited());
        };
    }

    private static void compare(EntityManager em, List<String> sql, Probe probe, List<GqlOrder> reference) {
        var expected = execute(schema(SDL, env -> reference), probe);
        for (boolean page : List.of(false, true)) {
            sql.clear();
            var actual = execute(schema(SDL, fetcher(em, reference.size(), page)), probe);
            assertThat(actual.toSpecification()).as("%s page=%s", probe.id(), page)
                    .isEqualTo(expected.toSpecification());
            assertThat(sql).as(probe.id()).hasSize(probe.lineColumns().isEmpty() ? 1 : 2);
            projection(sql.get(0), probe.columns());
            if (!probe.lineColumns().isEmpty()) {
                projection(sql.get(1), probe.lineColumns());
            }
        }
    }

    private static ExecutionResult execute(GraphQLSchema schema, Probe probe) {
        MODEL.check(schema);
        var result = GraphQL.newGraphQL(schema).build().execute(probe.input());
        assertThat(result.getErrors()).as(probe.id()).isEmpty();
        return result;
    }

    private static void projection(String statement, String expected) {
        String sql = statement.toLowerCase(Locale.ROOT);
        String select = sql.substring(sql.indexOf("select ") + 7, sql.indexOf(" from "));
        var columns = Arrays.stream(select.split(",")).map(String::trim)
                .map(column -> column.substring(column.lastIndexOf('.') + 1)).toList();
        assertThat(columns).as(statement).containsExactlyInAnyOrder(expected.split(" "));
    }

    private static List<GqlOrder> reference(EntityManager em, int size) {
        var lines = new HashMap<Long, List<GqlLine>>();
        for (var row : em.createQuery("select i.order.id, i.id, i.productCode, i.quantity from OrderItemEntity i "
                + "where i.order.id <= :size order by i.id", Object[].class).setParameter("size", (long) size)
                .getResultList()) {
            lines.computeIfAbsent((Long) row[0], ignored -> new ArrayList<>())
                    .add(new GqlLine((Long) row[1], (String) row[2], (Integer) row[3], Optional.empty()));
        }
        var orders = em.createQuery("select o.id, o.status, c.id, c.name from OrderEntity o left join o.referrer c "
                + "where o.id <= :size order by o.id", Object[].class).setParameter("size", (long) size)
                .getResultList();
        assertThat(orders).hasSize(size);
        return orders.stream().map(row -> new GqlOrder((Long) row[0], (String) row[1],
                Optional.ofNullable((Long) row[2]).map(id -> new CustomerView(id, (String) row[3], null)),
                lines.get(row[0]), List.of())).toList();
    }
}
