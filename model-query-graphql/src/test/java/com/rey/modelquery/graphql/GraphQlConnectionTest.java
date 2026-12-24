package com.rey.modelquery.graphql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.KeysetSlice;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import graphql.GraphQL;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GraphQlConnectionTest {

    record Order(Long id) {}

    private static final TableField<Order, Order> ROOT = TableField.root(Order.class);
    private static final ColumnField<Order, Order, Long> ID = ColumnField.of(Order.class, ROOT, "id", Long.class);
    private static final GraphQlModel<Order, Long, Order> MODEL = GraphQlModel.of("Order",
            FieldIndex.builder(Order.class).select(ID).build());
    private static final ModelQuery<Order, Long, Order> QUERY = ModelQuery.builder(ROOT, row -> new Order(row.get(ID)))
            .select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID)).keyset().orderBy(ID.asc()).build();

    private final List<KeysetSpec> pages = new ArrayList<>();
    private int counts;

    @SuppressWarnings("unchecked")
    private ModelQueryExecutor<Order> executor() {
        return (ModelQueryExecutor<Order>) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {ModelQueryExecutor.class}, (proxy, method, args) -> {
                    if (method.getName().equals("count")) {
                        counts++;
                        return 7L;
                    }
                    assertThat(method.getName()).isEqualTo("page");
                    var spec = (KeysetSpec) args[1];
                    pages.add(spec);
                    return KeysetSlice.of(List.of(new Order(1L), new Order(2L)), spec.size(),
                            Optional.empty(), Optional.empty(),
                            spec.rowCursorsRequested() ? List.of("one", "two") : List.of());
                });
    }

    private GraphQlConnection<Order> read(String arguments, String selection) {
        return read(arguments, selection, 2);
    }

    private GraphQlConnection<Order> read(String arguments, String selection, int maxSize) {
        var registry = new SchemaParser().parse("""
                type Query { orders(first: Int, last: Int, after: String, before: String): Connection }
                type Connection { edges: [Edge!]!, pageInfo: PageInfo!, totalCount: Int, nodes: [Order!], extra: Int }
                type Edge { cursor: String!, node: Order!, foo: String }
                type Order { id: ID! }
                type PageInfo { startCursor: String, endCursor: String, hasNextPage: Boolean! }
                """);
        var requests = new ArrayList<DataFetchingEnvironment>();
        var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("orders", env -> {
            requests.add(env);
            return null;
        })).build();
        var graph = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build();
        assertThat(graph.execute("{ orders" + arguments + " { " + selection + " } }").getErrors()).isEmpty();
        return MODEL.connection(requests.get(0), executor(), QUERY, maxSize);
    }

    @Test
    void ac_gql_08_invalid_arguments_precede_cursor_decoding_and_execution() {
        for (String args : List.of("", "(first: 1 last: 1)", "(first: 0)", "(last: -1)", "(last: 3)",
                "(first: 1 before: \"x\")", "(last: 1 after: \"x\")")) {
            assertThatThrownBy(() -> read(args, "totalCount"))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            error -> assertThat(error.code()).isEqualTo(MqCode.MQ1322));
        }
        assertThat(pages).isEmpty();
        assertThat(counts).isZero();
    }

    @Test
    void ac_gql_08_both_directions_reserve_room_for_the_look_ahead_row() {
        for (String direction : List.of("first", "last")) {
            String args = "(" + direction + ": " + Integer.MAX_VALUE + ")";
            assertThatThrownBy(() -> read(args, "totalCount", Integer.MAX_VALUE))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            error -> assertThat(error.code()).isEqualTo(MqCode.MQ1322))
                    .hasMessageContaining("1.." + (Integer.MAX_VALUE - 1));
        }
        assertThat(pages).isEmpty();
        assertThat(counts).isZero();
        for (String direction : List.of("first", "last")) {
            read("(" + direction + ": " + (Integer.MAX_VALUE - 1) + ")", "edges { node { id } }", Integer.MAX_VALUE);
        }
        assertThat(pages).extracting(KeysetSpec::size).containsExactly(Integer.MAX_VALUE - 1, Integer.MAX_VALUE - 1);
    }

    @Test
    void ac_gql_10_either_end_requests_row_cursors_without_exposing_edge_cursors() {
        for (String end : List.of("startCursor", "endCursor")) {
            var result = read("(last: 2)", "p: pageInfo { position: " + end + " } edges { node { id } }");
            assertThat(result.edges()).extracting(GraphQlConnection.Edge::cursor).containsOnlyNulls();
            assertThat(result.pageInfo().startCursor()).contains("one");
            assertThat(result.pageInfo().endCursor()).contains("two");
            assertThat(result.totalCount()).isEmpty();
        }
        assertThat(pages).hasSize(2).allSatisfy(spec -> {
            assertThat(spec.direction()).isEqualTo(KeysetSpec.Direction.LAST);
            assertThat(spec.rowCursorsRequested()).isTrue();
        });
        assertThat(counts).isZero();
    }

    @Test
    void ac_gql_20_a_field_the_connection_does_not_read_is_refused_before_execution() {
        for (var refused : List.of(
                Map.entry("nodes { id }", "nodes"), Map.entry("edges: nodes { id }", "nodes"),
                Map.entry("totalCount extra", "extra"), Map.entry("edges { node { id } foo }", "edges/foo"),
                Map.entry("... on Connection { e: edges { bar: foo } }", "edges/foo"))) {
            assertThatThrownBy(() -> read("(first: 2)", refused.getKey()))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            error -> assertThat(error.code()).isEqualTo(MqCode.MQ1323))
                    .hasMessageContaining(refused.getValue() + ": a connection reads only");
        }
        assertThat(pages).isEmpty();
        assertThat(counts).isZero();
        read("(first: 2)", "__typename edges { __typename cursor n: node { id } } pageInfo { hasNextPage } "
                + "totalCount");
        assertThat(pages).hasSize(1);
    }

    @Test
    void ac_gql_20_an_argument_of_another_scalar_is_refused_naming_it() {
        for (String name : List.of("first", "last", "after", "before")) {
            Object value = name.equals("first") || name.equals("last") ? 1L : 1;
            var env = (DataFetchingEnvironment) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {DataFetchingEnvironment.class},
                    (proxy, method, args) -> method.getName().equals("getArgument") && args[0].equals(name)
                            ? value : null);
            assertThatThrownBy(() -> MODEL.connection(env, executor(), QUERY, 2))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            error -> assertThat(error.code()).isEqualTo(MqCode.MQ1322))
                    .hasMessageContaining("argument " + name + " must be");
        }
        assertThat(pages).isEmpty();
    }

    @Test
    void ac_gql_10_edge_cursors_and_count_are_independent_of_navigation_flags() {
        var plain = read("(first: 2)", "edges { node { id } } pageInfo { hasNextPage }");
        assertThat(plain.pageInfo().startCursor()).isEmpty();
        assertThat(plain.pageInfo().endCursor()).isEmpty();
        assertThat(plain.totalCount()).isEmpty();
        assertThat(pages.get(0).rowCursorsRequested()).isFalse();
        var result = read("(first: 2)", "e: edges { c: cursor } count: totalCount");
        assertThat(result.edges()).extracting(GraphQlConnection.Edge::cursor).containsExactly("one", "two");
        assertThat(result.totalCount()).hasValue(7);
        assertThat(pages).hasSize(2);
        assertThat(counts).isOne();
    }
}
