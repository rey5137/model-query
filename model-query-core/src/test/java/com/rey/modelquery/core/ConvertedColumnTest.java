package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Convert;
import jakarta.persistence.Converter;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embedded;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.JoinType;
import java.lang.reflect.Proxy;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** A column carrying a {@link ColumnConverter}, before any Criteria query exists (spec api/10 R-COL-14, D-37). */
class ConvertedColumnTest {

    static final class Order {}

    static final class Item {}

    static final class OrderView {}

    static final class ItemView {}

    enum Status { NEW, PAID }

    /** Two attribute values map to one model value, so it is not a bijection. */
    static final class StatusConverter implements ColumnConverter<Status, String> {
        @Override
        public Status toModel(String attribute) {
            return Status.valueOf(attribute.toUpperCase());
        }

        @Override
        public String toAttribute(Status model) {
            return model.name();
        }
    }

    static final class CentsConverter implements ColumnConverter<Long, Integer> {
        @Override
        public Long toModel(Integer attribute) {
            return attribute * 100L;
        }

        @Override
        public Integer toAttribute(Long model) {
            return (int) (model / 100);
        }
    }

    private static final TableField<Order, Order> ROOT = TableField.root(Order.class);
    private static final TableField<Item, Item> ITEM_ROOT = TableField.root(Item.class);
    private static final TableField<Item, Order> ITEM_ORDER =
            TableField.join(ITEM_ROOT, "order", jakarta.persistence.criteria.JoinType.LEFT);

    private static final ColumnField<OrderView, Order, Status> STATUS =
            ColumnField.of(OrderView.class, ROOT, "status", Status.class, String.class, new StatusConverter());
    private static final ColumnField<OrderView, Order, String> STATUS_TEXT =
            ColumnField.of(OrderView.class, ROOT, "status", String.class);
    private static final ColumnField<OrderView, Order, Long> CENTS =
            ColumnField.of(OrderView.class, ROOT, "total", Long.class, int.class, new CentsConverter());

    @Test
    void ac_col_11_row_get_converts_what_was_read_and_row_raw_does_not() {
        RowSelection selection = RowSelection.of(List.of(STATUS, CENTS));
        Row row = selection.row(tuple(Map.of("c0", "paid", "c1", 7)));

        assertThat(row.get(STATUS)).isEqualTo(Status.PAID);
        assertThat(row.raw(STATUS)).isEqualTo("paid");
        assertThat(row.get(CENTS)).isEqualTo(700L);
        assertThat(row.raw(CENTS)).isEqualTo(7);
        assertThat(STATUS.type()).isEqualTo(Status.class);
        assertThat(CENTS.type()).isEqualTo(Long.class);
    }

    @Test
    void ac_col_11_a_null_value_is_never_given_to_the_converter() {
        Row row = RowSelection.of(List.of(STATUS)).row(tuple(new HashMap<>()));

        assertThat(row.get(STATUS)).isNull();
        assertThat(row.raw(STATUS)).isNull();
        // Not selected: no value is read, so none is converted.
        assertThat(row.get(CENTS)).isNull();
        assertThat(row.raw(CENTS)).isNull();
    }

    @Test
    void ac_col_11_row_raw_of_an_unconverted_column_is_its_value() {
        Row row = RowSelection.of(List.of(STATUS_TEXT)).row(tuple(Map.of("c0", "NEW")));

        assertThat(row.raw(STATUS_TEXT)).isEqualTo(row.get(STATUS_TEXT)).isEqualTo("NEW");
    }

    @Test
    void ac_col_11_with_table_keeps_the_converter_and_a_scoped_row_converts() {
        ColumnField<ItemView, Order, Status> nested = STATUS.withTable(ItemView.class, ITEM_ORDER);
        Row row = RowSelection.of(List.of(nested)).row(tuple(Map.of("c0", "new")));

        assertThat(row.get(nested)).isEqualTo(Status.NEW);
        assertThat(row.scoped(ITEM_ORDER).get(STATUS)).isEqualTo(Status.NEW);
        assertThat(row.scoped(ITEM_ORDER).raw(STATUS)).isEqualTo("new");
        // The same attribute without the converter is another column, so the scope does not find it.
        assertThat(row.scoped(ITEM_ORDER).isSelected(
                ColumnField.of(OrderView.class, ROOT, "status", Status.class))).isFalse();
    }

    @Test
    void ac_col_11_columns_are_equal_only_when_their_converters_are_of_the_same_class() {
        var same = ColumnField.of(OrderView.class, ROOT, "status", Status.class, String.class, new StatusConverter());
        var other = ColumnField.of(OrderView.class, ROOT, "status", Status.class, String.class,
                new ColumnConverter<Status, String>() {
                    @Override
                    public Status toModel(String attribute) {
                        return Status.NEW;
                    }

                    @Override
                    public String toAttribute(Status model) {
                        return "NEW";
                    }
                });
        var unconverted = ColumnField.of(OrderView.class, ROOT, "status", Status.class);

        assertThat(same).isEqualTo(STATUS).hasSameHashCodeAs(STATUS);
        assertThat(other).isNotEqualTo(STATUS);
        assertThat(unconverted).isNotEqualTo(STATUS);
    }

    @Test
    void ac_col_11_an_aggregate_function_over_a_converted_column_throws_mq1408() {
        // min, max and countDistinct over a converter that is not ordered do not compile (OrderedColumnFieldTest).
        assertMq1408(() -> Agg.sum(CENTS));
        assertMq1408(() -> Agg.sumAsLong(CENTS));
        assertMq1408(() -> Agg.avg(CENTS));
        // Agg.of aggregates the attribute itself, so it takes the column's path.
        assertThat(Agg.<OrderView, String>of("minStatus", String.class,
                (ctx, cb) -> cb.least(STATUS_TEXT.path(ctx)))).isNotNull();
    }

    static void assertMq1408(org.assertj.core.api.ThrowableAssert.ThrowingCallable factory) {
        assertThatThrownBy(factory)
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1408))
                .hasMessageStartingWith("MQ1408: OrderView.")
                .hasMessageEndingWith(": an aggregate function does not take a column that has a ColumnConverter, "
                        + "since the database computes over attribute values; "
                        + "aggregate the attribute with Agg.of");
    }

    /** A tuple that answers {@code get(alias)} only, which is all a {@link Row} reads. */
    private static Tuple tuple(Map<String, Object> values) {
        return (Tuple) Proxy.newProxyInstance(ConvertedColumnTest.class.getClassLoader(), new Class<?>[] {Tuple.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("get") && args.length == 1 && args[0] instanceof String alias) {
                        return values.get(alias);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    /** A model String read from an Integer attribute: neither a String nor the same attribute as STATUS_TEXT. */
    static final class CodeConverter implements ColumnConverter<String, Integer> {
        @Override
        public String toModel(Integer attribute) {
            return attribute.toString();
        }

        @Override
        public Integer toAttribute(String model) {
            return Integer.valueOf(model);
        }
    }

    private static final ColumnField<OrderView, Order, String> CODE =
            ColumnField.of(OrderView.class, ROOT, "code", String.class, Integer.class, new CodeConverter());

    @Test
    void ac_col_11_a_string_operator_on_a_converted_column_of_another_attribute_type_throws_mq1001() {
        assertThatThrownBy(() -> FilterGroup.<OrderView>collect(f -> f.like(CODE, "1", LikeMode.CONTAINS)))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessageContaining("MQ1001").hasMessageContaining("like(...)")
                .hasMessageContaining("CodeConverter").hasMessageContaining("Integer");
        assertThatThrownBy(() -> FilterGroup.<OrderView>collect(f -> f.eqIgnoreCase(CODE, "1")))
                .hasMessageContaining("MQ1001");
    }

    @Test
    void ac_flt_20_field_sets_check_converted_attribute_types_even_without_params() {
        var other = ColumnField.of(OrderView.class, ROOT, "other", Long.class, Integer.class, new CentsConverter());
        var plain = ColumnField.of(OrderView.class, ROOT, "plain", Long.class);
        assertThatThrownBy(() -> FilterGroup.<OrderView>collect(f -> f.in(CENTS, other, plain)))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1001));
        assertThatThrownBy(() -> FilterGroup.<OrderView>collect(f -> f.notIn(CENTS, other, other, plain)))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1001));
        assertThat(FilterGroup.<OrderView>collect(f -> f.in(CENTS, other, other).notIn(CENTS, other, other)))
                .hasSize(2);
    }

    @Test
    void ac_col_11_comparing_a_converted_column_with_one_of_another_attribute_type_throws_mq1001() {
        assertThatThrownBy(() -> FilterGroup.<OrderView>collect(f -> f.compare(CODE, Op.EQ, STATUS_TEXT)))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessageContaining("MQ1001").hasMessageContaining("Integer").hasMessageContaining("String");
    }

    // ---- columns that do not store their values alike (D-373)

    static class TextConverter implements AttributeConverter<String, String> {
        @Override
        public String convertToDatabaseColumn(String value) {
            return value;
        }

        @Override
        public String convertToEntityAttribute(String stored) {
            return stored;
        }
    }

    @Converter
    static final class Lower extends TextConverter {}

    @Converter
    static final class Upper extends TextConverter {}

    @Converter(autoApply = true)
    static final class Everywhere extends TextConverter {}

    static final class Trimmed implements ColumnConverter<String, String> {
        @Override
        public String toModel(String attribute) {
            return attribute.trim();
        }

        @Override
        public String toAttribute(String model) {
            return model;
        }
    }

    static final class Padded implements ColumnConverter<String, String> {
        @Override
        public String toModel(String attribute) {
            return attribute;
        }

        @Override
        public String toAttribute(String model) {
            return model + " ";
        }
    }

    static class Generic<T> {
        T erased;
        List<T> erasedTags;
    }

    @Embeddable
    static class Address {
        String city;
        @Enumerated(EnumType.STRING)
        Status kind;
    }

    static class Region {
        @Id
        @Enumerated(EnumType.STRING)
        Status id;
        Status rank;
    }

    static class Place {
        @EmbeddedId
        Address id;
    }

    static class Shipment {
        Status ordinal;
        @Enumerated(EnumType.STRING)
        Status name;
    }

    static final class Express extends Shipment {
        @Convert(converter = Lower.class)
        String code;
    }

    @Convert(attributeName = "home.city", converter = Lower.class)
    @Convert(attributeName = "depots.value.city", converter = Lower.class)
    @Convert(attributeName = "notes.value", converter = Lower.class)
    static final class Parcel extends Generic<String> {
        String plain;
        @Convert(converter = Lower.class)
        String lower;
        @Convert(converter = Lower.class)
        String lowerToo;
        @Convert(converter = Upper.class)
        String upper;
        @Convert(converter = Everywhere.class)
        String everywhere;
        @Convert(disableConversion = true)
        String disabled;
        @Convert
        String unnamed;
        Status unannotated;
        @Enumerated
        Status ordinal;
        @Enumerated(EnumType.STRING)
        Status name;
        @Embedded
        Address home;
        @Embedded
        Address work;
        @ManyToOne
        Region region;
        @ManyToOne
        Place place;
        @OneToMany
        List<Shipment> shipments;
        @ElementCollection
        List<Status> ranks;
        @ElementCollection
        @Enumerated(EnumType.STRING)
        List<Status> names;
        @ElementCollection
        @Convert(converter = Lower.class, attributeName = "value")
        Map<String, String> labels;
        @ElementCollection
        Map<String, String> notes;
        @ElementCollection
        @Convert(converter = Lower.class, attributeName = "value.city")
        Map<String, Address> stops;
        @ElementCollection
        Map<String, Address> depots;
        @ElementCollection
        Map<String, Address> plainStops;
        @Temporal(TemporalType.DATE)
        Date day;
        @Temporal(TemporalType.TIMESTAMP)
        Date instant;
    }

    static final class ParcelView {}

    private static final TableField<Parcel, Parcel> PARCEL = TableField.root(Parcel.class);

    private static ColumnField<ParcelView, ?, String> text(String attribute) {
        return ColumnField.of(ParcelView.class, PARCEL, attribute, String.class);
    }

    private static ColumnField<ParcelView, ?, String> text(String attribute,
            ColumnConverter<String, String> converter) {
        return ColumnField.of(ParcelView.class, PARCEL, attribute, String.class, String.class, converter);
    }

    private static ColumnField<ParcelView, ?, Status> status(String attribute) {
        return ColumnField.of(ParcelView.class, PARCEL, attribute, Status.class);
    }

    private static ColumnField<ParcelView, ?, Status> element(String attribute) {
        return ColumnField.element(ParcelView.class, TableField.join(PARCEL, attribute, JoinType.LEFT), Status.class);
    }

    /** Every form that compares two columns, each recording {@code left} against {@code right}. */
    private static <C> List<UnaryOperator<Filters<ParcelView>>> comparisons(ColumnField<ParcelView, ?, C> left,
            ColumnField<ParcelView, ?, C> right, Class<C> type) {
        FilterOperator<C, C> same = FilterOperator.of("same", (ctx, l, r) -> ctx.cb().equal(l, r));
        return List.of(
                f -> f.compare(left, Op.EQ, right),
                f -> f.compare(left, Op.LT, right),
                f -> f.distinctFromColumn(left, right),
                f -> f.notDistinctFromColumn(left, right),
                f -> f.in(left, right, right),
                f -> f.in(left, left, left, right),
                f -> f.notIn(left, right, left),
                f -> f.notIn(left, left, right, left),
                f -> f.in(left, SubSelect.of(right)),
                f -> f.notIn(left, SubSelect.of(right)),
                f -> f.op(same, left, right),
                f -> f.not(n -> n.compare(left, Op.EQ, right)));
    }

    private static <C> void refused(ColumnField<ParcelView, ?, C> left, ColumnField<ParcelView, ?, C> right,
            Class<C> type, String leftForm, String rightForm) {
        for (var comparison : comparisons(left, right, type)) {
            assertThatThrownBy(() -> FilterGroup.<ParcelView>collect(comparison))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1001))
                    .hasMessageContaining(left + " (" + leftForm + ")")
                    .hasMessageContaining(right + " (" + rightForm + ")")
                    .hasMessageContaining("compare columns stored alike").hasMessageContaining("Filters.add");
        }
        for (var comparison : comparisons(right, left, type)) {
            assertThatThrownBy(() -> FilterGroup.<ParcelView>collect(comparison)).hasMessageContaining("MQ1001");
        }
    }

    private static <C> void passes(ColumnField<ParcelView, ?, C> left, ColumnField<ParcelView, ?, C> right,
            Class<C> type) {
        comparisons(left, right, type).forEach(c -> assertThat(FilterGroup.<ParcelView>collect(c)).hasSize(1));
        comparisons(right, left, type).forEach(c -> assertThat(FilterGroup.<ParcelView>collect(c)).hasSize(1));
    }

    private static String model(Class<?> converter) {
        return "String read through the converter " + converter.getName();
    }

    private static String jpa(Class<?> converter) {
        return "String stored through @Convert " + converter.getName();
    }

    @Test
    void ac_flt_46_a_model_converter_against_none_or_another_is_refused_in_every_form() {
        refused(text("plain", new Trimmed()), text("plain"), String.class, model(Trimmed.class), "plain String");
        refused(text("plain", new Trimmed()), text("plain", new Padded()), String.class, model(Trimmed.class),
                model(Padded.class));
        // One converter over attributes that differ below it still compares unlike stored values.
        refused(text("lower", new Trimmed()), text("disabled", new Trimmed()), String.class,
                jpa(Lower.class) + " read through the converter " + Trimmed.class.getName(), model(Trimmed.class));
        passes(text("plain", new Trimmed()), text("disabled", new Trimmed()), String.class);
    }

    @Test
    void ac_flt_46_different_jpa_converters_or_one_side_converted_is_refused_in_every_form() {
        refused(text("lower"), text("upper"), String.class, jpa(Lower.class), jpa(Upper.class));
        refused(text("lower"), text("plain"), String.class, jpa(Lower.class), "plain String");
        refused(text("everywhere"), text("disabled"), String.class, jpa(Everywhere.class), "plain String");
        refused(text("home.city"), text("work.city"), String.class, jpa(Lower.class), "plain String");
        passes(text("lower"), text("lowerToo"), String.class);
        passes(text("home.city"), text("lower"), String.class);
        passes(text("plain"), text("disabled"), String.class);
    }

    @Test
    void ac_flt_46_an_ordinal_enum_against_a_string_one_is_refused_in_every_form() {
        refused(status("ordinal"), status("name"), Status.class, "Status stored as its ORDINAL",
                "Status stored as its STRING");
        refused(status("unannotated"), status("name"), Status.class, "Status stored as its ORDINAL",
                "Status stored as its STRING");
        refused(status("ordinal"), status("home.kind"), Status.class, "Status stored as its ORDINAL",
                "Status stored as its STRING");
        passes(status("ordinal"), status("unannotated"), Status.class);
        passes(status("name"), status("home.kind"), Status.class);
    }

    @Test
    void ac_flt_46_a_to_one_compares_the_mapping_of_the_id_it_stores() {
        refused(status("region"), status("ordinal"), Status.class, "Status stored as its STRING",
                "Status stored as its ORDINAL");
        passes(status("region"), status("name"), Status.class);
        // A composite id has no one mapping to compare.
        passes(status("place"), status("name"), Status.class);
        passes(status("place"), status("ordinal"), Status.class);
    }

    @Test
    void ac_flt_46_a_joined_a_treated_and_an_element_column_resolve_to_their_own_attribute() {
        var shipments = TableField.join(PARCEL, "shipments", JoinType.LEFT);
        ColumnField<ParcelView, ?, Status> joined =
                ColumnField.of(ParcelView.class, shipments, "ordinal", Status.class);
        refused(joined, status("name"), Status.class, "Status stored as its ORDINAL", "Status stored as its STRING");
        passes(joined, status("ordinal"), Status.class);

        refused(element("ranks"), element("names"), Status.class, "Status stored as its ORDINAL",
                "Status stored as its STRING");
        passes(element("names"), status("name"), Status.class);

        var shipment = TableField.root(Shipment.class);
        ColumnField<ParcelView, ?, String> code =
                ColumnField.of(ParcelView.class, shipment.treat(Express.class), "code", String.class);
        refused(code, text("plain"), String.class, jpa(Lower.class), "plain String");
        passes(code, text("lower"), String.class);
    }

    @Test
    void ac_flt_46_a_mapping_the_library_cannot_see_passes() {
        for (String unseen : List.of("missing", "erased", "unnamed")) {
            passes(text(unseen), text("lower"), String.class);
            passes(text(unseen), text("plain"), String.class);
            passes(text(unseen), text("disabled"), String.class);
        }
        for (String unseen : List.of("missing", "erased")) {
            passes(status(unseen), status("name"), Status.class);
            passes(status(unseen), status("ordinal"), Status.class);
        }
        passes(element("erasedTags"), element("names"), Status.class);
        // An auto-applied converter may well convert the plain side too.
        passes(text("everywhere"), text("plain"), String.class);
    }

    @Test
    void ac_flt_46_a_map_with_a_convert_on_it_or_on_its_entity_is_unknown_down_to_its_components() {
        for (String map : List.of("labels", "notes")) {
            ColumnField<ParcelView, ?, String> value = ColumnField.element(ParcelView.class,
                    TableField.join(PARCEL, map, JoinType.LEFT), String.class);
            passes(value, text("plain"), String.class);
            passes(value, text("lower"), String.class);
            passes(value, text("upper"), String.class);
        }
        for (String map : List.of("stops", "depots")) {
            passes(city(map), text("plain"), String.class);
            passes(city(map), text("lower"), String.class);
            passes(city(map), text("upper"), String.class);
        }
        // Without a @Convert the map's component is read as any other.
        passes(city("plainStops"), text("plain"), String.class);
        refused(city("plainStops"), text("lower"), String.class, "plain String", jpa(Lower.class));
    }

    private static ColumnField<ParcelView, ?, String> city(String map) {
        return ColumnField.of(ParcelView.class, TableField.join(PARCEL, map, JoinType.LEFT), "city", String.class);
    }

    @Test
    void ac_flt_46_a_comparison_does_not_check_temporal() {
        passes(ColumnField.of(ParcelView.class, PARCEL, "day", Date.class),
                ColumnField.of(ParcelView.class, PARCEL, "instant", Date.class), Date.class);
    }

    @Test
    void ac_flt_46_an_expression_operand_is_typed_by_its_attribute_only() {
        ExpressionField<ParcelView, String> value = Expr.value("x");
        for (var column : List.of(text("plain"), text("lower"), text("plain", new Trimmed()))) {
            assertThat(FilterGroup.<ParcelView>collect(f -> f.compare(column, Op.EQ, value).in(column, value, value)
                    .notDistinctFromColumn(value, column))).hasSize(3);
        }
        ExpressionField<ParcelView, String> either = Expr.coalesce(text("plain"), text("disabled"));
        assertThat(FilterGroup.<ParcelView>collect(f -> f.compare(either, Op.EQ, text("lower")))).hasSize(1);
    }

    @Test
    void ac_flt_46_an_embeddable_is_compared_whole_so_a_component_override_is_not_seen() {
        // The class overrides home.city with a converter that work.city does not have.
        passes(ColumnField.of(ParcelView.class, PARCEL, "home", Address.class),
                ColumnField.of(ParcelView.class, PARCEL, "work", Address.class), Address.class);
        refused(text("home.city"), text("work.city"), String.class, jpa(Lower.class), "plain String");
    }

    @Test
    void ac_flt_46_a_having_comparison_of_extrema_carries_the_columns_mapping() {
        var lower = Agg.min(ordered("lower"));
        var plain = Agg.max(ordered("plain"));
        assertThatThrownBy(() -> HavingGroup.<ParcelView>collect(h -> h.compare(lower, Op.EQ, plain)))
                .hasMessageContaining("MQ1001").hasMessageContaining(jpa(Lower.class));
        FilterOperator<String, String> same = FilterOperator.of("same", (ctx, l, r) -> ctx.cb().equal(l, r));
        assertThatThrownBy(() -> HavingGroup.<ParcelView>collect(h -> h.op(same, plain, lower)))
                .hasMessageContaining("MQ1001");
        var too = Agg.max(ordered("lowerToo"));
        assertThat(HavingGroup.<ParcelView>collect(h -> h.compare(lower, Op.EQ, too)).filters()).hasSize(1);
        // A count is computed, whatever it counts.
        assertThat(HavingGroup.<ParcelView>collect(h -> h.compare(Agg.count(ordered("lower")), Op.EQ,
                Agg.count(ordered("plain")))).filters()).hasSize(1);
    }

    private static OrderedColumnField<ParcelView, ?, String> ordered(String attribute) {
        return ColumnField.of(ParcelView.class, PARCEL, attribute, String.class);
    }

    @Test
    void ac_flt_46_a_source_column_carries_the_mapping_it_was_selected_from() {
        var lower = over(over(text("lower").named("code")).named("again"));
        refused(lower, text("plain"), String.class, jpa(Lower.class), "plain String");
        passes(lower, text("lowerToo"), String.class);
        var trimmed = over(text("plain", new Trimmed()).named("code"));
        refused(trimmed, text("plain"), String.class, model(Trimmed.class), "plain String");
        passes(trimmed, text("disabled", new Trimmed()), String.class);

        ColumnField<ParcelView, ?, Status> name = ColumnField.over(ParcelView.class,
                TableField.source(ParcelView.class), status("name").named("status"));
        refused(name, status("ordinal"), Status.class, "Status stored as its STRING", "Status stored as its ORDINAL");

        // A computed column of a source has no attribute mapping, as the expression has none.
        ColumnField<ParcelView, ?, String> computed = ColumnField.over(ParcelView.class,
                TableField.source(ParcelView.class), Expr.coalesce(text("plain"), text("disabled")).named("either"));
        passes(computed, text("lower"), String.class);
    }

    private static ColumnField<ParcelView, ?, String> over(ColumnField<ParcelView, ?, String> field) {
        return ColumnField.over(ParcelView.class, TableField.source(ParcelView.class), field);
    }
}
