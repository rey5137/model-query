package com.rey.modelquery.tck.gql;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.graphql.GraphQlModel;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.proc.CustomerView;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;

class GqlSelectionTest {

    private static final GraphQlModel<OrderEntity, Long, GqlOrder> MODEL =
            GraphQlModel.<OrderEntity, Long, GqlOrder>of("Order", QGqlOrder.fields())
                    .child("lines", GraphQlModel.of("Line", QGqlLine.fields()));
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
    void ac_gql_04_child_arguments_and_changed_schema_fail_before_sql(TckDatabase db) {
        var sql = new ArrayList<String>();
        try (var factory = JoinTestSupport.sessionFactory(db); var session = inspecting(factory, sql)) {
            String changed = SDL.replace("status: String!", "status: Int absent: String")
                    .replace("customer: Customer", "customer: Customer!");
            var schema = schema(changed, fetcher(session, 3, false));
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> MODEL.check(schema))
                    .isInstanceOfSatisfying(ModelQueryConfigurationException.class, e -> {
                        assertThat(e.code()).isEqualTo(MqCode.MQ4020);
                        assertThat(e.getMessage()).contains("Order.status", "Order.absent", "Order.customer");
                    });
            var graph = GraphQL.newGraphQL(schema).build();
            for (String fields : List.of("lines(first: 2) { sku }", "absent", "status", "customer { name }")) {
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
