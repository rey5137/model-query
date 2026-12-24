package com.rey.modelquery.test;

import static com.rey.modelquery.test.FilterMatchers.distinctFrom;
import static com.rey.modelquery.test.FilterMatchers.distinctFromColumn;
import static com.rey.modelquery.test.FilterMatchers.notDistinctFrom;
import static com.rey.modelquery.test.FilterMatchers.notDistinctFromColumn;
import static com.rey.modelquery.test.FilterMatchers.notOfType;
import static com.rey.modelquery.test.FilterMatchers.ofType;
import static com.rey.modelquery.test.QueryAssertions.assertThatQuery;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import jakarta.persistence.criteria.JoinType;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** The matchers of the null-safe and entity-type operators (R-FLT-28, R-FLT-29, R-INS-07). */
class FilterMatchersOperatorTest {

    static class Payment {}

    static final class Card extends Payment {}

    static final class Cash extends Payment {}

    static final class Order {}

    static final class OrderView {}

    private static final TableField<Order, Order> ROOT = TableField.root(Order.class);
    private static final TableField<Order, Payment> PAYMENT = TableField.join(ROOT, "payment", JoinType.LEFT);
    private static final TableField<Order, Payment> REFUND = TableField.join(ROOT, "refund", JoinType.LEFT);
    private static final OrderedColumnField<OrderView, Order, Long> ID =
            ColumnField.of(OrderView.class, ROOT, "id", Long.class);
    private static final OrderedColumnField<OrderView, Order, String> NAME =
            ColumnField.of(OrderView.class, ROOT, "name", String.class);
    private static final OrderedColumnField<OrderView, Order, String> ALIAS =
            ColumnField.of(OrderView.class, ROOT, "alias", String.class);

    private static ModelQuery<Order, Long, OrderView> query(UnaryOperator<Filters<OrderView>> f) {
        return ModelQuery.builder(ROOT, row -> new OrderView())
                .select(SelectSet.of(ID, NAME))
                .primaryKey(PrimaryKey.of(ID))
                .where(f)
                .build();
    }

    @Test
    void ac_ins_36_null_safe_value_matchers_match_the_value_and_the_absent_value() {
        var value = query(f -> f.distinctFrom(NAME, "a").notDistinctFrom(ALIAS, "b"));
        var absent = query(f -> f.distinctFrom(NAME, (String) null).notDistinctFrom(ALIAS, (String) null));

        assertThatQuery(value).hasFilters(distinctFrom(NAME, "a"), notDistinctFrom(ALIAS, "b"));
        assertThatQuery(absent).hasFilters(distinctFrom(NAME, null), notDistinctFrom(ALIAS, null));

        // each operand, then a null expectation against a value and the reverse
        assertThatThrownBy(() -> assertThatQuery(value).containsFilter(distinctFrom(ALIAS, "a")))
                .hasMessageContaining("DISTINCT_FROM(OrderView.alias, \"a\")")
                .hasMessageContaining("  DISTINCT_FROM(OrderView.name, \"a\")");
        assertThatThrownBy(() -> assertThatQuery(value).containsFilter(distinctFrom(NAME, "z")))
                .hasMessageContaining("DISTINCT_FROM(OrderView.name, \"z\")");
        assertThatThrownBy(() -> assertThatQuery(value).containsFilter(notDistinctFrom(NAME, "a")))
                .hasMessageContaining("NOT_DISTINCT_FROM(OrderView.name, \"a\")");
        assertThatThrownBy(() -> assertThatQuery(value).containsFilter(distinctFrom(NAME, null)))
                .hasMessageContaining("DISTINCT_FROM(OrderView.name)");
        assertThatThrownBy(() -> assertThatQuery(absent).containsFilter(distinctFrom(NAME, "a")))
                .hasMessageContaining("  DISTINCT_FROM(OrderView.name)");
        assertThatThrownBy(() -> assertThatQuery(value).containsFilter(notDistinctFrom(ALIAS, null)))
                .hasMessageContaining("NOT_DISTINCT_FROM(OrderView.alias)");
        assertThatThrownBy(() -> assertThatQuery(absent).containsFilter(notDistinctFrom(ALIAS, "b")))
                .hasMessageContaining("  NOT_DISTINCT_FROM(OrderView.alias)");
    }

    @Test
    void ac_ins_36_null_safe_column_matchers_match_both_columns_in_order() {
        var q = query(f -> f.distinctFromColumn(NAME, ALIAS).notDistinctFromColumn(ALIAS, NAME));

        assertThatQuery(q).hasFilters(distinctFromColumn(NAME, ALIAS), notDistinctFromColumn(ALIAS, NAME));
        assertThatThrownBy(() -> assertThatQuery(q).containsFilter(distinctFromColumn(ALIAS, NAME)))
                .hasMessageContaining("DISTINCT_FROM_COLUMN(OrderView.alias, OrderView.name)")
                .hasMessageContaining("  DISTINCT_FROM_COLUMN(OrderView.name, OrderView.alias)");
        assertThatThrownBy(() -> assertThatQuery(q).containsFilter(distinctFromColumn(NAME, NAME)))
                .hasMessageContaining("DISTINCT_FROM_COLUMN(OrderView.name, OrderView.name)");
        assertThatThrownBy(() -> assertThatQuery(q).containsFilter(notDistinctFromColumn(NAME, ALIAS)))
                .hasMessageContaining("NOT_DISTINCT_FROM_COLUMN(OrderView.name, OrderView.alias)");
    }

    @Test
    void ac_ins_36_entity_type_matchers_match_the_types_in_any_order_and_count_repeats() {
        var q = query(f -> f.ofType(PAYMENT, Card.class, Cash.class).notOfType(REFUND, List.of(Cash.class)));

        assertThatQuery(q).hasFilters(ofType(PAYMENT, Cash.class, Card.class), notOfType(REFUND, Cash.class));
        assertThatQuery(q).hasFilters(ofType(PAYMENT, List.of(Cash.class, Card.class)),
                notOfType(REFUND, List.of(Cash.class)));
        assertThatThrownBy(() -> assertThatQuery(q).containsFilter(ofType(REFUND, Card.class, Cash.class)))
                .hasMessageContaining("OF_TYPE(")
                .hasMessageContaining(Card.class.getName());
        assertThatThrownBy(() -> assertThatQuery(q).containsFilter(ofType(PAYMENT, Card.class)))
                .hasMessageContaining(Card.class.getName());
        assertThatThrownBy(() -> assertThatQuery(q).containsFilter(ofType(PAYMENT, Card.class, Card.class)))
                .hasMessageContaining(Card.class.getName() + ", class " + Card.class.getName());
        assertThatThrownBy(() -> assertThatQuery(q).containsFilter(notOfType(PAYMENT, Card.class, Cash.class)))
                .hasMessageContaining("NOT_OF_TYPE(");
        assertThatThrownBy(() -> assertThatQuery(q).containsFilter(notOfType(REFUND, List.of(Card.class))))
                .hasMessageContaining("NOT_OF_TYPE(")
                .hasMessageContaining(Card.class.getName());
    }

    @Test
    void ac_ins_36_an_empty_collection_of_types_matches_only_an_empty_one() {
        var q = query(f -> f.ofType(PAYMENT, List.of()));

        assertThatQuery(q).hasFilters(ofType(PAYMENT, List.of()));
        assertThatThrownBy(() -> assertThatQuery(q).containsFilter(ofType(PAYMENT, Card.class)))
                .hasMessageContaining("  OF_TYPE(typeOf(join 'payment' (LEFT)))");
        assertThatThrownBy(() -> assertThatQuery(q).containsFilter(notOfType(PAYMENT, List.of())))
                .hasMessageContaining("NOT_OF_TYPE(");
    }
}
