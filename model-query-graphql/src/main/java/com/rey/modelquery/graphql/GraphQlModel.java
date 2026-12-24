package com.rey.modelquery.graphql;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.AggregateField;
import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.SelectedField;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * An immutable mapping from a schema object to a model's indexed fields (R-GQL-01, R-GQL-11).
 *
 * @param <E> root entity
 * @param <K> primary key
 * @param <M> result model
 */
@Incubating
public final class GraphQlModel<E, K, M> {

    private record ScalarPair(Class<?> javaType, String graphQlType) {}

    private record Child<M, C>(ChildField<M, C> field, GraphQlModel<?, ?, C> mapping) {
        private FetchPlan<M> attach(FetchPlan<M> plan, List<SelectedField> selection,
                Optional<? extends FetchPlan<?>> application, String path, int first) {
            var existing = application.stream().flatMap(parent -> parent.childLoads().stream())
                    .filter(load -> !load.correlated() && load.field().equals(field)).findFirst();
            var childPath = path + "." + field.name();
            var nested = mapping.plan(selection, existing.flatMap(load -> load.query().fetch()), childPath);
            int max = existing.map(load -> load.maxPerParent()).orElse(0);
            if (max > 0 && first > max) {
                throw new ModelQueryDefinitionException(MqCode.MQ1323,
                        childPath + ": first exceeds maxPerParent(" + max + ")");
            }
            if (existing.isEmpty()) {
                return plan.child(field, nested, q -> first == 0 ? q : q.firstPerParent(first));
            }
            boolean grouped = existing.get().query().isGrouped();
            // An aggregate without group keys would fail on the required foreign key at child build (R-AGG-08).
            if (!grouped && hasAggregate(nested)) {
                throw groupingChange(childPath);
            }
            var attached = plan.child(field, nested);
            if (grouped != attached.childLoads().get(plan.childLoads().size()).query().isGrouped()) {
                throw groupingChange(childPath);
            }
            return first == 0 ? attached : plan.child(field, nested, q -> q.firstPerParent(first));
        }
    }

    private final String objectType;
    private final FieldIndex<M> fields;
    private final Map<String, Child<M, ?>> children;
    private final Set<ScalarPair> scalars;

    private GraphQlModel(String objectType, FieldIndex<M> fields, Map<String, Child<M, ?>> children,
            Set<ScalarPair> scalars) {
        this.objectType = objectType;
        this.fields = fields;
        this.children = children;
        this.scalars = scalars;
    }

    /** Maps a hand-written schema object to its model's field index (R-GQL-03). */
    public static <E, K, M> GraphQlModel<E, K, M> of(String objectType, FieldIndex<M> fields) {
        return new GraphQlModel<>(Objects.requireNonNull(objectType, "objectType"),
                Objects.requireNonNull(fields, "fields"), Map.of(), Set.of());
    }

    /** Registers an indexed child with a mapping for its element model (R-GQL-03, R-GQL-11). */
    public <C> GraphQlModel<E, K, M> child(ChildField<M, C> field, GraphQlModel<?, ?, C> mapping) {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(mapping, "mapping");
        var copy = new LinkedHashMap<>(children);
        copy.put(field.name(), new Child<>(field, mapping));
        return new GraphQlModel<>(objectType, fields, Map.copyOf(copy), scalars);
    }

    /** Returns a mapping accepting another Java type and GraphQL scalar pair (R-GQL-03, R-GQL-11). */
    public GraphQlModel<E, K, M> scalar(Class<?> javaType, String graphQlType) {
        var copy = new LinkedHashSet<>(scalars);
        copy.add(new ScalarPair(Objects.requireNonNull(javaType, "javaType"),
                Objects.requireNonNull(graphQlType, "graphQlType")));
        return new GraphQlModel<>(objectType, fields, children, Set.copyOf(copy));
    }

    /** Projects the application's fetch plan, rejecting unmappable selections before SQL (R-GQL-01, R-GQL-02). */
    public ModelQuery<E, K, M> select(DataFetchingEnvironment env, ModelQuery<E, K, M> application) {
        Objects.requireNonNull(env, "env");
        Objects.requireNonNull(application, "application");
        return select(env.getSelectionSet().getImmediateFields(), application);
    }

    /**
     * Reads one Relay page of the application's keyset query, selecting the fields of all edge nodes (R-GQL-04..07).
     * Supply exactly one of {@code first} or {@code last} in {@code 1..maxSize}, optionally with {@code after}
     * or {@code before}, respectively. The keyset look-ahead limits the size to {@code Integer.MAX_VALUE - 1}
     * (R-PAG-16). Only selected cursors and totals request additional work. The connection reads only {@code edges},
     * {@code pageInfo}, {@code totalCount} and, under {@code edges}, {@code cursor} and {@code node}; selecting
     * any other field, whether or not it has its own data fetcher, is refused before any SQL (R-GQL-05).
     *
     * @throws ModelQueryDefinitionException for invalid connection arguments (MQ1322) or selection (MQ1323)
     */
    @Incubating
    public GraphQlConnection<M> connection(DataFetchingEnvironment env, ModelQueryExecutor<E> executor,
            ModelQuery<E, K, M> application, int maxSize) {
        Integer first = argument(env, "first", Integer.class, "Int");
        Integer last = argument(env, "last", Integer.class, "Int");
        String after = argument(env, "after", String.class, "String");
        String before = argument(env, "before", String.class, "String");
        if ((first == null) == (last == null) || first != null && before != null || last != null && after != null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1322, "Choose first with optional after or last with "
                    + "optional before");
        }
        boolean forward = first != null;
        int size = forward ? first : last;
        int limit = Math.min(maxSize, Integer.MAX_VALUE - 1);
        if (size < 1 || size > limit) {
            throw new ModelQueryDefinitionException(MqCode.MQ1322, "Connection size must be in 1.." + limit);
        }
        KeysetSpec spec = forward
                ? (after == null ? KeysetSpec.first(size) : KeysetSpec.after(after, size))
                : (before == null ? KeysetSpec.last(size) : KeysetSpec.before(before, size));
        var selection = env.getSelectionSet();
        checkConnectionFields(selection.getImmediateFields());
        boolean edgeCursor = selection.contains("edges/cursor");
        if (edgeCursor || selection.containsAnyOf("pageInfo/startCursor", "pageInfo/endCursor")) {
            spec = spec.withRowCursors();
        }
        var nodes = selection.getFields("edges/node").stream()
                .flatMap(node -> node.getSelectionSet().getImmediateFields().stream()).toList();
        var query = select(nodes, application);
        var page = executor.page(query, spec);
        var cursors = page.cursors();
        var content = page.content();
        var edges = new ArrayList<GraphQlConnection.Edge<M>>(content.size());
        for (int i = 0; i < content.size(); i++) {
            edges.add(new GraphQlConnection.Edge<>(edgeCursor ? cursors.get(i) : null, content.get(i)));
        }
        var info = new GraphQlConnection.PageInfo(!forward && page.hasPrevious(), forward && page.hasNext(),
                cursors.isEmpty() ? Optional.empty() : Optional.of(cursors.get(0)),
                cursors.isEmpty() ? Optional.empty() : Optional.of(cursors.get(cursors.size() - 1)));
        var total = selection.contains("totalCount") ? OptionalLong.of(executor.count(query)) : OptionalLong.empty();
        return new GraphQlConnection<>(edges, info, total);
    }

    private static <T> T argument(DataFetchingEnvironment env, String name, Class<T> type, String graphQlType) {
        Object value = env.getArgument(name);
        if (value != null && !type.isInstance(value)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1322,
                    "Connection argument " + name + " must be " + graphQlType);
        }
        return type.cast(value);
    }

    // Anything else, nodes included, would be answered from rows the adapter never projected (R-GQL-05).
    private static void checkConnectionFields(List<SelectedField> fields) {
        for (var field : fields) {
            switch (field.getName()) {
                case "edges" -> {
                    for (var edge : field.getSelectionSet().getImmediateFields()) {
                        if (!Set.of("cursor", "node", "__typename").contains(edge.getName())) {
                            throw unreadField("edges/" + edge.getName());
                        }
                    }
                }
                case "pageInfo", "totalCount", "__typename" -> { }
                default -> throw unreadField(field.getName());
            }
        }
    }

    private static ModelQueryDefinitionException unreadField(String path) {
        return new ModelQueryDefinitionException(MqCode.MQ1323, path
                + ": a connection reads only edges { cursor node }, pageInfo and totalCount");
    }

    private ModelQuery<E, K, M> select(List<SelectedField> selection, ModelQuery<E, K, M> application) {
        var fetch = application.fetch();
        fetch.ifPresent(plan -> checkLoads(plan, objectType));
        var plan = plan(selection, fetch, objectType);
        // Without explicit keys, replacing the selection can add or remove grouping (R-AGG-07).
        boolean grouped = !application.groupBy().isEmpty() || hasAggregate(plan);
        if (application.isGrouped() != grouped) {
            throw groupingChange(objectType);
        }
        return application.withFetch(fetch.map(existing -> existing.projectCapped(plan)).orElse(plan));
    }

    private static boolean hasAggregate(FetchPlan<?> plan) {
        return plan.select().fields().stream().anyMatch(AggregateField.class::isInstance);
    }

    private static ModelQueryDefinitionException groupingChange(String path) {
        return new ModelQueryDefinitionException(MqCode.MQ1323, path + ": selection would change grouping");
    }

    private static void checkLoads(FetchPlan<?> plan, String path) {
        if (!plan.joinPlans().isEmpty() || !plan.enrichers().isEmpty()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1323, path
                    + ": application join plans and enrichers may require unselected columns");
        }
        for (var child : plan.childLoads()) {
            child.query().fetch().ifPresent(nested -> checkLoads(nested, path + "." + child.field().name()));
        }
    }

    private FetchPlan<M> plan(List<SelectedField> selection, Optional<? extends FetchPlan<?>> application,
            String parentPath) {
        var walk = new Selection();
        walk.collect(selection, "");
        // resolve gives sets precedence over children. Only scalar names go through it (R-GQL-01).
        var plan = FetchPlan.of(fields.resolve(walk.scalars).select().with(walk.presence));
        for (var entry : walk.nested.entrySet()) {
            plan = children.get(entry.getKey()).attach(plan, entry.getValue(), application, parentPath,
                    walk.caps.get(entry.getKey()));
        }
        for (var path : walk.values) {
            plan = plan.values(fields.valueChild(path).orElseThrow());
        }
        return plan;
    }

    /** One request's merged aliases. Collect all child occurrences before descending into their mapping. */
    private final class Selection {
        private final Set<String> scalars = new LinkedHashSet<>();
        private final Set<String> values = new LinkedHashSet<>();
        private final Map<String, List<SelectedField>> nested = new LinkedHashMap<>();
        private final Map<String, Integer> caps = new LinkedHashMap<>();
        private SelectSet<M> presence = SelectSet.of();

        private void collect(List<SelectedField> selection, String prefix) {
            for (var field : selection) {
                if (field.getName().equals("__typename")) {
                    continue;
                }
                String path = prefix + field.getName();
                var registered = children.get(path);
                if (registered != null && !matchesIndex(registered)) {
                    throw new ModelQueryDefinitionException(MqCode.MQ1323, registrationError(path));
                }
                var match = match(path, field.getType());
                if (match.error() != null) {
                    throw new ModelQueryDefinitionException(MqCode.MQ1323,
                            objectType + "." + path + ": " + match.error());
                }
                boolean child = fields.child(path).isPresent();
                if (child || fields.valueChild(path).isPresent()) {
                    var args = field.getArguments();
                    boolean invalidFirst = field.getFieldDefinitions().stream().anyMatch(def -> {
                        var first = def.getArgument("first");
                        return (first != null || !args.isEmpty()) && (!child || !isFirst(first));
                    });
                    if (invalidFirst || !args.isEmpty() && (!child || !args.keySet().equals(Set.of("first"))
                            || args.get("first") != null && !(args.get("first") instanceof Integer))) {
                        throw new ModelQueryDefinitionException(MqCode.MQ1323, objectType + "." + path
                                + ": child arguments are unsupported");
                    }
                    if (child) {
                        int first = args.get("first") instanceof Integer n ? n : 0;
                        if (args.get("first") != null && first < 1) {
                            throw new ModelQueryDefinitionException(MqCode.MQ1323,
                                    objectType + "." + path + ": first must be positive");
                        }
                        var previous = caps.putIfAbsent(path, first);
                        if (previous != null && previous != first) {
                            throw new ModelQueryDefinitionException(MqCode.MQ1323,
                                    objectType + "." + path + ": conflicting first arguments");
                        }
                        nested.computeIfAbsent(path, ignored -> new ArrayList<>())
                                .addAll(field.getSelectionSet().getImmediateFields());
                    } else {
                        values.add(path);
                    }
                } else if (match.presence() == null) {
                    scalars.add(path);
                } else {
                    var subfields = field.getSelectionSet().getImmediateFields();
                    if (subfields.stream().allMatch(f -> f.getName().equals("__typename"))) {
                        presence = presence.with(match.presence());
                    } else {
                        collect(subfields, path + ".");
                    }
                }
            }
        }
    }

    /** Checks the schema and reports all mapping mismatches in one MQ4020 (R-GQL-03). */
    public void check(GraphQLSchema schema) {
        var errors = new ArrayList<String>();
        check(Objects.requireNonNull(schema, "schema"), errors);
        if (!errors.isEmpty()) {
            throw new ModelQueryConfigurationException(MqCode.MQ4020, String.join("; ", errors));
        }
    }

    private void check(GraphQLSchema schema, List<String> errors) {
        if (schema.getType(objectType) instanceof GraphQLObjectType object) {
            checkFields(object, "", errors);
        } else {
            errors.add(objectType + ": missing object type");
        }
        // Check even a child whose parent field has the wrong shape.
        children.forEach((name, child) -> {
            if (!matchesIndex(child)) {
                errors.add(registrationError(name));
            }
            child.mapping().check(schema, errors);
        });
    }

    private boolean matchesIndex(Child<M, ?> child) {
        return fields.child(child.field().name()).filter(child.field()::equals).isPresent();
    }

    private String registrationError(String name) {
        return objectType + "." + name + ": registered child does not match FieldIndex";
    }

    private static boolean isFirst(GraphQLArgument argument) {
        if (argument == null || !argument.getName().equals("first")) {
            return false;
        }
        var type = GraphQLTypeUtil.simplePrint(argument.getType());
        return type.equals("Int") || type.equals("Int!");
    }

    private void checkFields(GraphQLObjectType object, String prefix, List<String> errors) {
        for (var field : object.getFieldDefinitions()) {
            String path = prefix + field.getName();
            var match = match(path, field.getType());
            if (match.error() != null) {
                errors.add(objectType + "." + path + ": " + match.error());
            }
            if (children.containsKey(path) || fields.child(path).isPresent() || fields.valueChild(path).isPresent()) {
                for (var argument : field.getArguments()) {
                    if (!children.containsKey(path) || !isFirst(argument)) {
                        var type = GraphQLTypeUtil.simplePrint(argument.getType());
                        errors.add(objectType + "." + path + ": unsupported child argument "
                                + argument.getName() + ": " + type);
                    }
                }
            }
            if (match.presence() != null
                    && GraphQLTypeUtil.unwrapAll(field.getType()) instanceof GraphQLObjectType nested) {
                checkFields(nested, path + ".", errors);
            }
        }
    }

    private record Match<M>(String error, SelectSet<M> presence) {
        private Match(String error) {
            this(error, null);
        }
    }

    private Match<M> match(String path, GraphQLType type) {
        GraphQLType outer = GraphQLTypeUtil.unwrapNonNull(type);
        boolean list = outer instanceof GraphQLList;
        GraphQLType element = list ? GraphQLTypeUtil.unwrapNonNull(GraphQLTypeUtil.unwrapOne(outer)) : outer;
        String actual = GraphQLTypeUtil.simplePrint(type);
        var child = fields.child(path);
        if (child.isPresent()) {
            if (!child.get().isToMany()) {
                return new Match<>("to-one child cannot back a list");
            }
            var registered = children.get(path);
            if (registered == null) {
                return new Match<>("missing child mapping for " + actual);
            }
            var mapping = registered.mapping();
            boolean matches = list && element instanceof GraphQLObjectType object
                    && mapping.objectType.equals(object.getName());
            return new Match<>(matches ? null : "expected a list of " + mapping.objectType + ", found " + actual);
        }
        var values = fields.valueChild(path);
        if (values.isPresent()) {
            return new Match<>(list ? scalarMismatch(values.get().elementType(), element)
                    : "expected a list, found " + actual);
        }
        var scalar = fields.select(path);
        if (scalar.isPresent()) {
            return new Match<>(list ? "list " + actual + " over scalar" : scalarMismatch(scalar.get().type(), element));
        }
        SelectSet<M> presence;
        try {
            presence = fields.presenceKey(path).orElse(null);
        } catch (IllegalStateException conflict) {
            return new Match<>("incompatible join definitions or presence keys");
        }
        if (presence == null) {
            return new Match<>("missing field or join presence key in FieldIndex for " + actual);
        }
        if (list || !(element instanceof GraphQLObjectType)) {
            return new Match<>("expected a join object, found " + actual, presence);
        }
        return new Match<>(type instanceof GraphQLNonNull ? "non-null " + actual + " over optional join" : null,
                presence);
    }

    private String scalarMismatch(Class<?> javaType, GraphQLType type) {
        if (type instanceof GraphQLEnumType enumeration && javaType.isEnum()
                && enumeration.getName().equals(javaType.getSimpleName())) {
            // A constant the schema lacks would fail only when a row holds it. Extra schema values are harmless.
            var values = enumeration.getValues().stream().map(GraphQLEnumValueDefinition::getName)
                    .collect(Collectors.toSet());
            var missing = Arrays.stream(javaType.getEnumConstants()).map(c -> ((Enum<?>) c).name())
                    .filter(name -> !values.contains(name)).toList();
            return missing.isEmpty() ? null : GraphQLTypeUtil.simplePrint(type) + " over " + javaType.getSimpleName()
                    + ": missing values " + String.join(", ", missing);
        }
        if (type instanceof GraphQLScalarType scalar) {
            String name = scalar.getName();
            if (scalars.contains(new ScalarPair(javaType, name)) || switch (name) {
                case "String" -> javaType == String.class;
                case "Int" -> javaType == Integer.class || javaType == int.class
                        || javaType == Short.class || javaType == short.class;
                case "Float" -> javaType == Double.class || javaType == double.class
                        || javaType == Float.class || javaType == float.class;
                case "Boolean" -> javaType == Boolean.class || javaType == boolean.class;
                case "ID" -> javaType == String.class || javaType == Long.class || javaType == Integer.class
                        || javaType == UUID.class || javaType == long.class || javaType == int.class;
                default -> false;
            }) {
                return null;
            }
        }
        return GraphQLTypeUtil.simplePrint(type) + " over " + javaType.getSimpleName();
    }
}
