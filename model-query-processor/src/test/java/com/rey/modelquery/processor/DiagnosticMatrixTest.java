package com.rey.modelquery.processor;

import static com.google.testing.compile.Compiler.javac;
import static com.rey.modelquery.processor.ProcessorHarness.compile;
import static com.rey.modelquery.processor.ProcessorHarness.errors;
import static com.rey.modelquery.processor.ProcessorHarness.source;
import static org.assertj.core.api.Assertions.assertThat;

import com.google.testing.compile.Compilation;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The diagnostic matrix (R-DIAG-05): every live code of {@code processor/32} §1, with its message text, for a class
 * and a record model where the check applies to both, compiled with Lombok's processor off and on.
 *
 * <p>Exclusions: {@code MQ3008} needs a class (a record's canonical constructor is never absent); {@code MQ3009} and
 * {@code MQ3010} are record checks (a class has no components, and a generic class is allowed). Every other code is
 * raised for both shapes. Lombok adds accessors and constructors to class models only, so on a record its runs
 * repeat the plain ones with Lombok's processor in the chain. The update-model codes {@code MQ3301}..{@code MQ3307}
 * raise on an {@code @UpdateModel}, and {@code MQ3306} on a {@code generateChanges} query model too. The
 * {@code @Child} codes {@code MQ3401}..{@code MQ3406} raise on a query model with a child over another root. The
 * insert-model codes {@code MQ3501}..{@code MQ3504} raise on an {@code @InsertModel}, which a class model writes
 * through its getters, so a class without Lombok gets getters beside its setters; {@code MQ3505} raises on a
 * {@code generateInserts} query model.
 * {@code MQ3017} raises on a {@code root} of {@code int.class}, since a missing class adds javac's own errors;
 * {@link RoundDeferralTest} covers that one.
 */
class DiagnosticMatrixTest {

    private enum Shape { CLASS, RECORD }

    /**
     * What a case compiles, and the {@code MQ} errors, or the warnings when {@code warning}, that must come out; a
     * warning leaves the QModel {@code generated} written.
     */
    private record Scenario(List<JavaFileObject> sources, boolean warning, String generated, List<String> messages) {}

    private interface Build {
        Scenario apply(Ctx ctx);
    }

    private record Case(String code, Set<Shape> shapes, Build build) {}

    /** One run's shape and Lombok setting, and the builders of model sources under them. */
    private record Ctx(Shape shape, boolean lombok) {

        private static final String IMPORTS = """
                package models;

                import com.rey.modelquery.annotations.Aggregate;
                import com.rey.modelquery.annotations.AggregateFunction;
                import com.rey.modelquery.annotations.Child;
                import com.rey.modelquery.annotations.Column;
                import com.rey.modelquery.annotations.Computed;
                import com.rey.modelquery.annotations.Depth;
                import com.rey.modelquery.annotations.Discriminator;
                import com.rey.modelquery.annotations.ExcludeFromDefaults;
                import com.rey.modelquery.annotations.FilterColumn;
                import com.rey.modelquery.annotations.GroupBy;
                import com.rey.modelquery.annotations.InsertModel;
                import com.rey.modelquery.annotations.Join;
                import com.rey.modelquery.annotations.JoinKind;
                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.QueryModel;
                import com.rey.modelquery.annotations.Selected;
                import com.rey.modelquery.annotations.SourceModel;
                import com.rey.modelquery.annotations.Transient;
                import com.rey.modelquery.annotations.UpdateModel;
                import com.rey.modelquery.annotations.Subtype;
                import com.rey.modelquery.annotations.Window;
                import com.rey.modelquery.annotations.WindowFunction;
                import com.rey.modelquery.core.SelectSet;
                import com.rey.modelquery.processor.fixture.CustomerEntity;
                import com.rey.modelquery.processor.fixture.ItemEntity;
                import com.rey.modelquery.processor.fixture.OrderEntity;
                import java.math.BigDecimal;
                import java.util.List;
                import java.util.Optional;

                """;

        /**
         * {@code models.<name>} with {@code annotations} above it and one field or component per {@code fields}
         * entry, each as annotations, then type, then name. A class gets setters, or Lombok's for the run with it.
         */
        JavaFileObject model(String name, String annotations, String... fields) {
            String simple = name.replaceAll("<.*", "");
            var text = new StringBuilder(IMPORTS).append(annotations).append('\n');
            if (shape == Shape.RECORD) {
                text.append("public record ").append(name).append("(\n        ")
                        .append(String.join(",\n        ", fields)).append(") {}\n");
            } else {
                if (lombok) {
                    text.append("@lombok.Getter\n@lombok.Setter\n@lombok.NoArgsConstructor\n");
                }
                text.append("public class ").append(name).append(" {\n");
                for (String field : fields) {
                    text.append("    private ").append(field).append(";\n");
                }
                if (!lombok) {
                    for (String field : fields) {
                        String type = field.substring(0, field.lastIndexOf(' '));
                        type = type.substring(typeStart(type));
                        String var = field.substring(field.lastIndexOf(' ') + 1);
                        String property = Character.toUpperCase(var.charAt(0)) + var.substring(1);
                        text.append("    public void set").append(property).append('(').append(type).append(' ')
                                .append(var).append(") { this.").append(var).append(" = ").append(var)
                                .append("; }\n");
                        text.append("    public ").append(type).append(type.equals("boolean") ? " is" : " get")
                                .append(property).append("() { return ").append(var).append("; }\n");
                    }
                }
                text.append("}\n");
            }
            return source("models." + simple, text.toString());
        }

        /** Where the type starts in an annotated type, whose arguments may hold spaces of their own. */
        private static int typeStart(String annotatedType) {
            int depth = 0;
            int i = annotatedType.length();
            while (i > 0 && (depth > 0 || annotatedType.charAt(i - 1) != ' ')) {
                char c = annotatedType.charAt(--i);
                depth += c == '>' ? 1 : c == '<' ? -1 : 0;
            }
            return i;
        }

        JavaFileObject customerView() {
            return model("CustomerView", "@QueryModel(root = CustomerEntity.class)", "@PrimaryKey Long id",
                    "String name");
        }
    }

    private static final String ORDER = "@QueryModel(root = OrderEntity.class)";
    private static final String CUSTOMER = "@QueryModel(root = CustomerEntity.class)";
    private static final String ITEM = "@QueryModel(root = ItemEntity.class)";
    private static final String SALES = "@QueryModel(root = SaleEntity.class)";
    private static final String SINGLE = "@QueryModel(root = SaleEntity.class, singleGroup = true)";
    private static final String ID = "@PrimaryKey Long id";
    private static final String COUNT = "@Aggregate(fn = AggregateFunction.COUNT)";

    private static final JavaFileObject SALE_ENTITY = source("models.SaleEntity", """
            package models;

            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import java.math.BigDecimal;

            @Entity
            public class SaleEntity {
                @Id
                Long id;
                String region;
                BigDecimal amount;
                Integer units;
                Double weight;
            }
            """);

    private static final JavaFileObject SQL_RESTRICTION = source("org.hibernate.annotations.SQLRestriction", """
            package org.hibernate.annotations;

            public @interface SQLRestriction {
                String value();
            }
            """);

    /** An entity with a to-one to a target that has {@code @SQLRestriction}. */
    private static final JavaFileObject SHELF_ENTITY = source("models.ShelfEntity", """
            package models;

            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import jakarta.persistence.ManyToOne;
            import org.hibernate.annotations.SQLRestriction;

            @Entity
            public class ShelfEntity {
                @Id
                Long id;
                @ManyToOne
                BinEntity bin;

                @Entity
                @SQLRestriction("active = 1")
                public static class BinEntity {
                    @Id
                    Long id;
                }
            }
            """);

    private static final String PATCH = "@UpdateModel(root = TicketEntity.class)";

    /** An entity with what an update model can't write: a version, a read-only column and an inverse to-one. */
    private static final JavaFileObject TICKET_ENTITY = source("models.TicketEntity", """
            package models;

            import com.rey.modelquery.processor.fixture.CustomerEntity;
            import com.rey.modelquery.processor.fixture.ItemEntity;
            import com.rey.modelquery.processor.fixture.OrderEntity;
            import jakarta.persistence.Column;
            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import jakarta.persistence.ManyToOne;
            import jakarta.persistence.OneToMany;
            import jakarta.persistence.OneToOne;
            import jakarta.persistence.Version;
            import java.util.List;

            @Entity
            public class TicketEntity {
                @Id
                Long id;
                String code;
                @Version
                Long version;
                @Column(updatable = false)
                String createdBy;
                @ManyToOne
                CustomerEntity customer;
                @OneToOne(mappedBy = "ticket")
                OrderEntity order;
                @OneToMany
                List<ItemEntity> items;
            }
            """);

    private static final String INSERT_TICKET = "@InsertModel(root = TicketEntity.class)";

    /** An entity whose id is generated, which an insert model leaves out. */
    private static final JavaFileObject NOTE_ENTITY = source("models.NoteEntity", """
            package models;

            import jakarta.persistence.Entity;
            import jakarta.persistence.GeneratedValue;
            import jakarta.persistence.Id;

            @Entity
            public class NoteEntity {
                @Id
                @GeneratedValue
                Long id;
                String text;
            }
            """);

    /** An entity with an element collection of basic values, which a value child reads (R-FCH-19). */
    private static final JavaFileObject TAGGED_ENTITY = source("models.TaggedEntity", """
            package models;

            import jakarta.persistence.ElementCollection;
            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import java.util.List;

            @Entity
            public class TaggedEntity {
                @Id
                Long id;
                @ElementCollection
                List<String> tags;
            }
            """);

    /** An entity whose id only {@code orm.xml} declares, so the processor sees none. */
    private static final JavaFileObject LEGACY_ENTITY = source("models.LegacyEntity", """
            package models;

            import jakarta.persistence.Entity;

            @Entity
            public class LegacyEntity {
                Long id;
                String name;
                boolean active;
            }
            """);

    private static final Set<Shape> BOTH = Set.of(Shape.CLASS, Shape.RECORD);

    private static Scenario fails(List<JavaFileObject> sources, String... messages) {
        return new Scenario(sources, false, null, List.of(messages));
    }

    private static Scenario warns(List<JavaFileObject> sources, String generated, String... messages) {
        return new Scenario(sources, true, generated, List.of(messages));
    }

    private static Scenario fails(JavaFileObject source, String... messages) {
        return fails(List.of(source), messages);
    }

    private static Case of(String code, Build build) {
        return new Case(code, BOTH, build);
    }

    private static List<JavaFileObject> with(JavaFileObject first, JavaFileObject... others) {
        var all = new ArrayList<JavaFileObject>(List.of(first));
        all.addAll(List.of(others));
        return all;
    }

    private static final JavaFileObject ACCOUNT_ENTITY = source("models.AccountEntity", """
            package models;

            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import jakarta.persistence.ManyToOne;

            @Entity
            public class AccountEntity {
                @Id
                Long id;
                @ManyToOne
                ProfileEntity profile;
            }
            """);

    private static final JavaFileObject PROFILE_ENTITY = source("models.ProfileEntity", """
            package models;

            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import jakarta.persistence.ManyToOne;

            @Entity
            public class ProfileEntity {
                @Id
                Long id;
                @ManyToOne
                AccountEntity account;
            }
            """);

    private static final JavaFileObject STATUS = source("models.Status", "package models;\npublic enum Status { NEW }");

    private static final JavaFileObject TO_INTEGER = source("models.ToInteger", """
            package models;

            import com.rey.modelquery.core.ColumnConverter;

            public class ToInteger implements ColumnConverter<Status, Integer> {
                public Status toModel(Integer attribute) {
                    return Status.NEW;
                }

                public Integer toAttribute(Status model) {
                    return 0;
                }
            }
            """);

    /** A class implementing no {@code ExpressionDefinition}, for the MQ3018 branch. */
    private static final JavaFileObject NOT_A_DEFINITION =
            source("models.NotADefinition", "package models;\npublic final class NotADefinition {}\n");

    /**
     * An {@code ExpressionDefinition<OrderView, BigDecimal>} over {@code OrderEntity.total}, with an {@code INSTANCE}.
     */
    private static final JavaFileObject DOUBLED = source("models.Doubled", """
            package models;

            import com.rey.modelquery.core.ColumnField;
            import com.rey.modelquery.core.Expr;
            import com.rey.modelquery.core.ExpressionDefinition;
            import com.rey.modelquery.core.ExpressionField;
            import com.rey.modelquery.core.TableField;
            import com.rey.modelquery.processor.fixture.OrderEntity;
            import java.math.BigDecimal;

            public final class Doubled implements ExpressionDefinition<OrderView, BigDecimal> {
                public static final Doubled INSTANCE = new Doubled();

                @Override
                public ExpressionField<OrderView, BigDecimal> expression() {
                    return Expr.times(ColumnField.of(OrderView.class, TableField.root(OrderEntity.class), "total",
                            BigDecimal.class), BigDecimal.valueOf(2));
                }
            }
            """);

    private static final List<Case> CASES = List.of(
            of("MQ3001", c -> fails(c.model("OrderView", ORDER, ID, "BigDecimal totl"),
                    "MQ3001: OrderView.totl: no attribute 'totl' on OrderEntity")),
            of("MQ3002", c -> fails(c.model("OrderView", ORDER, ID, "Integer total"),
                    "MQ3002: OrderView.total: model type Integer, entity attribute type BigDecimal")),
            of("MQ3003", c -> fails(
                    with(c.model("ItemView", "@QueryModel(root = ItemEntity.class)", ID),
                            c.model("OrderView", ORDER, ID,
                                    "@Join(attribute = \"customer\") Optional<ItemView> buyer")),
                    "MQ3003: OrderView.buyer: ItemView.root is ItemEntity, association targets CustomerEntity")),
            of("MQ3004", c -> fails(c.model("OrderView", ORDER, "Long id", "String status"),
                    "MQ3004: OrderView: no @PrimaryKey; paging, export and @Join presence need one")),
            of("MQ3005", c -> fails(
                    with(c.customerView(), c.model("OrderView", ORDER, ID, "@Join CustomerView customer")),
                    "MQ3005: OrderView.customer: @Join field must be Optional<CustomerView>, found CustomerView")),
            of("MQ3006", c -> fails(
                    with(c.model("NoKeyView", "@QueryModel(root = CustomerEntity.class)", "Long id", "String name"),
                            c.model("OrderView", ORDER, ID, "@Join Optional<NoKeyView> customer")),
                    "MQ3004: NoKeyView: no @PrimaryKey; paging, export and @Join presence need one",
                    "MQ3006: OrderView.customer: NoKeyView needs a @PrimaryKey to be used in @Join")),
            of("MQ3007", c -> fails(
                    with(ACCOUNT_ENTITY, PROFILE_ENTITY,
                            c.model("AccountView", "@QueryModel(root = AccountEntity.class)", ID,
                                    "@Join Optional<ProfileView> profile"),
                            c.model("ProfileView", "@QueryModel(root = ProfileEntity.class)", ID,
                                    "@Join Optional<AccountView> account")),
                    "MQ3007: AccountView.profile → ProfileView.account → AccountView",
                    "MQ3007: ProfileView.account → AccountView.profile → ProfileView")),
            new Case("MQ3008", Set.of(Shape.CLASS), c -> fails(source("models.OrderView", Ctx.IMPORTS + (c.lombok()
                    ? "@lombok.Getter\n@lombok.Setter\n@lombok.AllArgsConstructor\n" : "") + ORDER + """

                    public class OrderView {
                        @PrimaryKey
                        private Long id;
                    """ + (c.lombok() ? "" : "\n    public OrderView(Long id) {\n        this.id = id;\n    }\n")
                    + "}\n"),
                    "MQ3008: OrderView: needs a no-arg constructor for setter mapping")),
            new Case("MQ3009", Set.of(Shape.RECORD), c -> fails(
                    c.model("OrderView", ORDER, "@PrimaryKey long id", "int quantity"),
                    "MQ3009: OrderView.quantity: primitive components can't be null when not selected; use Integer")),
            new Case("MQ3010", Set.of(Shape.RECORD), c -> fails(
                    c.model("OrderView<T>", ORDER, ID, "String status"),
                    "MQ3010: OrderView: a generic record can't be mapped through its canonical constructor; "
                            + "remove the type parameters")),
            of("MQ3011", c -> fails(
                    c.model("OrderView",
                            ORDER + "\n@FilterColumn(name = \"CUSTOMER_COUNTRY\", path = \"customer.contry\")", ID),
                    "MQ3011: OrderView @FilterColumn(CUSTOMER_COUNTRY): no attribute 'contry' on CustomerEntity")),
            of("MQ3012", c -> fails(
                    c.model("OrderView", ORDER
                            + "\n@FilterColumn(name = \"ITEM_A\", path = \"items.id\", joinType = JoinKind.LEFT, "
                            + "alias = \"itemB\")"
                            + "\n@FilterColumn(name = \"ITEM_B\", path = \"items.id\", joinType = JoinKind.INNER, "
                            + "alias = \"itemB\")", ID),
                    "MQ3012: OrderView @FilterColumn(ITEM_B): alias 'itemB' is INNER here, LEFT on ITEM_A")),
            of("MQ3013", c -> fails(
                    c.model("OrderView", ORDER + "\n@FilterColumn(name = \"STATUS\", path = \"status\")", ID,
                            "String status"),
                    "MQ3013: OrderView @FilterColumn(STATUS): name already used by field 'status'")),
            of("MQ3014", c -> fails(
                    with(STATUS, TO_INTEGER,
                            c.model("OrderView", ORDER, ID, "@Column(converter = ToInteger.class) Status status")),
                    "MQ3014: OrderView.status: ToInteger converts Status to Integer, entity attribute type "
                            + "String")),
            of("MQ3015", c -> fails(
                    with(c.customerView(), c.model("OrderView", ORDER, ID,
                            "@Column(attribute = \"status\") String customerName",
                            "@Join Optional<CustomerView> customer")),
                    "MQ3015: OrderView.customerName: constant CUSTOMER_NAME is also generated for customer.name; "
                            + "rename the field or set @Join(prefix)")),
            of("MQ3016", c -> warns(
                    List.of(c.model("OrderView", ORDER, ID, "CustomerEntity customer")), "models.QOrderView",
                    "MQ3016: OrderView.customer: selects the whole CustomerEntity entity; use @Join with a "
                            + "query model of CustomerEntity to select only its columns, or @Column(attribute = "
                            + "\"customer\") Long customerId to read its id")),
            of("MQ3017", c -> fails(c.model("OrderView", "@QueryModel(root = int.class)", ID, "String status"),
                    "MQ3017: OrderView: root does not name a class, and no annotation processor generated one")),
            of("MQ3018", c -> fails(
                    with(NOT_A_DEFINITION, c.model("OrderView", ORDER, ID,
                            "@Computed(NotADefinition.class) BigDecimal doubled")),
                    "MQ3018: OrderView.doubled: NotADefinition is not an ExpressionDefinition<OrderView, BigDecimal>, "
                            + "or has neither INSTANCE nor a no-arg constructor")),
            of("MQ3019", c -> fails(
                    with(DOUBLED, c.model("OrderView", ORDER, ID,
                            "@Column @Computed(Doubled.class) BigDecimal doubled")),
                    "MQ3019: OrderView.doubled: @Computed can't be combined with @Column")),
            of("MQ3020", c -> fails(
                    with(c.model("OrderView", ORDER, ID, "@Selected SelectSet<CustomerView> wrong"),
                            c.model("RawView", ORDER, ID, "@Selected SelectSet raw"),
                            c.model("SetView", ORDER, ID, "@Selected java.util.Set<String> other"),
                            c.model("CustomerView", CUSTOMER, ID, "@Selected SelectSet<CustomerView> first",
                                    "@Selected SelectSet<CustomerView> second")),
                    "MQ3020: OrderView.wrong: @Selected field is SelectSet<CustomerView>, not SelectSet<OrderView>",
                    "MQ3020: RawView.raw: @Selected field is SelectSet, not SelectSet<RawView>",
                    "MQ3020: SetView.other: @Selected field is Set<String>, not SelectSet<SetView>",
                    "MQ3020: CustomerView.second: a model has one @Selected field; remove this one")),
            of("MQ3021", c -> fails(
                    with(c.model("OrderView", ORDER, ID, "@Selected @Column SelectSet<OrderView> selected"),
                            c.model("CustomerView", CUSTOMER, ID, "@Selected @Transient SelectSet<CustomerView> set")),
                    "MQ3021: OrderView.selected: @Selected can't be combined with @Column",
                    "MQ3021: CustomerView.set: @Selected can't be combined with @Transient")),
            of("MQ3028", c -> fails(
                    c.model("OrderView", ORDER, ID, "@GroupBy CustomerEntity customer"),
                    "MQ3028: OrderView.customer: @GroupBy on a whole CustomerEntity entity: the database groups by "
                            + "its foreign key but the select lists every column of the entity; group by its id with "
                            + "@Column(attribute = \"customer\") Long customerId")),
            of("MQ3029", c -> fails(
                    with(SQL_RESTRICTION, SHELF_ENTITY, c.model("ShelfView", "@QueryModel(root = ShelfEntity.class)",
                            ID, "@Column(attribute = \"bin\") Long binId")),
                    "MQ3029: ShelfView.binId: 'bin' can't be read by its id: BinEntity has "
                            + "@SQLRestriction, so a read takes a null id from a restricted row while the foreign "
                            + "key holds a value")),
            of("MQ3201", c -> fails(
                    with(SALE_ENTITY, c.model("SalesSummary", SINGLE,
                            "@Aggregate(fn = AggregateFunction.SUM, attribute = \"weight\") double weight")),
                    "MQ3201: SalesSummary.weight: SUM is NULL over zero rows; use Double, not a primitive")),
            of("MQ3202", c -> fails(
                    with(SALE_ENTITY, c.model("SalesSummary", SINGLE, COUNT + " Integer lines")),
                    "MQ3202: SalesSummary.lines: COUNT returns Long, field is Integer")),
            of("MQ3203", c -> fails(
                    with(SALE_ENTITY, c.model("SalesSummary", SALES, COUNT + " Long lines")),
                    "MQ3203: SalesSummary: has @Aggregate fields but no @GroupBy; add one or set "
                            + "@QueryModel(singleGroup = true)")),
            of("MQ3204", c -> fails(
                    with(SALE_ENTITY, c.model("SalesSummary", SALES, "@GroupBy String region",
                            "@GroupBy " + COUNT + " Long lines")),
                    "MQ3204: SalesSummary.lines: @GroupBy can't be combined with @Aggregate")),
            of("MQ3205", c -> fails(
                    with(SALE_ENTITY, c.model("SalesSummary", SINGLE,
                            "@Aggregate(fn = AggregateFunction.SUM, attribute = \"units\") Integer units")),
                    "MQ3205: SalesSummary.units: SUM over Integer returns Long; declare the field as Long")),
            of("MQ3206", c -> fails(
                    with(SALE_ENTITY, c.model("SalesSummary", SINGLE,
                            "@Aggregate(fn = AggregateFunction.SUM, attribute = \"amount\", distinct = true) "
                                    + "BigDecimal revenue")),
                    "MQ3206: SalesSummary.revenue: distinct only applies to COUNT, found SUM")),
            of("MQ3207", c -> fails(
                    with(SALE_ENTITY, c.model("SalesSummary", SINGLE, "@GroupBy String region",
                            COUNT + " Long lines")),
                    "MQ3207: SalesSummary: singleGroup = true can't be combined with @GroupBy fields; remove "
                            + "one")),
            of("MQ3208", c -> fails(
                    with(DOUBLED, c.model("OrderView",
                            "@QueryModel(root = OrderEntity.class, singleGroup = true)", ID,
                            "@Aggregate(fn = AggregateFunction.SUM, attribute = \"total\", expression = Doubled.class) "
                                    + "BigDecimal doubled")),
                    "MQ3208: OrderView.doubled: @Aggregate takes attribute or expression, not both")),
            of("MQ3301", c -> fails(
                    with(TICKET_ENTITY, c.model("TicketPatch", PATCH, ID,
                            "@Column(attribute = \"customer.name\") String customerName",
                            "@Column(attribute = \"items\") String items")),
                    "MQ3301: TicketPatch.customerName: update models can only write attributes of TicketEntity; "
                            + "'customer.name' needs a join",
                    "MQ3301: TicketPatch.items: update models can only write attributes of TicketEntity; 'items' "
                            + "is a collection")),
            of("MQ3302", c -> fails(
                    with(TICKET_ENTITY, c.customerView(), c.model("TicketPatch", PATCH, ID,
                            "@Join Optional<CustomerView> customer", COUNT + " Long lines", "@GroupBy String code",
                            "@Computed(CustomerView.class) BigDecimal computed",
                            "@Selected SelectSet<TicketPatch> selected")),
                    "MQ3302: TicketPatch.customer: @Join isn't allowed on @UpdateModel; write the foreign key with "
                            + "@Column(attribute = \"customer\") Long customerId",
                    "MQ3302: TicketPatch.lines: @Aggregate isn't allowed on @UpdateModel; an update writes columns, "
                            + "not groups",
                    "MQ3302: TicketPatch.code: @GroupBy isn't allowed on @UpdateModel; an update writes columns, "
                            + "not groups",
                    "MQ3302: TicketPatch.computed: @Computed isn't allowed on @UpdateModel; an update writes columns, "
                            + "not expressions",
                    "MQ3302: TicketPatch.selected: @Selected isn't allowed on @UpdateModel; an update reads no row "
                            + "into the model")),
            of("MQ3303", c -> fails(
                    with(TICKET_ENTITY, c.model("TicketPatch", PATCH, ID, "Long version",
                            "@Column(attribute = \"id\") Long ticketId")),
                    "MQ3303: TicketPatch.version: the @Version attribute is managed by the engine (keepVersion, "
                            + "expectVersion)",
                    "MQ3303: TicketPatch.ticketId: 'id' is TicketEntity's id, which an update can't write; mark the "
                            + "field @PrimaryKey to key on it")),
            of("MQ3304", c -> fails(
                    with(TICKET_ENTITY, c.model("TicketPatch", PATCH, ID, "String createdBy",
                            "@Column(attribute = \"order\") Long orderId")),
                    "MQ3304: TicketPatch.createdBy: TicketEntity.createdBy is @Column(updatable = false)",
                    "MQ3304: TicketPatch.orderId: TicketEntity.order is the inverse side of a to-one (mappedBy = "
                            + "\"ticket\"); write it from the owning side")),
            of("MQ3305", c -> fails(
                    with(TICKET_ENTITY, c.model("TicketPatch", PATCH, ID,
                            "@Column(attribute = \"customer\") String customerId")),
                    "MQ3305: TicketPatch.customerId: CustomerEntity's id is Long, found String")),
            of("MQ3306", c -> fails(
                    with(TICKET_ENTITY, c.model("TicketPatch", PATCH, "@PrimaryKey String code"),
                            c.model("TicketView", "@QueryModel(root = TicketEntity.class, generateChanges = true)",
                                    "@PrimaryKey String code", "String createdBy")),
                    "MQ3306: TicketPatch.code: @PrimaryKey must be TicketEntity's id 'id'; bulk writes key on the "
                            + "entity id",
                    "MQ3306: TicketView.code: @PrimaryKey must be TicketEntity's id 'id'; bulk writes key on the "
                            + "entity id")),
            of("MQ3307", c -> fails(
                    with(TICKET_ENTITY, c.model("TicketPatch", PATCH, ID,
                            "@Column(attribute = \"code\") String empty",
                            "@Column(attribute = \"code\") String unset")),
                    "MQ3307: TicketPatch.empty: generates getEmpty() and setEmpty(...), which clash with "
                            + "Changes.isEmpty() as property 'empty'; rename the field",
                    "MQ3307: TicketPatch.unset: generates unset(String), which clashes with Changes.unset(...); "
                            + "rename the field")),
            of("MQ3401", c -> fails(c.model("CustomerView", CUSTOMER, ID, "@Child String note"),
                    "MQ3401: CustomerView.note: @Child needs a List or Optional of a model annotated @QueryModel "
                            + "or bound by @BindQueryModel in this compilation, found String")),
            of("MQ3402", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.idx\") List<OrderView> orders")),
                    "MQ3402: CustomerView.orders: OrderEntity has no attribute 'customer.idx'")),
            of("MQ3403", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(key = \"name\", foreignKey = \"customer.id\") List<OrderView> orders")),
                    "MQ3403: CustomerView.orders: key String name and foreignKey Long customer.id differ")),
            of("MQ3404", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = {\"customer.id\", \"status\"}) List<OrderView> orders")),
                    "MQ3404: CustomerView.orders: @Child takes one key attribute each side; foreignKey names 2")),
            of("MQ3405", c -> fails(
                    with(c.model("OrderView", ORDER, ID),
                            c.model("CustomerView", CUSTOMER, ID, "@Child List<OrderView> orders")),
                    "MQ3405: CustomerView.orders: a List @Child needs foreignKey, the attribute of OrderEntity "
                            + "that holds the parent's key")),
            of("MQ3406", c -> fails(
                    with(c.model("ItemView", ITEM, ID), c.model("OrderView", ORDER, ID,
                            "@Child(through = \"customer\") List<ItemView> items")),
                    "MQ3406: OrderView.items: through 'customer' ends at CustomerEntity, not at ItemEntity, the root "
                            + "of ItemView")),
            of("MQ3407", c -> fails(
                    with(TAGGED_ENTITY, c.model("TaggedView", "@QueryModel(root = TaggedEntity.class)", ID,
                            "@Child(through = \"tags\") Optional<String> tags")),
                    "MQ3407: TaggedView.tags: through 'tags' ends at the element collection 'tags', and a value "
                            + "child is a List or Set of its element type, found Optional<String>")),
            of("MQ3409", c -> fails(
                    with(c.model("ItemView", ITEM, ID), c.model("OrderView", ORDER, ID,
                            "@Child(correlated = true, through = \"items\") List<ItemView> items")),
                    "MQ3409: OrderView.items: @Child(correlated = true) takes no key, foreignKey or through; the "
                            + "fetch plan's correlation matches the children")),
            of("MQ3501", c -> fails(
                    with(TICKET_ENTITY, NOTE_ENTITY,
                            c.model("TicketRow", INSERT_TICKET, "@PrimaryKey String code",
                                    "@Column(attribute = \"id\") Long ticketId"),
                            c.model("TicketDraft", INSERT_TICKET, "String createdBy"),
                            c.model("NoteRow", "@InsertModel(root = NoteEntity.class)", ID, "String text")),
                    "MQ3501: TicketRow.code: @PrimaryKey must be TicketEntity's id 'id'; an insert writes the id",
                    "MQ3501: TicketRow.ticketId: 'id' is TicketEntity's id; mark the field @PrimaryKey",
                    "MQ3501: TicketDraft: TicketEntity's id 'id' has no @GeneratedValue or generator annotation; "
                            + "name it "
                            + "with @PrimaryKey",
                    "MQ3501: NoteRow.id: NoteEntity's id 'id' is generated (@GeneratedValue or a generator "
                            + "annotation); leave it out of the "
                            + "model")),
            of("MQ3502", c -> fails(
                    with(TICKET_ENTITY, c.customerView(), c.model("TicketRow",
                            INSERT_TICKET + "\n@FilterColumn(name = \"CUSTOMER_NAME\", path = \"customer.name\")", ID,
                            "@Join Optional<CustomerView> customer", COUNT + " Long lines", "@GroupBy String code",
                            "@Computed(CustomerView.class) BigDecimal computed",
                            "@Child(foreignKey = \"id\") List<CustomerView> notes", "@Transient String draft",
                            "@Selected SelectSet<TicketRow> selected")),
                    "MQ3502: TicketRow.customer: @Join isn't allowed on @InsertModel; write the foreign key with "
                            + "@Column(attribute = \"customer\") Long customerId",
                    "MQ3502: TicketRow.lines: @Aggregate isn't allowed on @InsertModel; an insert reads no row of its "
                            + "root",
                    "MQ3502: TicketRow.code: @GroupBy isn't allowed on @InsertModel; an insert reads no row of its "
                            + "root",
                    "MQ3502: TicketRow.computed: @Computed isn't allowed on @InsertModel; an insert reads no row of "
                            + "its root",
                    "MQ3502: TicketRow.notes: @Child isn't allowed on @InsertModel; an insert reads no row of its "
                            + "root",
                    "MQ3502: TicketRow.draft: @Transient isn't allowed on @InsertModel; every field is a column of "
                            + "the rows an insert writes",
                    "MQ3502: TicketRow.selected: @Selected isn't allowed on @InsertModel; an insert reads no row of "
                            + "its root",
                    "MQ3502: TicketRow @FilterColumn(CUSTOMER_NAME): @FilterColumn isn't allowed on @InsertModel; an "
                            + "insert reads no row of its root")),
            of("MQ3503", c -> fails(
                    with(TICKET_ENTITY, c.model("TicketRow",
                            "@QueryModel(root = TicketEntity.class)\n" + INSERT_TICKET, ID, "String code")),
                    "MQ3503: TicketRow: @QueryModel and @InsertModel each generate a QModel class for it; keep one")),
            of("MQ3504", c -> warns(
                    with(LEGACY_ENTITY, c.model("LegacyRow", "@InsertModel(root = LegacyEntity.class)",
                            "String name", "boolean active")),
                    "models.QLegacyRow",
                    "MQ3504: LegacyRow: LegacyEntity has no id type the processor can see; insert(rows) and "
                            + "persist(row) return its keys as Object")),
            of("MQ3505", c -> fails(
                    with(SALE_ENTITY, c.model("SalesSummary",
                            "@QueryModel(root = SaleEntity.class, generateInserts = true)", "@GroupBy String region",
                            COUNT + " Long lines")),
                    "MQ3505: SalesSummary: generateInserts needs an ungrouped model with at least one root column it "
                            + "can write")));

    /** An {@code ExpressionDefinition<model, type>} over a constant, for a field whose annotations are at issue. */
    private static JavaFileObject expression(String name, String model, String type) {
        String value = type.equals("String") ? "\"x\"" : "1";
        return source("models." + name, """
                package models;

                import com.rey.modelquery.core.Expr;
                import com.rey.modelquery.core.ExpressionDefinition;
                import com.rey.modelquery.core.ExpressionField;

                public final class %1$s implements ExpressionDefinition<%2$s, %3$s> {
                    public static final %1$s INSTANCE = new %1$s();

                    @Override
                    public ExpressionField<%2$s, %3$s> expression() {
                        return Expr.constant(%4$s);
                    }
                }
                """.formatted(name, model, type, value));
    }

    private static final String SOURCE = "@SourceModel(root = OrderEntity.class)";
    private static final String CUSTOMER_SOURCE = "@SourceModel(root = CustomerEntity.class)";
    private static final JavaFileObject LEVEL = expression("Level", "OrderView", "Integer");
    private static final String RANK = "@Window(function = WindowFunction.ROW_NUMBER, orderBy = \"id\")";

    /** One row per pair of field annotations where one would be ignored: one error, on the pair (D-384, D-416). */
    private static final List<Case> PAIRS = List.of(
            of("MQ3204", c -> fails(
                    with(c.customerView(), c.model("OrderView", ORDER, ID, "@Join @Column(attribute = "
                            + "\"customer\") Optional<CustomerView> payer")),
                    "MQ3204: OrderView.payer: @Join can't be combined with @Column")),
            of("MQ3204", c -> fails(
                    with(c.customerView(), c.model("OrderView", ORDER, ID, "@Join @PrimaryKey "
                            + "Optional<CustomerView> customer")),
                    "MQ3204: OrderView.customer: @Join can't be combined with @PrimaryKey")),
            of("MQ3204", c -> fails(
                    c.model("OrderView", ORDER, ID, "@GroupBy @Transient String status"),
                    "MQ3204: OrderView.status: @GroupBy can't be combined with @Transient")),
            of("MQ3401", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @Column List<OrderView> orders")),
                    "MQ3401: CustomerView.orders: @Child can't be combined with @Column")),
            of("MQ3401", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @PrimaryKey List<OrderView> orders")),
                    "MQ3401: CustomerView.orders: @Child can't be combined with @PrimaryKey")),
            of("MQ3401", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @ExcludeFromDefaults List<OrderView> orders")),
                    "MQ3401: CustomerView.orders: @Child can't be combined with @ExcludeFromDefaults")),
            of("MQ3401", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @Window(function = WindowFunction.ROW_NUMBER, "
                                    + "orderBy = \"id\") List<OrderView> orders")),
                    "MQ3401: CustomerView.orders: @Child can't be combined with @Window")),
            of("MQ3037", c -> fails(
                    c.model("OrderView", ORDER, ID, "@Depth @Transient Integer depth"),
                    "MQ3037: OrderView.depth: @Depth is only allowed on a @SourceModel; only a source recurses")),
            of("MQ3037", c -> fails(
                    with(c.customerView(), c.model("OrderView", ORDER, ID, "@Depth @Join Optional<CustomerView> "
                            + "customer")),
                    "MQ3037: OrderView.customer: @Depth is only allowed on a @SourceModel; only a source recurses")),
            of("MQ3037", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @Depth List<OrderView> orders")),
                    "MQ3037: CustomerView.orders: @Depth is only allowed on a @SourceModel; only a source recurses")),
            of("MQ3204", c -> fails(
                    c.model("OrderView", SOURCE, ID, RANK + " @GroupBy Long rank"),
                    "MQ3204: OrderView.rank: @GroupBy can't be combined with @Window")),
            of("MQ3032", c -> fails(
                    c.model("OrderView", SOURCE, ID, RANK + " @Column Long rank"),
                    "MQ3032: OrderView.rank: @Window can't be combined with @Column")),
            of("MQ3032", c -> fails(
                    c.model("OrderView", SOURCE, ID, RANK + " @PrimaryKey Long rank"),
                    "MQ3032: OrderView.rank: @Window can't be combined with @PrimaryKey")),
            of("MQ3032", c -> fails(
                    c.model("OrderView", SOURCE, ID, RANK + " @Transient Long rank"),
                    "MQ3032: OrderView.rank: @Window can't be combined with @Transient")),
            of("MQ3032", c -> fails(
                    with(c.customerView(), c.model("OrderView", SOURCE, ID, RANK + " @Join(attribute = "
                            + "\"customer\") Optional<CustomerView> rank")),
                    "MQ3032: OrderView.rank: @Window can't be combined with @Join")),
            of("MQ3032", c -> fails(
                    with(DOUBLED, c.model("OrderView", SOURCE, ID, RANK + " @Computed(Doubled.class) BigDecimal "
                            + "doubled")),
                    "MQ3032: OrderView.doubled: @Window can't be combined with @Computed")),
            of("MQ3032", c -> fails(
                    c.model("OrderView", SOURCE, ID, "@Discriminator(\"ORDER\") @PrimaryKey " + RANK + " String kind"),
                    "MQ3032: OrderView.kind: @Window can't be combined with @Discriminator")),
            of("MQ3204", c -> fails(
                    c.model("OrderView", ORDER, ID, "@Transient @Column String status"),
                    "MQ3204: OrderView.status: @Transient can't be combined with @Column")),
            of("MQ3204", c -> fails(
                    c.model("OrderView", ORDER, ID, "@Transient @PrimaryKey Long other"),
                    "MQ3204: OrderView.other: @Transient can't be combined with @PrimaryKey")),
            of("MQ3204", c -> fails(
                    with(c.customerView(), c.model("OrderView", ORDER, ID, "@Transient @Join "
                            + "Optional<CustomerView> customer")),
                    "MQ3204: OrderView.customer: @Transient can't be combined with @Join")),
            of("MQ3204", c -> fails(
                    c.model("OrderView", ORDER, ID, "@Transient @ExcludeFromDefaults String status"),
                    "MQ3204: OrderView.status: @Transient can't be combined with @ExcludeFromDefaults")),
            of("MQ3204", c -> fails(
                    c.model("OrderView", ORDER, ID, "@Transient @Subtype Class<? extends OrderEntity> kind"),
                    "MQ3204: OrderView.kind: @Transient can't be combined with @Subtype")),
            of("MQ3204", c -> fails(
                    c.model("OrderPatch", "@UpdateModel(root = OrderEntity.class)", ID, "@Transient @Column String "
                            + "status"),
                    "MQ3204: OrderPatch.status: @Transient can't be combined with @Column")),
            of("MQ3034", c -> fails(
                    c.model("OrderView", SOURCE, ID, "@Discriminator(\"ORDER\") @Transient String kind"),
                    "MQ3034: OrderView.kind: @Discriminator can't be combined with @Transient")),
            of("MQ3034", c -> fails(
                    c.model("OrderView", SOURCE, ID, "@Discriminator(\"ORDER\") @PrimaryKey @Transient String kind"),
                    "MQ3034: OrderView.kind: @Discriminator can't be combined with @Transient")),
            of("MQ3034", c -> fails(
                    c.model("OrderView", SOURCE, ID, "@Discriminator(\"ORDER\") @PrimaryKey @Column String kind"),
                    "MQ3034: OrderView.kind: @Discriminator can't be combined with @Column")),
            of("MQ3037", c -> fails(
                    c.model("OrderView", SOURCE, ID, "@Depth @Transient Integer depth"),
                    "MQ3037: OrderView.depth: @Depth can't be combined with @Transient")),
            of("MQ3037", c -> fails(
                    c.model("OrderView", SOURCE, ID, "@Depth @Column(attribute = \"status\") Integer depth"),
                    "MQ3037: OrderView.depth: @Depth can't be combined with @Column")),
            of("MQ3032", c -> fails(
                    c.model("OrderView", SOURCE, "@PrimaryKey @GroupBy Long id", RANK + " " + COUNT + " Long rank"),
                    "MQ3032: OrderView.rank: @Window can't be combined with @Aggregate")),
            of("MQ3037", c -> fails(
                    with(LEVEL, c.model("OrderView", SOURCE, ID, "@Depth @Computed(Level.class) Integer depth")),
                    "MQ3037: OrderView.depth: @Depth can't be combined with @Computed")),
            of("MQ3030", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER_SOURCE, ID,
                            "@Child(foreignKey = \"customer.id\") @Depth List<OrderView> orders")),
                    "MQ3030: CustomerView.orders: @Child needs a parent query to fill it; a @SourceModel is one "
                            + "statement")),
            of("MQ3401", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @Join List<OrderView> orders")),
                    "MQ3401: CustomerView.orders: @Child can't be combined with @Join")),
            of("MQ3401", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @Transient List<OrderView> orders")),
                    "MQ3401: CustomerView.orders: @Child can't be combined with @Transient")),
            of("MQ3401", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @Aggregate(fn = AggregateFunction.COUNT) List<OrderView> orders")),
                    "MQ3401: CustomerView.orders: @Child can't be combined with @Aggregate")),
            of("MQ3401", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @GroupBy List<OrderView> orders")),
                    "MQ3401: CustomerView.orders: @Child can't be combined with @GroupBy")),
            of("MQ3043", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @Subtype List<OrderView> orders")),
                    "MQ3043: CustomerView.orders: @Subtype must be Class<? extends CustomerEntity>, found List<OrderView>")),
            of("MQ3034", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @Discriminator(\"ORDER\") List<OrderView> orders")),
                    "MQ3034: CustomerView.orders: @Discriminator is only allowed on a @SourceModel, where it fixes a branch's constant")),
            of("MQ3044", c -> fails(
                    with(c.model("OrderView", ORDER, ID), c.model("CustomerView", CUSTOMER, ID,
                            "@Child(foreignKey = \"customer.id\") @com.rey.modelquery.annotations.SourceColumn(join = \"x\", field = \"y\") List<OrderView> orders")),
                    "MQ3044: CustomerView.orders: @SourceColumn can't be combined with @Aggregate, @Computed, "
                            + "@Window, @Join, @Transient, @Child or @Selected")));

    @Test
    void ac_proc_84_a_model_its_generated_class_cannot_name_or_create_is_an_error() {
        JavaFileObject shapes = source("models.Shapes", """
                package models;

                import com.rey.modelquery.annotations.InsertModel;
                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.QueryModel;
                import com.rey.modelquery.annotations.SourceModel;
                import com.rey.modelquery.annotations.UpdateModel;
                import com.rey.modelquery.processor.fixture.*;

                public class Shapes {
                    @QueryModel(root = OrderEntity.class)
                    private record Hidden(@PrimaryKey Long id) {}

                    @QueryModel(root = OrderEntity.class)
                    private static class HiddenClass {
                        @PrimaryKey private Long id;
                        public void setId(Long id) { this.id = id; }
                    }

                    private static class Box {
                        @SourceModel(root = OrderEntity.class)
                        record Boxed(@PrimaryKey Long id) {}
                    }

                    @UpdateModel(root = OrderEntity.class)
                    private record HiddenPatch(@PrimaryKey Long id, String status) {}

                    @InsertModel(root = OrderEntity.class)
                    private record HiddenRow(@PrimaryKey Long id, String status) {}

                    @QueryModel(root = OrderEntity.class)
                    public class Inner {
                        @PrimaryKey private Long id;
                        public void setId(Long id) { this.id = id; }
                    }

                    @lombok.NoArgsConstructor
                    @QueryModel(root = OrderEntity.class)
                    public abstract static class Abstracted {
                        @PrimaryKey private Long id;
                        public void setId(Long id) { this.id = id; }
                    }
                }
                """);

        Compilation compilation = compile(shapes);

        String named = " is generated in models and names it; make it package-private or public";
        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                "MQ3024: Hidden is private, but QHidden" + named,
                "MQ3024: HiddenClass is private, but QHiddenClass" + named,
                "MQ3024: Boxed: its enclosing Box is private, but QBoxed" + named,
                "MQ3024: HiddenPatch is private, but QHiddenPatch" + named,
                "MQ3024: HiddenRow is private, but QHiddenRow" + named,
                "MQ3008: Inner: is an inner class, so the generated mapper can't create it; make it static",
                "MQ3008: Abstracted: is abstract, so the generated mapper can't create it");

        // Bound from its own package; another package cannot name a private model at all.
        JavaFileObject bound = source("models.Bound", """
                package models;

                import com.rey.modelquery.annotations.BindQueryModel;
                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.processor.fixture.*;

                public class Bound {
                    private record Hid(@PrimaryKey Long id) {}

                    private static class HidClass {
                        @PrimaryKey private Long id;
                        public void setId(Long id) { this.id = id; }
                    }

                    private static class Box {
                        public record Boxed(@PrimaryKey Long id) {}
                    }

                    @BindQueryModel(model = Hid.class, root = OrderEntity.class)
                    static class A {}

                    @BindQueryModel(model = HidClass.class, root = OrderEntity.class)
                    static class B {}

                    @BindQueryModel(model = Box.Boxed.class, root = OrderEntity.class)
                    static class C {}
                }
                """);
        assertThat(errors(compile(bound))).containsExactlyInAnyOrder(
                "MQ3024: Hid is private, but QHid" + named,
                "MQ3024: HidClass is private, but QHidClass" + named,
                "MQ3024: Boxed: its enclosing Box is private, but QBoxed" + named);
    }

    static Stream<Arguments> matrix() {
        return runs(CASES);
    }

    static Stream<Arguments> pairs() {
        return runs(PAIRS);
    }

    private static Stream<Arguments> runs(List<Case> cases) {
        var runs = new ArrayList<Arguments>();
        for (Case matrixCase : cases) {
            for (Shape shape : matrixCase.shapes()) {
                for (boolean lombok : new boolean[] {false, true}) {
                    runs.add(Arguments.of(matrixCase.code() + " " + shape + " lombok=" + (lombok ? "on" : "off"),
                            matrixCase.build().apply(new Ctx(shape, lombok)), lombok));
                }
            }
        }
        return runs.stream();
    }

    @DisplayName("every live code, with its message")
    @ParameterizedTest(name = "{0}")
    @MethodSource("matrix")
    void ac_diag_01_each_live_code_reports_its_message(String name, Scenario scenario, boolean lombok) {
        var compiler = lombok
                ? javac().withProcessors(ProcessorHarness.lombok(), new ModelQueryProcessor())
                : javac().withProcessors(new ModelQueryProcessor());

        Compilation compilation = compiler.compile(scenario.sources());

        if (scenario.warning()) {
            // MQ3016 and MQ3504 warn and the QModel is still written (R-DIAG-02).
            assertThat(compilation.status()).isEqualTo(Compilation.Status.SUCCESS);
            assertThat(compilation.warnings().stream().map(w -> w.getMessage(Locale.ROOT))
                    .filter(text -> text.startsWith("MQ")))
                    .containsExactlyInAnyOrderElementsOf(scenario.messages());
            assertThat(compilation.generatedSourceFile(scenario.generated())).isPresent();
        } else {
            assertThat(compilation.status()).isEqualTo(Compilation.Status.FAILURE);
            assertThat(errors(compilation)).containsExactlyInAnyOrderElementsOf(scenario.messages());
        }
    }

    @DisplayName("a pair of annotations where one would be ignored, with its message")
    @ParameterizedTest(name = "{index} {0}")
    @MethodSource("pairs")
    void ac_proc_82_a_pair_where_one_annotation_is_ignored_is_an_error(String name, Scenario scenario,
            boolean lombok) {
        ac_diag_01_each_live_code_reports_its_message(name, scenario, lombok);
    }
}
