package com.rey.modelquery.tck.gql;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.KeysetSlice;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.graphql.GraphQlConnection;
import com.rey.modelquery.graphql.GraphQlModel;
import com.rey.modelquery.jpa.ForwardingModelQueryExecutor;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import graphql.ExceptionWhileDataFetching;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.stream.LongStream;
import org.hibernate.Session;
import org.hibernate.resource.jdbc.spi.StatementInspector;

class GqlConnectionTest {

    private static final GraphQlModel<OrderItemEntity, Long, GqlLine> MODEL =
            GraphQlModel.of("Line", QGqlLine.fields());
    private static final String SDL = """
            type Query { lines(first: Int, after: String, last: Int, before: String): Connection }
            type Connection { edges: [Edge!]!, pageInfo: PageInfo!, totalCount: Int, nodes: [Line!] }
            type Edge { cursor: String!, node: Line!, extra: Int }
            type Line { id: ID!, quantity: Int!, sku: String! }
            type PageInfo {
              hasNextPage: Boolean!
              hasPreviousPage: Boolean!
              startCursor: String
              endCursor: String
            }
            """;
    private static final String FIELDS = "edges { cursor node { id } } "
            + "pageInfo { hasPreviousPage hasNextPage startCursor endCursor }";

    private static ModelQuery<OrderItemEntity, Long, GqlLine> lines(long limit, boolean composite) {
        var builder = QGqlLine.query().select(QGqlLine.ALL).where(f -> f.lte(QGqlLine.ID, limit)).keyset();
        return composite ? builder.orderBy(QGqlLine.QUANTITY.asc(), QGqlLine.ID.desc()).build()
                : builder.orderBy(QGqlLine.ID.asc()).build();
    }

    private static final class Requests {
        private final List<String> sql;
        private final GraphQL graph;
        private GraphQlConnection<GqlLine> result;
        private List<String> encoded;
        private List<?> selected;
        private Map<String, Object> data;

        Requests(Session session, List<String> sql, ModelQuery<OrderItemEntity, Long, GqlLine> query) {
            this.sql = sql;
            var delegate = ModelQueryExecutor.create(session, OrderItemEntity.class, ModelQueryConfig.defaults());
            var executor = new ForwardingModelQueryExecutor<>(delegate) {
                @Override
                public <M> KeysetSlice<M> page(ModelQuery<OrderItemEntity, ?, M> q, KeysetSpec spec) {
                    selected = List.copyOf(q.select().fields());
                    var page = super.page(q, spec);
                    encoded = page.cursors();
                    return page;
                }
            };
            var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("lines", env -> {
                result = MODEL.connection(env, executor, query, 100);
                return result;
            }));
            var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring.build());
            graph = GraphQL.newGraphQL(schema).build();
        }

        ExecutionResult execute(String args, String fields) {
            sql.clear();
            result = null;
            encoded = null;
            return graph.execute("{ lines" + (args.isEmpty() ? "" : "(" + args + ")") + " { " + fields + " } }");
        }

        GraphQlConnection<GqlLine> read(String args, String fields, int statements) {
            var response = execute(args, fields);
            assertThat(response.getErrors()).isEmpty();
            assertThat(sql).hasSize(statements);
            Map<String, Map<String, Object>> root = response.getData();
            data = root.get("lines");
            assertThat(data).isNotEmpty();
            assertThat(result).isNotNull();
            return result;
        }

        GraphQlConnection<GqlLine> page(String args) {
            return read(args, FIELDS, 1);
        }

        void rejects(String args, MqCode code) {
            var response = execute(args, FIELDS + " totalCount");
            assertThat(response.getErrors()).singleElement().isInstanceOfSatisfying(
                    ExceptionWhileDataFetching.class, error -> {
                        if (code == MqCode.MQ1322) {
                            assertThat(error.getException()).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                    e -> assertThat(e.code()).isEqualTo(code));
                        } else {
                            assertThat(error.getException()).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    e -> assertThat(e.code()).isEqualTo(code));
                        }
                    });
            assertThat(sql).isEmpty();
        }
    }

    private static void withSession(TckDatabase db, BiConsumer<Session, List<String>> test) {
        var sql = new ArrayList<String>();
        StatementInspector inspector = statement -> {
            sql.add(statement);
            return statement;
        };
        try (var factory = JoinTestSupport.sessionFactory(db);
                var session = factory.withOptions().statementInspector(inspector).openSession()) {
            test.accept(session, sql);
        }
    }

    private static List<Long> ids(GraphQlConnection<GqlLine> page) {
        return page.edges().stream().map(edge -> edge.node().id()).toList();
    }

    private static void flags(GraphQlConnection<GqlLine> page, boolean previous, boolean next) {
        var info = page.pageInfo();
        assertThat(info.hasPreviousPage()).isEqualTo(previous);
        assertThat(info.hasNextPage()).isEqualTo(next);
        if (page.edges().isEmpty()) {
            assertThat(info.startCursor()).isEmpty();
            assertThat(info.endCursor()).isEmpty();
        } else {
            assertThat(info.startCursor()).contains(page.edges().get(0).cursor());
            assertThat(info.endCursor()).contains(page.edges().get(page.edges().size() - 1).cursor());
        }
    }

    @TckTest
    void ac_gql_06_walks_visit_every_row_once_in_both_directions(TckDatabase db) {
        withSession(db, (session, sql) -> {
            var requests = new Requests(session, sql, lines(1000, false));
            var expected = LongStream.rangeClosed(1, 1000).boxed().toList();
            for (int size : List.of(1, 20, 100)) {
                for (boolean backward : List.of(false, true)) {
                    String position = "";
                    var visited = new ArrayList<Long>();
                    for (int offset = 0; offset < expected.size(); offset += size) {
                        var page = requests.page((backward ? "last:" : "first:") + size + position);
                        assertThat(page.edges()).hasSize(size);
                        boolean more = offset + size < expected.size();
                        flags(page, backward && more, !backward && more);
                        visited.addAll(backward ? 0 : visited.size(), ids(page));
                        position = backward ? " before:\"" + page.pageInfo().startCursor().orElseThrow() + "\""
                                : " after:\"" + page.pageInfo().endCursor().orElseThrow() + "\"";
                    }
                    assertThat(visited).containsExactlyElementsOf(expected);
                }
            }
        });
    }

    @TckTest
    void ac_gql_07_each_edge_seeks_both_ways_with_a_hidden_composite_order(TckDatabase db) {
        withSession(db, (session, sql) -> {
            var requests = new Requests(session, sql, lines(12, true));
            var expected = session.createQuery("select i.id from OrderItemEntity i where i.id <= 12 "
                    + "order by i.quantity, i.id desc", Long.class).getResultList();
            assertThat(expected).hasSize(12);
            var all = requests.page("last:12");
            assertThat(ids(all)).containsExactlyElementsOf(expected);
            assertThat(requests.selected).isEqualTo(List.of(QGqlLine.ID));
            var wireEdges = all.edges().stream().map(edge -> Map.of("cursor", edge.cursor(),
                    "node", Map.of("id", edge.node().id().toString()))).toList();
            assertThat(requests.data).containsEntry("edges", wireEdges);
            for (int i = 0; i < expected.size(); i++) {
                var edge = all.edges().get(i);
                assertThat(edge.cursor()).isNotBlank();
                var before = requests.page("last:1 before:\"" + edge.cursor() + "\"");
                var after = requests.page("first:1 after:\"" + edge.cursor() + "\"");
                assertThat(ids(before)).isEqualTo(expected.subList(Math.max(i - 1, 0), i));
                assertThat(ids(after)).isEqualTo(expected.subList(i + 1, Math.min(i + 2, expected.size())));
            }
        });
    }

    @TckTest
    void ac_gql_08_invalid_sizes_directions_and_cursors_fail_before_sql(TckDatabase db) {
        withSession(db, (session, sql) -> {
            var requests = new Requests(session, sql, lines(12, false));
            for (String args : List.of("", "first:1 last:1", "first:0", "last:0", "first:-1", "last:-1",
                    "first:101", "last:101", "first:2 before:\"bad\"", "last:2 after:\"bad\"")) {
                requests.rejects(args, MqCode.MQ1322);
            }
            requests.rejects("first:1 after:\"!\"", MqCode.MQ2208);
            requests.rejects("last:1 before:\"\"", MqCode.MQ2208);
            var foreign = new Requests(session, sql, lines(12, true)).page("last:2").edges().get(0).cursor();
            requests.rejects("first:1 after:\"" + foreign + "\"", MqCode.MQ2209);
            requests.rejects("last:1 before:\"" + foreign + "\"", MqCode.MQ2209);
        });
    }

    @TckTest
    void ac_gql_20_unread_connection_fields_fail_before_sql(TckDatabase db) {
        withSession(db, (session, sql) -> {
            var requests = new Requests(session, sql, lines(12, false));
            for (String fields : List.of("nodes { id }", "edges: nodes { id }", "edges { extra }")) {
                var response = requests.execute("first:2", fields + " totalCount");
                assertThat(response.getErrors()).singleElement().isInstanceOfSatisfying(
                        ExceptionWhileDataFetching.class,
                        error -> assertThat(error.getException()).isInstanceOfSatisfying(
                                ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1323)));
                assertThat(sql).isEmpty();
            }
        });
    }

    @TckTest
    void ac_gql_09_look_ahead_and_deleted_boundaries_in_both_directions(TckDatabase db) {
        withSession(db, (session, sql) -> {
            var requests = new Requests(session, sql, lines(5, false));
            session.getTransaction().begin();
            try {
                var first = requests.page("first:3");
                var last = requests.page("last:3");
                flags(first, false, true);
                flags(last, true, false);
                assertThat(ids(first)).containsExactly(1L, 2L, 3L);
                assertThat(ids(last)).containsExactly(3L, 4L, 5L);
                String boundary = first.pageInfo().endCursor().orElseThrow();
                assertThat(last.pageInfo().startCursor()).contains(boundary);
                assertThat(session.createNativeQuery("DELETE FROM order_items WHERE id = 3").executeUpdate())
                        .isEqualTo(1);
                var after = requests.page("first:2 after:\"" + boundary + "\"");
                var before = requests.page("last:2 before:\"" + boundary + "\"");
                assertThat(ids(after)).containsExactly(4L, 5L);
                assertThat(ids(before)).containsExactly(1L, 2L);
                flags(after, false, false);
                flags(before, false, false);
                var empty = requests.page("first:1 after:\"" + after.pageInfo().endCursor().orElseThrow() + "\"");
                assertThat(empty.edges()).isEmpty();
                flags(empty, false, false);
                empty = requests.page("last:1 before:\"" + before.pageInfo().startCursor().orElseThrow() + "\"");
                assertThat(empty.edges()).isEmpty();
                flags(empty, false, false);
            } finally {
                session.getTransaction().rollback();
            }
        });
    }

    @TckTest
    void ac_gql_10_totals_cost_one_extra_statement_and_only_selected_cursors_request_encoding(TckDatabase db) {
        withSession(db, (session, sql) -> {
            var requests = new Requests(session, sql, lines(12, false));
            String nodes = "a: edges { node { id } } b: edges { n: node { sku } }";
            var plain = requests.read("first:3", nodes + " pageInfo { hasNextPage }", 1);
            assertThat(plain.totalCount()).isEmpty();
            assertThat(requests.encoded).isEmpty();
            assertThat(ids(plain)).containsExactly(1L, 2L, 3L);
            assertThat(plain.edges()).allSatisfy(edge -> {
                assertThat(edge.cursor()).isNull();
                assertThat(edge.node().sku()).isNotBlank();
                assertThat(edge.node().quantity()).isNull();
            });
            var counted = requests.read("first:3", nodes + " totalCount", 2);
            assertThat(counted.totalCount()).hasValue(12);
            assertThat(requests.data).containsEntry("totalCount", 12);
            assertThat(requests.encoded).isEmpty();
            var edges = requests.read("last:3", "edges { cursor }", 1);
            assertThat(requests.encoded).hasSize(3);
            assertThat(edges.edges()).extracting(GraphQlConnection.Edge::cursor)
                    .containsExactlyElementsOf(requests.encoded);
            var ends = requests.read("last:3", "pageInfo { startCursor endCursor }", 1);
            assertThat(requests.encoded).hasSize(3);
            assertThat(ends.edges()).extracting(GraphQlConnection.Edge::cursor).containsOnlyNulls();
            assertThat(requests.data).containsEntry("pageInfo", Map.of(
                    "startCursor", edges.edges().get(0).cursor(), "endCursor", edges.edges().get(2).cursor()));
        });
    }
}
