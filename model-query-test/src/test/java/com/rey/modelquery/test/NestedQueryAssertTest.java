package com.rey.modelquery.test;

import static com.rey.modelquery.test.FilterMatchers.gt;
import static com.rey.modelquery.test.QueryAssertions.assertThatQuery;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.JoinField;
import com.rey.modelquery.core.MapChildField;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValueChildField;
import jakarta.persistence.criteria.JoinType;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Navigation below the first level of a fetch plan: children of children, and children under join plans (R-INS-06). */
class NestedQueryAssertTest {

    static final class Order {}

    static final class Customer {}

    static final class Country {}

    static final class Item {}

    static final class Part {}

    static final class OrderView {}

    static final class CustomerView {}

    static final class CountryView {}

    static final class ItemView {}

    static final class PartView {}

    private static final TableField<Order, Order> ORDER = TableField.root(Order.class);
    private static final TableField<Order, Customer> ORDER_CUSTOMER =
            TableField.join(ORDER, "customer", JoinType.LEFT);
    private static final TableField<Customer, Customer> CUSTOMER = TableField.root(Customer.class);
    private static final TableField<Customer, Country> CUSTOMER_COUNTRY =
            TableField.join(CUSTOMER, "country", JoinType.LEFT);
    private static final TableField<Country, Country> COUNTRY = TableField.root(Country.class);
    private static final TableField<Item, Item> ITEM = TableField.root(Item.class);
    private static final TableField<Part, Part> PART = TableField.root(Part.class);

    private static final OrderedColumnField<OrderView, Order, Long> ORDER_ID =
            ColumnField.of(OrderView.class, ORDER, "id", Long.class);
    private static final OrderedColumnField<CustomerView, Customer, Long> CUSTOMER_ID =
            ColumnField.of(CustomerView.class, CUSTOMER, "id", Long.class);
    private static final OrderedColumnField<CountryView, Country, Long> COUNTRY_ID =
            ColumnField.of(CountryView.class, COUNTRY, "id", Long.class);
    private static final OrderedColumnField<ItemView, Item, Long> ITEM_ID =
            ColumnField.of(ItemView.class, ITEM, "id", Long.class);
    private static final OrderedColumnField<PartView, Part, Long> PART_ID =
            ColumnField.of(PartView.class, PART, "id", Long.class);
    private static final OrderedColumnField<PartView, Part, Long> PART_ITEM_ID =
            ColumnField.of(PartView.class, PART, "itemId", Long.class);
    private static final OrderedColumnField<ItemView, Item, Long> ITEM_OWNER_ID =
            ColumnField.of(ItemView.class, ITEM, "ownerId", Long.class);

    private static final JoinField<OrderView, CustomerView> BUYER = join("customer", OrderView.class, ORDER_CUSTOMER);
    private static final JoinField<CustomerView, CountryView> HOME =
            join("country", CustomerView.class, CUSTOMER_COUNTRY);

    private static final ChildField<OrderView, ItemView> ITEMS = items("items", ORDER_ID);
    private static final ChildField<CustomerView, ItemView> WISHES = items("wishes", CUSTOMER_ID);
    private static final ChildField<CountryView, ItemView> STOCK = items("stock", COUNTRY_ID);
    private static final ChildField<ItemView, PartView> PARTS = parts("parts");
    private static final ChildField<ItemView, PartView> SPARES = parts("spares");
    private static final CorrelatedChildField<ItemView, PartView> NEWER = newer();
    private static final ValueChildField<ItemView, String> TAGS = tags("tags", ITEM_ID, ITEM);
    private static final ValueChildField<CustomerView, String> PHONES = tags("phones", CUSTOMER_ID, CUSTOMER);
    private static final MapChildField<ItemView, String, String> LABELS = labels("labels", ITEM_ID, ITEM);
    private static final MapChildField<CustomerView, String, String> NOTES = labels("notes", CUSTOMER_ID, CUSTOMER);

    /** {@code items}, with parts below them, and below the customer join and its country join. */
    private static ModelQuery<Order, Long, OrderView> query() {
        FetchPlan<PartView> parts = FetchPlan.of(SelectSet.of(PART_ID));
        FetchPlan<ItemView> items = FetchPlan.of(SelectSet.of(ITEM_ID))
                .child(PARTS, parts, c -> c.where(f -> f.gt(PART_ID, 1L)).maxPerParent(4))
                .child(NEWER, parts, (f, o) -> f.compare(PART_ITEM_ID, Op.GT, o.column(ITEM_ID)), c -> c.unbounded())
                .values(TAGS, q -> q.maxPerParent(2))
                .map(LABELS);
        FetchPlan<CountryView> country = FetchPlan.of(SelectSet.of(COUNTRY_ID))
                .child(STOCK, FetchPlan.of(SelectSet.of(ITEM_ID)));
        FetchPlan<CustomerView> customer = FetchPlan.of(SelectSet.of(CUSTOMER_ID))
                .child(WISHES, items)
                .values(PHONES)
                .map(NOTES, q -> q.maxPerParent(5))
                .join(HOME, country);
        return ModelQuery.builder(ORDER, row -> new OrderView())
                .primaryKey(PrimaryKey.of(ORDER_ID))
                .fetch(FetchPlan.of(SelectSet.of(ORDER_ID)).child(ITEMS, items).join(BUYER, customer))
                .build();
    }

    @Test
    void ac_ins_38_a_child_of_a_child_is_asserted_with_its_values_and_maps() {
        var items = assertThatQuery(query()).child(ITEMS);

        items.child(PARTS).hasFilters(gt(PART_ID, 1L)).hasMaxPerParent(4).hasSelection(PART_ID, PART_ITEM_ID);
        items.child(NEWER).hasMaxPerParent(0);
        items.values(TAGS).hasMaxPerParent(2);
        items.map(LABELS).hasNoMaxPerParent();
    }

    @Test
    void ac_ins_39_a_child_under_a_join_plan_and_a_join_under_a_join_are_asserted() {
        var customer = assertThatQuery(query()).joinPlan(BUYER);

        customer.child(WISHES).child(PARTS).hasMaxPerParent(4);
        customer.child(WISHES).child(NEWER).hasMaxPerParent(0);
        customer.values(PHONES).hasNoMaxPerParent();
        customer.map(NOTES).hasMaxPerParent(5);
        customer.joinPlan(HOME).child(STOCK).hasNoFilters();
    }

    @Test
    void ac_ins_38_a_failure_below_a_child_names_it_and_keeps_the_description() {
        assertThatThrownBy(() -> assertThatQuery(query()).as("search").child(ITEMS).child(PARTS).hasMaxPerParent(9))
                .isInstanceOf(AssertionError.class)
                .hasMessageStartingWith("[search] Expecting the child query of ItemView.parts to load at most 9");
        assertThatThrownBy(() -> assertThatQuery(query()).as("search").child(ITEMS).child(SPARES))
                .isInstanceOf(AssertionError.class)
                .hasMessage(String.format("[search] Expecting the child query of OrderView.items to load the child "
                        + "ItemView.spares, but its fetch plan loads%n  [ItemView.parts, ItemView.newer, "
                        + "ItemView.tags, ItemView.labels]"));
        assertThatThrownBy(() -> assertThatQuery(query()).child(ITEMS).joinPlan(join("maker", ItemView.class, ITEM)))
                .isInstanceOf(AssertionError.class)
                .hasMessage(String.format("Expecting the child query of OrderView.items to have the join plan "
                        + "ItemView.maker, but its fetch plan has the join plans%n  (none)"));
    }

    @Test
    void ac_ins_39_a_failure_under_a_join_plan_names_the_joins_and_keeps_the_description() {
        assertThatThrownBy(() -> assertThatQuery(query()).as("search").joinPlan(BUYER).joinPlan(HOME).child(WISHES_AT))
                .isInstanceOf(AssertionError.class)
                .hasMessage(String.format("[search] Expecting the join plan OrderView.customer.country to load the "
                        + "child OrderView.customer.country.wishes, but its fetch plan loads%n  [CountryView.stock]"));
        assertThatThrownBy(() -> assertThatQuery(query()).as("search").joinPlan(BUYER).child(WISHES)
                        .hasMaxPerParent(9))
                .isInstanceOf(AssertionError.class)
                .hasMessageStartingWith("[search] Expecting the child query of CustomerView.wishes to load at most 9");
        assertThatThrownBy(() -> assertThatQuery(query()).joinPlan(join("seller", OrderView.class, ORDER)))
                .isInstanceOf(AssertionError.class)
                .hasMessage(String.format("Expecting the query of OrderView to have the join plan OrderView.seller, "
                        + "but its fetch plan has the join plans%n  [OrderView.customer]"));
        ModelQuery<Order, ?, OrderView> noPlan = ModelQuery.builder(ORDER, row -> new OrderView())
                .select(SelectSet.of(ORDER_ID))
                .build();
        assertThatThrownBy(() -> assertThatQuery(noPlan).joinPlan(BUYER))
                .isInstanceOf(AssertionError.class)
                .hasMessage("Expecting the query of OrderView to load the join plan OrderView.customer, "
                        + "but it has no fetch plan");
    }

    @Test
    void ac_ins_39_a_load_found_only_under_join_plans_is_listed_after_its_join_fields() {
        assertThatThrownBy(() -> assertThatQuery(query()).child(WISHES_OF_ORDER))
                .isInstanceOf(AssertionError.class)
                .hasMessage(String.format("Expecting the query of OrderView to load the child OrderView.wishes, "
                        + "but its fetch plan loads%n  [OrderView.items, customer: CustomerView.wishes, "
                        + "customer: CustomerView.phones, customer: CustomerView.notes, "
                        + "customer.country: CountryView.stock]"));
    }

    private static final ChildField<CountryView, ItemView> WISHES_AT = items("wishes", COUNTRY_ID);
    private static final ChildField<OrderView, ItemView> WISHES_OF_ORDER = items("wishes", ORDER_ID);

    private static <M, N> JoinField<M, N> join(String name, Class<M> model, TableField<?, ?> table) {
        return new JoinField<>() {
            @Override public String name() { return name; }
            @Override public Class<M> model() { return model; }
            @Override public TableField<?, ?> table() { return table; }
            @Override public Optional<N> get(M parent) { return Optional.empty(); }
            @Override public M with(M parent, N nested) { return parent; }
        };
    }

    private static <M> ChildField<M, ItemView> items(String name, ColumnField<M, ?, ?> key) {
        return new ChildField<>() {
            @Override public String name() { return name; }
            @Override public ColumnField<M, ?, ?> key() { return key; }
            @Override public Optional<ColumnField<ItemView, ?, ?>> foreignKey() { return Optional.of(ITEM_OWNER_ID); }
            @Override public Optional<TableField<?, ?>> through() { return Optional.empty(); }
            @Override public boolean isToMany() { return true; }
            @Override public ModelQuery.Builder<?, ?, ItemView> query() {
                return ModelQuery.builder(ITEM, row -> new ItemView()).primaryKey(PrimaryKey.of(ITEM_ID));
            }
            @Override public M with(M parent, List<ItemView> children) { return parent; }
        };
    }

    private static ChildField<ItemView, PartView> parts(String name) {
        return new ChildField<>() {
            @Override public String name() { return name; }
            @Override public ColumnField<ItemView, ?, ?> key() { return ITEM_ID; }
            @Override public Optional<ColumnField<PartView, ?, ?>> foreignKey() { return Optional.of(PART_ITEM_ID); }
            @Override public Optional<TableField<?, ?>> through() { return Optional.empty(); }
            @Override public boolean isToMany() { return true; }
            @Override public ModelQuery.Builder<?, ?, PartView> query() {
                return ModelQuery.builder(PART, row -> new PartView()).primaryKey(PrimaryKey.of(PART_ID));
            }
            @Override public ItemView with(ItemView parent, List<PartView> children) { return parent; }
        };
    }

    private static CorrelatedChildField<ItemView, PartView> newer() {
        return new CorrelatedChildField<>() {
            @Override public String name() { return "newer"; }
            @Override public ColumnField<ItemView, ?, ?> key() { return ITEM_ID; }
            @Override public boolean isToMany() { return true; }
            @Override public ModelQuery.Builder<?, ?, PartView> query() {
                return ModelQuery.builder(PART, row -> new PartView()).primaryKey(PrimaryKey.of(PART_ID));
            }
            @Override public ItemView with(ItemView parent, List<PartView> children) { return parent; }
        };
    }

    private static <M> ValueChildField<M, String> tags(String name, ColumnField<M, ?, ?> key, TableField<?, ?> owner) {
        return new ValueChildField<>() {
            @Override public String name() { return name; }
            @Override public ColumnField<M, ?, ?> key() { return key; }
            @Override public TableField<?, ?> owner() { return owner; }
            @Override public String attribute() { return name; }
            @Override public Class<String> elementType() { return String.class; }
            @Override public boolean isOrdered() { return false; }
            @Override public boolean ordersByValue() { return true; }
            @Override public M with(M parent, List<String> values) { return parent; }
        };
    }

    private static <M> MapChildField<M, String, String> labels(String name, ColumnField<M, ?, ?> key,
            TableField<?, ?> owner) {
        return new MapChildField<>() {
            @Override public String name() { return name; }
            @Override public ColumnField<M, ?, ?> key() { return key; }
            @Override public TableField<?, ?> owner() { return owner; }
            @Override public String attribute() { return name; }
            @Override public Class<String> keyType() { return String.class; }
            @Override public Class<String> valueType() { return String.class; }
            @Override public M with(M parent, Map<String, String> entries) { return parent; }
        };
    }
}
