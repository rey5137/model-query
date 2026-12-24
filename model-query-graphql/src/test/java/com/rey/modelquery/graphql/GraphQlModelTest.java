package com.rey.modelquery.graphql;

import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValueChildField;
import graphql.GraphQL;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GraphQlModelTest {

    enum State { OPEN, CLOSED }

    record Line(Long orderId, String sku) {}

    record Order(Long id, List<Line> lines) {}

    private static final TableField<Order, Order> ROOT = TableField.root(Order.class);
    private static final TableField<Line, Line> ITEMS = TableField.root(Line.class);
    private static final ColumnField<Order, Order, Long> ID = ColumnField.of(Order.class, ROOT, "id", Long.class);
    private static final ColumnField<Line, Line, Long> FK = ColumnField.of(Line.class, ITEMS, "orderId", Long.class);
    private static final ColumnField<Line, Line, String> SKU = ColumnField.of(Line.class, ITEMS, "sku", String.class);

    private record Lines(String name, boolean isToMany) implements ChildField<Order, Line> {
        @Override
        public ColumnField<Order, ?, ?> key() {
            return ID;
        }

        @Override
        public Optional<ColumnField<Line, ?, ?>> foreignKey() {
            return Optional.of(FK);
        }

        @Override
        public Optional<TableField<?, ?>> through() {
            return Optional.empty();
        }

        @Override
        public ModelQuery.Builder<?, ?, Line> query() {
            return ModelQuery.builder(ITEMS, row -> new Line(row.get(FK), row.get(SKU)));
        }

        @Override
        public Order with(Order parent, List<Line> children) {
            return new Order(parent.id(), children);
        }
    }

    private static final TableField<Order, Order> BUYER =
            TableField.<Order, Order>join(ROOT, "buyer", LEFT).named("buyer").presentBy(PrimaryKey.of(ID));
    private static final Lines LINES = new Lines("lines", true);
    private static final Lines LINE = new Lines("line", false);
    private static final FieldIndex<Order> FIELDS = FieldIndex.builder(Order.class)
            .select(ID, ColumnField.of(Order.class, ROOT, "price", Double.class),
                    ColumnField.of(Order.class, ROOT, "qty", Short.class),
                    ColumnField.of(Order.class, ROOT, "token", UUID.class),
                    ColumnField.of(Order.class, ROOT, "active", Boolean.class),
                    ColumnField.of(Order.class, ROOT, "state", State.class),
                    ColumnField.of(Order.class, BUYER, "name", String.class).named("name"))
            .child(LINES).build();
    private static final GraphQlModel<Order, Long, Order> BASE = GraphQlModel.of("Order", FIELDS);
    private static final GraphQlModel<Line, Long, Line> CHILD =
            GraphQlModel.of("Line", FieldIndex.builder(Line.class).select(SKU).build());
    private static final GraphQlModel<Order, Long, Order> MODEL = BASE.child(LINES, CHILD);

    private static GraphQLSchema schema(String fields, String line) {
        return schema(fields, line, RuntimeWiring.newRuntimeWiring().build());
    }

    private static GraphQLSchema schema(String fields, String line, RuntimeWiring wiring) {
        var registry = new SchemaParser().parse("""
                type Query { orders: [Order] }
                enum State { OPEN CLOSED }
                type Order { %s }
                type Buyer { name: String! }
                type Line { %s }
                type LineConnection { nodes: [Line!]! }
                """.formatted(fields, line));
        return new SchemaGenerator().makeExecutableSchema(registry, wiring);
    }

    private static DataFetchingEnvironment request(String fields, String selection) {
        var requests = new ArrayList<DataFetchingEnvironment>();
        var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("orders", env -> {
            requests.add(env);
            return List.of();
        })).build();
        var graph = GraphQL.newGraphQL(schema(fields, "sku: String", wiring)).build();
        assertThat(graph.execute("{ orders { " + selection + " } }").getErrors()).isEmpty();
        assertThat(requests).hasSize(1);
        return requests.get(0);
    }

    private static ModelQuery.Builder<Order, Long, Order> orders() {
        return ModelQuery.builder(ROOT, row -> new Order(row.get(ID), List.of())).primaryKey(PrimaryKey.of(ID));
    }

    private static void rejectsSelection(GraphQlModel<Order, Long, Order> model, DataFetchingEnvironment env,
            ModelQuery<Order, Long, Order> application) {
        assertThatThrownBy(() -> model.select(env, application))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        error -> assertThat(error.code()).isEqualTo(MqCode.MQ1323));
    }

    private static void rejects(GraphQlModel<?, ?, ?> model, GraphQLSchema schema, String... occurrences) {
        assertThatThrownBy(() -> model.check(schema))
                .isInstanceOfSatisfying(ModelQueryConfigurationException.class, error -> {
                    assertThat(error.code()).isEqualTo(MqCode.MQ4020);
                    for (var occurrence : occurrences) {
                        assertThat(error.getMessage()).containsOnlyOnce(occurrence);
                    }
                });
    }

    @Test
    void ac_gql_05_child_registration_requires_the_element_model_at_compile_time(@TempDir Path dir) throws IOException {
        var source = dir.resolve("Registration.java");
        var compiler = ToolProvider.getSystemJavaCompiler();
        for (String model : List.of("Line", "Order")) {
            Files.writeString(source, """
                    import com.rey.modelquery.core.ChildField;
                    import com.rey.modelquery.graphql.GraphQlModel;
                    class Registration {
                        record Order(String id) {}
                        record Line(String id) {}
                        void register(GraphQlModel<?, ?, Order> parent, ChildField<Order, Line> lines,
                                GraphQlModel<?, ?, %s> mapping) {
                            parent.child(lines, mapping);
                        }
                    }
                    """.formatted(model));
            var errors = new ByteArrayOutputStream();
            int exit = compiler.run(null, null, errors, "-proc:none", "-d", dir.toString(), source.toString());
            assertThat(exit).as(errors.toString()).isEqualTo(model.equals("Line") ? 0 : 1);
            if (exit != 0) {
                assertThat(errors.toString()).contains("parent.child(lines, mapping)", "Line", "Order");
            }
        }
    }

    @Test
    void ac_gql_05_wrong_index_entry_fails_at_check_and_at_selection_without_check() {
        var model = BASE.child(new Lines("lines", false), CHILD);
        rejects(model, schema("lines: [Line]", "sku: String"), "Order.lines: registered child does not match");
        rejectsSelection(model, request("lines: [Line]", "lines { sku }"), orders().select(SelectSet.of(ID)).build());
        rejects(BASE.child(LINE, CHILD), schema("id: ID", "sku: String"), "Order.line: registered child");
    }

    @Test
    void ac_gql_05_matching_schema_ignores_column_nullability() {
        MODEL.check(schema("id: ID! price: Float qty: Int token: ID active: Boolean state: State "
                + "buyer: Buyer lines: [Line!]!", "sku: String!"));
    }

    @Test
    void ac_gql_05_each_mismatch_is_named_once_in_one_error_including_children_of_invalid_fields() {
        rejects(MODEL, schema("id: Int absent: String price: [Float] buyer: Buyer! lines: LineConnection",
                        "sku: Boolean missing: ID"),
                "Order.id: Int over Long", "Order.absent: missing", "Order.price: list",
                "Order.buyer: non-null", "Order.lines: expected a list of Line, found LineConnection",
                "Line.sku: Boolean over String", "Line.missing: missing");
        rejects(MODEL, schema("buyer: [Buyer] lines: Line", "sku: String"),
                "Order.buyer: expected a join object", "Order.lines: expected a list of Line, found Line");
        rejects(GraphQlModel.of("Missing", FIELDS), schema("id: ID", "sku: String"), "Missing: missing object type");
    }

    record Tagged(Long id, State state, List<State> history) {}

    enum Bodied {
        PLAIN, SPECIAL {
            @Override
            public String toString() {
                return "special";
            }
        }
    }

    private static final class States implements ValueChildField<Tagged, State> {
        @Override
        public String name() {
            return "history";
        }

        @Override
        public ColumnField<Tagged, ?, ?> key() {
            throw new UnsupportedOperationException();
        }

        @Override
        public TableField<?, ?> owner() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String attribute() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Class<State> elementType() {
            return State.class;
        }

        @Override
        public boolean isOrdered() {
            return false;
        }

        @Override
        public boolean ordersByValue() {
            return false;
        }

        @Override
        public Tagged with(Tagged parent, List<State> values) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void ac_gql_22_a_value_childs_enum_elements_must_be_declared_too() {
        var fields = FieldIndex.builder(Tagged.class).valueChild(new States()).build();
        var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("""
                type Query { tagged: Tagged }
                enum State { OPEN }
                type Tagged { history: [State!]! }
                """), RuntimeWiring.newRuntimeWiring().build());
        rejects(GraphQlModel.<Tagged, Long, Tagged>of("Tagged", fields), schema,
                "Tagged.history: State over State: missing values CLOSED");
    }

    @Test
    void ac_gql_22_an_sdl_enum_must_declare_every_java_constant() {
        var table = TableField.root(Tagged.class);
        var state = ColumnField.of(Tagged.class, table, "state", State.class);
        var fields = FieldIndex.builder(Tagged.class)
                .select(state)
                .select(ColumnField.of(Tagged.class, table, "history", Bodied.class))
                .build();
        var model = GraphQlModel.<Tagged, Long, Tagged>of("Tagged", fields);
        var matching = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("""
                type Query { tagged: Tagged }
                enum State { OPEN CLOSED RETIRED }
                enum Bodied { PLAIN SPECIAL }
                type Tagged { state: State history: Bodied }
                """), RuntimeWiring.newRuntimeWiring().build());
        model.check(matching);
        var missing = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("""
                type Query { tagged: Tagged }
                enum State { OPEN }
                enum Bodied { OTHER }
                type Tagged { state: State history: Bodied }
                """), RuntimeWiring.newRuntimeWiring().build());
        rejects(model, missing, "Tagged.state: State over State: missing values CLOSED",
                "Tagged.history: Bodied over Bodied: missing values PLAIN, SPECIAL");

        var requests = new ArrayList<DataFetchingEnvironment>();
        var graph = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("""
                type Query { tagged: Tagged }
                enum State { OPEN }
                type Tagged { state: State }
                """), RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("tagged", env -> {
                    requests.add(env);
                    return null;
                })).build())).build();
        assertThat(graph.execute("{ tagged { state } }").getErrors()).isEmpty();
        var id = ColumnField.of(Tagged.class, table, "id", Long.class);
        var query = ModelQuery.builder(table, row -> new Tagged(row.get(id), row.get(state), List.of()))
                .select(SelectSet.of(id, state)).primaryKey(PrimaryKey.of(id)).build();
        assertThatThrownBy(() -> model.select(requests.get(0), query))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        error -> assertThat(error.code()).isEqualTo(MqCode.MQ1323))
                .hasMessageContaining("missing values CLOSED");
    }

    @Test
    void ac_gql_05_an_exposed_column_does_not_make_a_keyless_join_mappable() {
        var buyer = TableField.<Order, Order>join(ROOT, "buyer", LEFT).named("buyer");
        var fields = FieldIndex.builder(Order.class)
                .select(ColumnField.of(Order.class, buyer, "name", String.class).named("name")).build();
        rejects(GraphQlModel.of("Order", fields), schema("buyer: Buyer", "sku: String"),
                "Order.buyer: missing field or join presence key");
    }

    @Test
    void ac_gql_05_child_and_scalar_registration_leave_prior_mappings_unchanged() {
        var schema = schema("token: String lines: [Line]", "sku: String");
        var custom = MODEL.scalar(UUID.class, "String");
        custom.check(schema);
        rejects(BASE, schema, "Order.lines: missing child mapping", "Order.token: String over UUID");
        rejects(MODEL, schema, "Order.token: String over UUID");
        assertThat(custom).isNotSameAs(MODEL);
        assertThat(MODEL).isNotSameAs(BASE);
    }

    @Test
    void ac_gql_01_selection_cannot_drop_implicit_grouping() {
        var env = request("id: ID", "__typename");
        var aggregate = orders().select(SelectSet.of(Agg.<Order>count(ROOT))).build();
        assertThat(aggregate.isGrouped()).isTrue();
        rejectsSelection(MODEL, env, aggregate);
        var grouped = orders().select(SelectSet.of(ID)).groupBy(ID).build();
        var selected = MODEL.select(request("id: ID", "id"), grouped);
        assertThat(selected.isGrouped()).isTrue();
        assertThat(selected.groupBy()).containsExactly(ID);
    }

    @Test
    void ac_gql_01_a_child_takes_precedence_over_a_named_set() {
        var index = FieldIndex.builder(Order.class).select(ID).set("lines", SelectSet.of(ID))
                .child(LINES).build();
        var model = GraphQlModel.<Order, Long, Order>of("Order", index).child(LINES, CHILD);
        model.check(schema("lines: [Line]", "sku: String"));
        var selected = model.select(request("lines: [Line]", "lines { sku }"),
                orders().select(SelectSet.of(ID)).build());
        var plan = selected.fetch().orElseThrow();
        assertThat(plan.select().isEmpty()).isTrue();
        assertThat(plan.childLoads()).singleElement().satisfies(load -> assertThat(load.field().name())
                .isEqualTo("lines"));
    }

    @Test
    void ac_gql_05_a_to_one_child_cannot_back_a_list() {
        var index = FieldIndex.builder(Order.class).child(LINE).build();
        var model = GraphQlModel.<Order, Long, Order>of("Order", index).child(LINE, CHILD);
        rejects(model, schema("line: [Line]", "sku: String"), "Order.line: to-one child");
        rejectsSelection(model, request("line: [Line]", "line { sku }"),
                orders().select(SelectSet.of(ID)).build());
    }

    @Test
    void ac_gql_05_conflicting_join_keys_are_reported_alongside_other_errors() {
        var other = BUYER.presentBy(PrimaryKey.of(ColumnField.of(Order.class, ROOT, "otherId", Long.class)));
        var index = FieldIndex.builder(Order.class).select(ID)
                .joinSet(BUYER, SelectSet.of(ID)).joinSet(other, SelectSet.of(ID)).build();
        var model = GraphQlModel.<Order, Long, Order>of("Order", index);
        rejects(model, schema("buyer: Buyer absent: String", "sku: String"),
                "Order.buyer: incompatible join definitions or presence keys", "Order.absent: missing");
        rejectsSelection(model, request("buyer: Buyer", "buyer { __typename }"),
                orders().select(SelectSet.of(ID)).build());
    }

    @Test
    void ac_gql_05_multiple_custom_scalars_for_one_java_type_are_additive() {
        var strings = BASE.scalar(Long.class, "String");
        var both = strings.scalar(Long.class, "Float");
        both.check(schema("id: String", "sku: String"));
        both.check(schema("id: Float", "sku: String"));
        rejects(strings, schema("id: Float", "sku: String"), "Order.id: Float over Long");
    }
}
