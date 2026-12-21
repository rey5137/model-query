package com.rey.modelquery.core;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.SortSpec.Key;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/**
 * A fetch plan's selection, the columns it needs and its build-time checks, before any Criteria query exists (spec
 * api/15 R-FCH-01, R-FCH-02, R-FCH-07, R-FCH-10, R-FCH-11, R-FCH-13). The fixture copies the generated
 * {@code QCountryView}, {@code QCustomerView} and {@code QInvoiceView} of the processor's golden files.
 */
class FetchPlanTest {

    static final class CountryEntity {}

    static final class CustomerEntity {}

    static final class InvoiceEntity {}

    static final class LineEntity {}

    static final class CountryView {}

    static final class CustomerView {}

    static final class InvoiceView {}

    static final class LineView {}

    // QCountryView
    private static final TableField<CountryEntity, CountryEntity> COUNTRY_ROOT = TableField.root(CountryEntity.class);
    private static final OrderedColumnField<CountryView, CountryEntity, String> CODE =
            ColumnField.of(CountryView.class, COUNTRY_ROOT, "code", String.class).named("code");
    private static final OrderedColumnField<CountryView, CountryEntity, String> NAME =
            ColumnField.of(CountryView.class, COUNTRY_ROOT, "name", String.class).named("name");
    private static final PrimaryKey<CountryView, String> COUNTRY_KEY = PrimaryKey.of(CODE);

    // QCustomerView
    private static final TableField<CustomerEntity, CustomerEntity> CUSTOMER_ROOT =
            TableField.root(CustomerEntity.class);
    private static final TableField<CustomerEntity, CountryEntity> COUNTRY_TABLE = TableField
            .<CustomerEntity, CountryEntity>join(CUSTOMER_ROOT, "country", LEFT).presentBy(COUNTRY_KEY)
            .named("country");
    private static final OrderedColumnField<CustomerView, CustomerEntity, Long> CUSTOMER_ID =
            ColumnField.of(CustomerView.class, CUSTOMER_ROOT, "id", Long.class).named("id");
    private static final OrderedColumnField<CustomerView, CustomerEntity, String> CUSTOMER_NAME =
            ColumnField.of(CustomerView.class, CUSTOMER_ROOT, "name", String.class).named("name");
    private static final OrderedColumnField<CustomerView, CustomerEntity, String> CUSTOMER_EMAIL =
            ColumnField.of(CustomerView.class, CUSTOMER_ROOT, "email", String.class);
    private static final OrderedColumnField<CustomerView, CountryEntity, String> COUNTRY_CODE =
            CODE.withTable(CustomerView.class, COUNTRY_TABLE);
    private static final OrderedColumnField<CustomerView, CountryEntity, String> COUNTRY_NAME =
            NAME.withTable(CustomerView.class, COUNTRY_TABLE);
    private static final PrimaryKey<CustomerView, Long> CUSTOMER_KEY = PrimaryKey.of(CUSTOMER_ID);

    // QInvoiceView
    private static final TableField<InvoiceEntity, InvoiceEntity> ROOT = TableField.root(InvoiceEntity.class);
    private static final TableField<InvoiceEntity, CustomerEntity> CUSTOMER_TABLE = TableField
            .<InvoiceEntity, CustomerEntity>join(ROOT, "customer", LEFT).as("customer").presentBy(CUSTOMER_KEY)
            .named("customer");
    private static final TableField<CustomerEntity, CountryEntity> CUSTOMER_COUNTRY_TABLE =
            COUNTRY_TABLE.withParent(CUSTOMER_TABLE);
    private static final TableField<InvoiceEntity, CustomerEntity> BUYER_TABLE = TableField
            .<InvoiceEntity, CustomerEntity>join(ROOT, "customer", INNER).as("payer").presentBy(CUSTOMER_KEY)
            .named("payer");
    private static final TableField<CustomerEntity, CountryEntity> BUYER_COUNTRY_TABLE =
            COUNTRY_TABLE.withParent(BUYER_TABLE);
    private static final OrderedColumnField<InvoiceView, InvoiceEntity, Long> ID =
            ColumnField.of(InvoiceView.class, ROOT, "id", Long.class).named("id");
    private static final OrderedColumnField<InvoiceView, InvoiceEntity, String> STATUS =
            ColumnField.of(InvoiceView.class, ROOT, "status", String.class).named("status");
    private static final OrderedColumnField<InvoiceView, InvoiceEntity, String> NUMBER =
            ColumnField.of(InvoiceView.class, ROOT, "number", String.class).named("number");
    private static final OrderedColumnField<InvoiceView, CustomerEntity, Long> INVOICE_CUSTOMER_ID =
            CUSTOMER_ID.withTable(InvoiceView.class, CUSTOMER_TABLE);
    private static final OrderedColumnField<InvoiceView, CustomerEntity, String> INVOICE_CUSTOMER_NAME =
            CUSTOMER_NAME.withTable(InvoiceView.class, CUSTOMER_TABLE);
    private static final OrderedColumnField<InvoiceView, CountryEntity, String> CUSTOMER_COUNTRY_CODE =
            COUNTRY_CODE.withTable(InvoiceView.class, CUSTOMER_COUNTRY_TABLE);
    private static final OrderedColumnField<InvoiceView, CountryEntity, String> CUSTOMER_COUNTRY_NAME =
            COUNTRY_NAME.withTable(InvoiceView.class, CUSTOMER_COUNTRY_TABLE);
    private static final OrderedColumnField<InvoiceView, CustomerEntity, Long> BUYER_ID =
            CUSTOMER_ID.withTable(InvoiceView.class, BUYER_TABLE);
    private static final OrderedColumnField<InvoiceView, CustomerEntity, String> BUYER_NAME =
            CUSTOMER_NAME.withTable(InvoiceView.class, BUYER_TABLE);
    private static final OrderedColumnField<InvoiceView, CountryEntity, String> BUYER_COUNTRY_CODE =
            COUNTRY_CODE.withTable(InvoiceView.class, BUYER_COUNTRY_TABLE);
    private static final OrderedColumnField<InvoiceView, CountryEntity, String> BUYER_COUNTRY_NAME =
            COUNTRY_NAME.withTable(InvoiceView.class, BUYER_COUNTRY_TABLE);
    private static final PrimaryKey<InvoiceView, Long> KEY = PrimaryKey.of(ID);

    // Hand-written in place of the generated ones (M8.13).
    private static final JoinField<CustomerView, CountryView> COUNTRY_JOIN =
            joinField("country", CustomerView.class, COUNTRY_TABLE);
    private static final JoinField<InvoiceView, CustomerView> CUSTOMER_JOIN =
            joinField("customer", InvoiceView.class, CUSTOMER_TABLE);
    private static final JoinField<InvoiceView, CustomerView> BUYER_JOIN =
            joinField("payer", InvoiceView.class, BUYER_TABLE);

    private static final TableField<LineEntity, LineEntity> LINE_ROOT = TableField.root(LineEntity.class);
    private static final OrderedColumnField<LineView, LineEntity, Long> LINE_ID =
            ColumnField.of(LineView.class, LINE_ROOT, "id", Long.class);
    private static final OrderedColumnField<LineView, LineEntity, Long> LINE_INVOICE_ID =
            ColumnField.of(LineView.class, LINE_ROOT, "invoiceId", Long.class);
    private static final ChildField<InvoiceView, LineView> LINES = childField("lines", ID, LINE_INVOICE_ID,
            () -> ModelQuery.builder(LINE_ROOT, row -> new LineView()).primaryKey(PrimaryKey.of(LINE_ID)));
    private static final ChildField<CustomerView, InvoiceView> INVOICES = childField("invoices", CUSTOMER_ID,
            CUSTOMER_ID.withTable(InvoiceView.class, CUSTOMER_TABLE), FetchPlanTest::invoices);

    private static final FetchPlan<CountryView> COUNTRY = FetchPlan.of(SelectSet.of(CODE, NAME));
    private static final FetchPlan<CustomerView> CUSTOMER =
            FetchPlan.of(SelectSet.of(CUSTOMER_ID, CUSTOMER_NAME)).join(COUNTRY_JOIN, COUNTRY);
    private static final FetchPlan<LineView> LINE = FetchPlan.of(SelectSet.of(LINE_ID));

    private static ModelQuery.Builder<InvoiceEntity, Long, InvoiceView> invoices() {
        return ModelQuery.builder(ROOT, row -> new InvoiceView()).primaryKey(KEY);
    }

    @Test
    void ac_fch_58_project_capped_merges_bounds_without_changing_inputs() {
        var base = FetchPlan.of(SelectSet.of(ID));
        var selection = base.child(LINES, LINE, q -> q.firstPerParent(3));
        var loud = base.child(LINES, LINE, q -> q.maxPerParent(4));
        var strict = base.child(LINES, LINE, q -> q.firstPerParent(2));
        assertThat(strict.projectCapped(selection).childLoads().get(0).firstPerParent()).isEqualTo(2);
        for (var application : List.of(base, loud, base.child(LINES, LINE, q -> q.maxPerParent(3)),
                base.child(LINES, LINE, q -> q.unbounded()),
                base.child(LINES, LINE, q -> q.firstPerParent(5)))) {
            var load = application.projectCapped(selection).childLoads().get(0);
            assertThat(load.firstPerParent()).isEqualTo(3);
            assertThat(load.maxPerParent()).isZero();
        }
        assertThat(loud.project(selection).childLoads().get(0).maxPerParent()).isEqualTo(4);
        assertThat(loud.projectCapped(base.child(LINES, LINE)).childLoads().get(0).maxPerParent()).isEqualTo(4);
        assertThat(loud.childLoads().get(0).maxPerParent()).isEqualTo(4);
        assertThat(selection.childLoads().get(0).firstPerParent()).isEqualTo(3);
    }

    @Test
    void ac_fch_58_project_capped_refuses_to_raise_the_application_maximum() {
        var base = FetchPlan.of(SelectSet.of(ID));
        var application = base.child(LINES, LINE, q -> q.maxPerParent(2));
        var selection = base.child(LINES, LINE, q -> q.firstPerParent(5));
        assertCode(() -> application.projectCapped(selection), MqCode.MQ1716,
                "MQ1716: InvoiceView.lines: firstPerParent(5) exceeds maxPerParent(2)");
        var load = application.project(selection).childLoads().get(0);
        assertThat(load.maxPerParent()).isEqualTo(2);
        assertThat(load.firstPerParent()).isZero();
    }

    @Test
    void ac_fch_58_project_keeps_key_groups() {
        var from = QueryParam.of("from", Long.class);
        var groups = KeyGroups.by(Long.class, key -> key).bind(from, key -> key).assumeInRange();
        var base = FetchPlan.of(SelectSet.of(ID));
        var application = base.child(LINES, LINE, q -> q
                .where(f -> f.compare(LINE_ID, Op.GTE, Expr.param(from))).keyGroups(groups));
        var result = application.project(base.child(LINES, FetchPlan.of(SelectSet.of(LINE_INVOICE_ID))));
        var load = result.childLoads().get(0);
        assertThat(load.keyGroups()).containsSame(groups);
        assertThat(load.query().mapChildOptions(RenderOptions.portable()).bindings())
                .containsEntry(from, KeyGroups.PER_ROUND);
    }

    @Test
    void ac_fch_58_project_through_child_keeps_nested_restrictions() {
        var through = TableField.<CustomerEntity, InvoiceEntity>join(CUSTOMER_ROOT, "invoices", INNER);
        var invoices = childField("invoices", CUSTOMER_ID, null, through, FetchPlanTest::invoices);
        var base = FetchPlan.of(SelectSet.of(CUSTOMER_ID));
        var restricted = FetchPlan.of(SelectSet.of(ID)).child(LINES, LINE, q -> q
                .where(f -> f.eq(LINE_ID, 1L)).maxPerParent(2));
        var selection = FetchPlan.of(SelectSet.of(NUMBER)).child(LINES, LINE);
        var result = base.child(invoices, restricted).project(base.child(invoices, selection));
        var nested = result.childLoads().get(0).query().fetch().orElseThrow().childLoads().get(0);
        assertThat(nested.query().conditions().where()).hasSize(1)
                .isEqualTo(restricted.childLoads().get(0).query().conditions().where());
        assertThat(nested.maxPerParent()).isEqualTo(2);
        assertThat(nested.underJoin()).isSameAs(nested);
        var capped = FetchPlan.of(SelectSet.of(NUMBER)).child(LINES, LINE, q -> q.firstPerParent(1));
        var projected = base.child(invoices, restricted).projectCapped(base.child(invoices, capped));
        var inner = projected.childLoads().get(0).query().fetch().orElseThrow().childLoads().get(0);
        var excessive = FetchPlan.of(SelectSet.of(NUMBER)).child(LINES, LINE, q -> q.firstPerParent(3));
        assertCode(() -> base.child(invoices, restricted).projectCapped(base.child(invoices, excessive)),
                MqCode.MQ1716, "MQ1716: CustomerView.invoices.lines: firstPerParent(3) exceeds maxPerParent(2)");
        assertThat(inner.firstPerParent()).isOne();
        assertThat(inner.query().conditions().where()).hasSize(1);
    }

    @Test
    void ac_fch_58_project_keeps_compiled_queries_recursively_and_takes_the_selected_columns() {
        var base = FetchPlan.of(SelectSet.of(CUSTOMER_ID));
        var invoices = FetchPlan.of(SelectSet.of(STATUS)).child(LINES, LINE, q -> q
                .where(f -> f.eq(LINE_ID, 1L)).orderBy(LINE_ID.desc()).maxPerParent(2));
        var application = base.child(INVOICES, invoices, q -> q.maxPerParent(3));
        var selection = FetchPlan.of(SelectSet.of(CUSTOMER_NAME)).child(INVOICES,
                FetchPlan.of(SelectSet.of(NUMBER)).child(LINES, FetchPlan.of(SelectSet.of(LINE_INVOICE_ID)),
                        q -> q.maxPerParent(8)));

        var result = application.project(selection);
        assertThat(result.select().fields()).containsExactly(CUSTOMER_NAME);
        var invoice = result.childLoads().get(0);
        assertThat(invoice.maxPerParent()).isEqualTo(3);
        assertThat(invoice.query().select().fields()).isEqualTo(List.of(NUMBER, INVOICES.foreignKey().orElseThrow()));
        var line = invoice.query().fetch().orElseThrow().childLoads().get(0);
        var original = invoices.childLoads().get(0);
        assertThat(line.maxPerParent()).isEqualTo(2);
        assertThat(line.query().select().fields()).isEqualTo(List.of(LINE_INVOICE_ID));
        assertThat(line.query().conditions().where()).hasSize(1).isEqualTo(original.query().conditions().where());
        assertThat(line.query().orderBy()).isEqualTo(List.of(LINE_ID.desc()));
        assertThat(original.query().select().fields()).isEqualTo(List.of(LINE_ID, LINE_INVOICE_ID));
        assertThat(selection.childLoads().get(0).query().fetch().orElseThrow().childLoads().get(0).maxPerParent())
                .isEqualTo(8);
    }

    @Test
    void ac_fch_58_project_keeps_value_bounds_and_only_selected_loads_in_selection_order() {
        var tags = valueField("tags");
        var labels = valueField("labels");
        var base = FetchPlan.of(SelectSet.of(ID));
        var application = base.values(tags, q -> q.maxPerParent(3)).map(mapField("prices"))
                .join(CUSTOMER_JOIN, CUSTOMER).enrich(Enricher.of(UnaryOperator.identity(), NUMBER));
        var selection = base.child(LINES, LINE).values(labels, q -> q.maxPerParent(5)).values(tags);
        var result = application.project(selection);
        assertThat(result.valueLoads()).extracting(ValueLoad::maxPerParent).containsExactly(5, 3);
        assertThat(result.childLoads().get(0)).isSameAs(selection.childLoads().get(0));
        assertThat(result.mapLoads()).isEmpty();
        assertThat(result.joinPlans()).isEmpty();
        assertThat(result.enrichers()).isEmpty();
        assertThat(result.project(base).isSelectionOnly()).isTrue();
        assertThat(selection.valueLoads().get(1).maxPerParent()).isZero();
        var reverse = selection.project(application);
        assertThat(reverse.joinPlans()).isEqualTo(application.joinPlans());
        assertThat(reverse.enrichers()).isEqualTo(application.enrichers());
        assertThat(reverse.mapLoads()).isEqualTo(application.mapLoads());
    }

    // ---- AC-FCH-05: re-rooting

    @Test
    void ac_fch_05_a_join_plan_cannot_reroot_named_entity_or_source_joins() {
        var manager = TableField.<CustomerEntity>joinedEntity("manager", CustomerEntity.class);
        var country = TableField.<CustomerEntity, CountryEntity>join(manager, "country", LEFT);
        var totals = TableField.joinedSource("totals", CustomerView.class);
        List<ColumnField<CustomerView, ?, String>> columns = List.of(
                ColumnField.of(CustomerView.class, manager, "name", String.class),
                ColumnField.of(CustomerView.class, country, "name", String.class),
                ColumnField.over(CustomerView.class, totals, CUSTOMER_NAME));

        for (var column : columns) {
            var selected = FetchPlan.of(SelectSet.of(column));
            var needed = FetchPlan.of(SelectSet.of(CUSTOMER_ID))
                    .enrich(Enricher.of(UnaryOperator.identity(), column));
            for (var nested : List.of(selected, needed)) {
                var plan = FetchPlan.of(SelectSet.of(ID)).join(CUSTOMER_JOIN, nested);
                assertThatThrownBy(() -> invoices().fetch(plan).build())
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1003));
                var query = invoices().select(SelectSet.of(ID)).build();
                assertThatThrownBy(() -> query.withFetch(plan))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1003));
            }
        }
    }

    @Test
    void ac_fch_05_a_join_plan_re_roots_equal_to_the_generated_join_constants() {
        var plan = FetchPlan.of(SelectSet.of(ID, STATUS)).join(CUSTOMER_JOIN, CUSTOMER).join(BUYER_JOIN, CUSTOMER);

        // One plan serves on its own and nested: the customer plan's own country join, then both its uses.
        assertThat(CUSTOMER.selection().fields()).containsExactly(CUSTOMER_ID, CUSTOMER_NAME, COUNTRY_CODE,
                COUNTRY_NAME);
        assertThat(invoices().fetch(plan).build().select().fields()).containsExactly(ID, STATUS,
                INVOICE_CUSTOMER_ID, INVOICE_CUSTOMER_NAME, CUSTOMER_COUNTRY_CODE, CUSTOMER_COUNTRY_NAME,
                BUYER_ID, BUYER_NAME, BUYER_COUNTRY_CODE, BUYER_COUNTRY_NAME);
        // Equal as columns, and on the same join path: the two aliased joins to one entity stay apart.
        var rerooted = invoices().fetch(plan).build().select().fields();
        assertThat(((ColumnField<?, ?, ?>) rerooted.get(4)).table().key()).isEqualTo(CUSTOMER_COUNTRY_TABLE.key());
        assertThat(((ColumnField<?, ?, ?>) rerooted.get(8)).table().key()).isEqualTo(BUYER_COUNTRY_TABLE.key());
        var joins = new LinkedHashMap<String, JoinKey>();
        plan.joinTables().forEach((path, table) -> joins.put(path, table.key()));
        assertThat(joins).containsExactly(Map.entry("customer", CUSTOMER_TABLE.key()),
                Map.entry("customer.country", CUSTOMER_COUNTRY_TABLE.key()), Map.entry("payer", BUYER_TABLE.key()),
                Map.entry("payer.country", BUYER_COUNTRY_TABLE.key()));
    }

    @Test
    void ac_fch_05_a_re_rooted_join_column_is_selected_and_sortable() {
        var query = invoices().fetch(FetchPlan.of(SelectSet.of(ID)).join(CUSTOMER_JOIN, CUSTOMER)).build();

        assertThat(query.orderedBy(SortSpec.of(Key.asc("customer.country.name"))).orderBy())
                .containsExactly(CUSTOMER_COUNTRY_NAME.asc());
    }

    // ---- AC-FCH-06, AC-FCH-07: the columns a plan needs (R-FCH-02)

    @Test
    void ac_fch_06_child_keys_and_enricher_columns_are_selected_but_left_out_of_select() {
        Enricher<CustomerView> email = Enricher.of(UnaryOperator.identity(), CUSTOMER_EMAIL);
        Enricher<InvoiceView> number = Enricher.of(UnaryOperator.identity(), NUMBER);
        var plan = FetchPlan.of(SelectSet.of(STATUS))
                .child(LINES, LINE)
                .join(CUSTOMER_JOIN, FetchPlan.of(SelectSet.of(CUSTOMER_NAME)).enrich(email))
                .enrich(number);
        var query = invoices().fetch(plan).build();
        var invoiceEmail = CUSTOMER_EMAIL.withTable(InvoiceView.class, CUSTOMER_TABLE);

        assertThat(plan.needed()).containsExactly(ID, NUMBER, invoiceEmail);
        assertThat(query.select().fields()).containsExactly(STATUS, INVOICE_CUSTOMER_NAME);
        assertThat(query.fetch()).containsSame(plan);
        // After the key, the order and group keys; the presence key of the customer join last, as for a selected one.
        assertThat(query.modelColumns()).containsExactly(STATUS, INVOICE_CUSTOMER_NAME, ID, ID, NUMBER, invoiceEmail,
                INVOICE_CUSTOMER_ID, INVOICE_CUSTOMER_ID);
        // select() leaves them out, so a sort cannot name them.
        assertThatThrownBy(() -> query.orderedBy(SortSpec.of(Key.asc("number"))))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2301));
    }

    @Test
    void ac_fch_06_a_needed_column_under_a_present_by_join_adds_its_presence_key() {
        var plan = FetchPlan.of(SelectSet.of(STATUS))
                .enrich(Enricher.of(UnaryOperator.identity(), INVOICE_CUSTOMER_NAME));

        assertThat(invoices().fetch(plan).build().modelColumns()).containsExactly(STATUS, ID,
                INVOICE_CUSTOMER_NAME, INVOICE_CUSTOMER_ID);
    }

    @Test
    void ac_fch_06_an_enricher_column_on_a_grouped_query_must_be_a_group_key() {
        var plan = FetchPlan.of(SelectSet.of(STATUS, Agg.count(ROOT)))
                .enrich(Enricher.of(UnaryOperator.identity(), NUMBER));

        assertCode(() -> invoices().fetch(plan).groupBy(STATUS).build(), MqCode.MQ1401,
                "MQ1401: InvoiceView.number: read by an enricher of the fetch plan but not in groupBy; an enricher on "
                        + "a grouped query reads group keys");
        assertThatCode(() -> invoices().fetch(plan).groupBy(STATUS, NUMBER).build()).doesNotThrowAnyException();
    }

    @Test
    void ac_fch_06_an_enricher_column_under_a_present_by_join_on_a_grouped_query_needs_its_key_grouped() {
        var plan = FetchPlan.of(SelectSet.of(STATUS, Agg.count(ROOT)))
                .enrich(Enricher.of(UnaryOperator.identity(), INVOICE_CUSTOMER_NAME));

        assertCode(() -> invoices().fetch(plan).groupBy(STATUS, INVOICE_CUSTOMER_NAME).build(), MqCode.MQ1409,
                "MQ1409: InvoiceView.name: selected on a grouped query under the presentBy join 'customer' (LEFT, "
                        + "alias 'customer'), whose key column id is not in groupBy; a grouped query adds no presence "
                        + "key, so group by the key or select the column through a join without presentBy");
    }

    @Test
    void ac_fch_06_an_enricher_declares_a_copy_of_its_columns() {
        var columns = new ColumnField<?, ?, ?>[] {NUMBER};
        @SuppressWarnings("unchecked")
        var enricher = Enricher.byKey(InvoiceView::hashCode, keys -> Map.<Integer, String>of(), (m, v) -> m,
                (ColumnField<InvoiceView, ?, ?>[]) columns);
        columns[0] = STATUS;

        assertThat(enricher.columns()).containsExactly(NUMBER);
        assertThatThrownBy(() -> enricher.columns().add(STATUS)).isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- AC-FCH-07, AC-FCH-05: the MQ17xx checks

    @Test
    void ac_fch_05_a_join_plan_whose_join_has_no_selected_column_throws_mq1701() {
        var empty = FetchPlan.of(SelectSet.<CustomerView>of());

        assertCode(() -> invoices().fetch(FetchPlan.of(SelectSet.of(ID)).join(CUSTOMER_JOIN, empty)).build(),
                MqCode.MQ1701, "MQ1701: InvoiceView.customer: the join plan selects no column under its join, which "
                        + "then reads no nested model; select a column of the nested model in its plan, or drop the "
                        + "join(...)");
        // At any depth: the country join below the customer join.
        var noCountry = FetchPlan.of(SelectSet.of(CUSTOMER_NAME))
                .join(COUNTRY_JOIN, FetchPlan.of(SelectSet.<CountryView>of()));
        assertCode(() -> invoices().fetch(FetchPlan.of(SelectSet.of(ID)).join(CUSTOMER_JOIN, noCountry)).build(),
                MqCode.MQ1701, "MQ1701: InvoiceView.customer.country: the join plan selects no column under its "
                        + "join, which then reads no nested model; select a column of the nested model in its plan, "
                        + "or drop the join(...)");
        // A column selected under the join by the outer plan, or needed by the nested one, is enough.
        assertThatCode(() -> invoices().fetch(FetchPlan.of(SelectSet.of(ID, INVOICE_CUSTOMER_NAME))
                .join(CUSTOMER_JOIN, empty)).build()).doesNotThrowAnyException();
        assertThatCode(() -> invoices().fetch(FetchPlan.of(SelectSet.of(ID))
                .join(CUSTOMER_JOIN, empty.child(INVOICES, FetchPlan.of(SelectSet.of(ID))))).build())
                .doesNotThrowAnyException();
    }

    @Test
    void ac_fch_07_a_duplicate_child_or_join_throws_mq1703() {
        var withLines = FetchPlan.of(SelectSet.of(ID)).child(LINES, LINE);
        var withCustomer = FetchPlan.of(SelectSet.of(ID)).join(CUSTOMER_JOIN, CUSTOMER);

        assertCode(() -> withLines.child(LINES, LINE, c -> c.maxPerParent(5)), MqCode.MQ1703,
                "MQ1703: InvoiceView.lines: the fetch plan names this child twice; pass one plan for it, with "
                        + "everything it loads");
        assertCode(() -> withCustomer.join(CUSTOMER_JOIN, FetchPlan.of(SelectSet.of(CUSTOMER_ID))), MqCode.MQ1703,
                "MQ1703: InvoiceView.customer: the fetch plan names this join twice; pass one plan for it, with "
                        + "everything it loads");
        // Two aliased joins to one entity are two joins.
        assertThatCode(() -> withCustomer.join(BUYER_JOIN, CUSTOMER)).doesNotThrowAnyException();
    }

    @Test
    void ac_fch_07_a_child_on_a_grouped_query_throws_mq1704_at_any_join_depth() {
        var top = FetchPlan.of(SelectSet.of(STATUS, Agg.count(ROOT))).child(LINES, LINE);
        var nested = FetchPlan.of(SelectSet.of(STATUS, Agg.count(ROOT))).join(CUSTOMER_JOIN,
                FetchPlan.of(SelectSet.of(CUSTOMER_NAME)).child(INVOICES, FetchPlan.of(SelectSet.of(ID))));

        // Before MQ1401, which the child's key, not a group key, would raise.
        assertCode(() -> invoices().fetch(top).groupBy(STATUS).build(), MqCode.MQ1704,
                "MQ1704: InvoiceView.lines: a fetch plan loads this child on a grouped query, whose rows have no "
                        + "single key to match children on; load it from an ungrouped query");
        assertCode(() -> invoices().fetch(nested).groupBy(STATUS, INVOICE_CUSTOMER_NAME).build(), MqCode.MQ1704,
                "MQ1704: InvoiceView.customer.invoices: a fetch plan loads this child on a grouped query, whose rows "
                        + "have no single key to match children on; load it from an ungrouped query");
    }

    @Test
    void ac_fch_05_a_join_plan_selecting_an_aggregate_throws_mq1705() {
        var counted = FetchPlan.of(SelectSet.<CustomerView>of(CUSTOMER_NAME, Agg.count(CUSTOMER_ROOT)));
        var plan = FetchPlan.of(SelectSet.of(ID)).join(CUSTOMER_JOIN, counted);
        String message = "MQ1705: InvoiceView.customer: the join plan selects the aggregate count(CustomerEntity), "
                + "which cannot be re-rooted under the join; select the aggregate in the outer plan";

        assertCode(() -> invoices().fetch(plan).build(), MqCode.MQ1705, message);
        var query = invoices().select(SelectSet.of(ID)).build();
        assertCode(() -> query.withFetch(plan), MqCode.MQ1705, message);
    }

    @Test
    void ac_fch_18_a_join_plan_selecting_an_expression_throws_mq1705() {
        ExpressionField<CustomerView, Long> plusOne = Expr.plus(CUSTOMER_ID, 1L);
        var plan = FetchPlan.of(SelectSet.of(ID)).join(CUSTOMER_JOIN, FetchPlan.of(SelectSet.of(plusOne)));
        String message = "MQ1705: InvoiceView.customer: the join plan selects the expression " + plusOne.name()
                + ", which cannot be re-rooted under the join; select the expression in the outer plan";

        assertCode(() -> invoices().fetch(plan).build(), MqCode.MQ1705, message);
        var query = invoices().select(SelectSet.of(ID)).build();
        assertCode(() -> query.withFetch(plan), MqCode.MQ1705, message);
    }

    @Test
    void ac_fch_61_a_cap_needs_an_ungrouped_child_with_a_primary_key() {
        var plan = FetchPlan.of(SelectSet.of(ID));
        var keyless = childField("lines", ID, LINE_INVOICE_ID,
                () -> ModelQuery.builder(LINE_ROOT, row -> new LineView()));
        var grouped = childField("lines", ID, LINE_INVOICE_ID,
                () -> ModelQuery.builder(LINE_ROOT, row -> new LineView()).groupBy(LINE_INVOICE_ID));
        var totals = FetchPlan.of(SelectSet.<LineView>of(LINE_INVOICE_ID, Agg.count(LINE_ROOT)));
        String prefix = "MQ1715: InvoiceView.lines: firstPerParent needs an ungrouped child with a primary key, found ";
        assertCode(() -> plan.child(keyless, LINE, q -> q.firstPerParent(1)), MqCode.MQ1715,
                prefix + "no primary key");
        assertCode(() -> plan.child(grouped, totals, q -> q.firstPerParent(1)), MqCode.MQ1715,
                prefix + "a grouped child");
    }

    @Test
    void ac_fch_59_the_last_bound_wins_without_changing_the_original() {
        ChildQuery<LineView> empty = ChildQuery.empty();
        var max = empty.maxPerParent(5);
        var unlimited = empty.unbounded();
        var capped = max.firstPerParent(3);
        var plan = FetchPlan.of(SelectSet.of(ID));
        for (var query : List.of(capped, unlimited.firstPerParent(3))) {
            var load = plan.child(LINES, LINE, q -> query).childLoads().get(0);
            assertThat(load.firstPerParent()).isEqualTo(3);
            assertThat(load.maxPerParent()).isZero();
            assertThat(query.explicitlyUnbounded()).isFalse();
        }
        var strict = capped.maxPerParent(2);
        assertThat(strict.bound()).isEqualTo(2);
        assertThat(strict.firstPerParent()).isZero();
        var cleared = capped.unbounded();
        assertThat(cleared.explicitlyUnbounded()).isTrue();
        assertThat(cleared.firstPerParent()).isZero();
        assertThat(capped.firstPerParent()).isEqualTo(3);
        assertThat(max.bound()).isEqualTo(5);
        assertThat(unlimited.explicitlyUnbounded()).isTrue();
        assertThat(empty.explicitlyUnbounded()).isFalse();
    }

    @Test
    void ac_fch_59_first_per_parent_below_one_throws_mq2001() {
        ChildQuery<LineView> query = ChildQuery.empty();
        for (int n : new int[] {0, -1}) {
            assertThatThrownBy(() -> query.firstPerParent(n))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2001))
                    .hasMessage("MQ2001: firstPerParent(" + n + ") must be positive");
        }
    }

    @Test
    void ac_fch_59_a_cap_meets_the_correlated_child_bound() {
        var later = laterLines(LINES::query);
        var plan = FetchPlan.of(SelectSet.of(ID)).child(later, LINE,
                (f, outer) -> f.compare(LINE_ID, Op.GT, outer.column(ID)), q -> q.firstPerParent(3));
        assertThat(plan.childLoads().get(0).firstPerParent()).isEqualTo(3);
    }

    @Test
    void ac_proc_72_hand_written_children_retain_entity_joins_at_plan_definition() {
        var detail = EntityJoin.of("detail", InvoiceEntity.class, JoinKind.LEFT,
                List.of(EntityJoin.on(LINE_INVOICE_ID, "id")));
        Supplier<ModelQuery.Builder<?, ?, LineView>> lines = () -> LINES.query().joinEntity(detail);
        var through = TableField.<InvoiceEntity, LineEntity>join(ROOT, "lines", INNER);
        var plan = FetchPlan.of(SelectSet.of(ID));
        var keyed = plan.child(childField("lines", ID, LINE_INVOICE_ID, lines), LINE);
        assertThat(keyed.childLoads().get(0).query().entityJoins()).isEqualTo(List.of(detail));
        var linked = plan.child(childField("lines", ID, null, through, lines), LINE);
        assertThat(linked.childLoads().get(0).query().entityJoins()).isEqualTo(List.of(detail));
        var correlated = plan.child(laterLines(lines), LINE,
                (f, outer) -> f.compare(LINE_ID, Op.GT, outer.column(ID)), q -> q.unbounded());
        assertThat(correlated.childLoads().get(0).query().entityJoins()).isEqualTo(List.of(detail));
    }

    private static CorrelatedChildField<InvoiceView, LineView> laterLines(
            Supplier<ModelQuery.Builder<?, ?, LineView>> lines) {
        return new CorrelatedChildField<>() {
            @Override
            public String name() {
                return "later";
            }

            @Override
            public ColumnField<InvoiceView, ?, ?> key() {
                return ID;
            }

            @Override
            public boolean isToMany() {
                return true;
            }

            @Override
            public ModelQuery.Builder<?, ?, LineView> query() {
                return lines.get();
            }

            @Override
            public InvoiceView with(InvoiceView parent, List<LineView> children) {
                return LINES.with(parent, children);
            }
        };
    }

    @Test
    void ac_fch_08_max_per_parent_below_one_throws_mq2001() {
        ChildQuery<LineView> query = ChildQuery.empty();

        for (int n : new int[] {0, -1}) {
            assertThatThrownBy(() -> query.maxPerParent(n))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2001))
                    .hasMessage("MQ2001: maxPerParent(" + n + ") must be positive");
        }
        assertThat(query.maxPerParent(1).bound()).isEqualTo(1);
        assertThat(query.bound()).isZero();
    }

    @Test
    void ac_fch_04_a_child_query_is_a_copy_per_call() {
        ChildQuery<LineView> query = ChildQuery.empty();
        var ordered = query.orderBy(LINE_INVOICE_ID.desc());
        var filtered = ordered.where(f -> f.eq(LINE_INVOICE_ID, Optional.of(1L)));

        assertThat(query.order()).isEmpty();
        assertThat(ordered.order()).containsExactly(LINE_INVOICE_ID.desc());
        assertThat(ordered.filters()).isEmpty();
        assertThat(filtered.filters()).hasSize(1);
        assertThat(filtered.order()).isEqualTo(ordered.order());
    }

    @Test
    void ac_fch_04_a_child_load_selects_the_foreign_key_with_the_child_filters_and_order() {
        var plan = FetchPlan.of(SelectSet.of(ID)).child(LINES, LINE, c -> c
                .where(f -> f.eq(LINE_INVOICE_ID, Optional.of(1L))).orderBy(LINE_INVOICE_ID.desc()).maxPerParent(3));

        @SuppressWarnings("unchecked") // the plan's only child is LINES
        var load = (ChildLoad<InvoiceView, LineView>) plan.childLoads().get(0);
        assertThat(load.field()).isSameAs(LINES);
        assertThat(load.maxPerParent()).isEqualTo(3);
        assertThat(load.toString()).isEqualTo("InvoiceView.lines");
        // The child plan's selection, then the foreign key a load reads from each child row (R-FCH-05).
        assertThat(load.query().select().fields()).containsExactly(LINE_ID, LINE_INVOICE_ID);
        assertThat(load.query().orderBy()).containsExactly(LINE_INVOICE_ID.desc());
        assertThat(load.query().fetch()).hasValueSatisfying(child -> assertThat(child.isSelectionOnly()).isTrue());
        assertThat(plan.isSelectionOnly()).isFalse();
        assertThat(FetchPlan.of(SelectSet.of(ID)).isSelectionOnly()).isTrue();
    }

    @Test
    void ac_fch_11_a_child_field_needs_exactly_one_of_foreign_key_and_through() {
        var through = TableField.<InvoiceEntity, LineEntity>join(ROOT, "lines", INNER);
        Supplier<ModelQuery.Builder<?, ?, LineView>> lines =
                () -> ModelQuery.builder(LINE_ROOT, row -> new LineView()).primaryKey(PrimaryKey.of(LINE_ID));
        var both = childField("lines", ID, LINE_INVOICE_ID, through, lines);
        var neither = childField("lines", ID, null, null, lines);

        assertThatThrownBy(() -> FetchPlan.of(SelectSet.of(ID)).child(both, LINE))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("InvoiceView.lines: a child field needs exactly one of foreignKey() and through(), found "
                        + "both");
        assertThatThrownBy(() -> FetchPlan.of(SelectSet.of(ID)).child(neither, LINE))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("InvoiceView.lines: a child field needs exactly one of foreignKey() and through(), found "
                        + "neither");
    }

    @Test
    void ac_fch_11_a_through_child_selects_no_foreign_key_and_refuses_a_grouped_model_with_mq1704() {
        var through = TableField.<InvoiceEntity, LineEntity>join(ROOT, "lines", INNER);
        var lines = childField("lines", ID, null, through,
                () -> ModelQuery.builder(LINE_ROOT, row -> new LineView()).primaryKey(PrimaryKey.of(LINE_ID)));
        var plan = FetchPlan.of(SelectSet.of(ID)).child(lines, LINE);

        @SuppressWarnings("unchecked") // the plan's only child is lines
        var load = (ChildLoad<InvoiceView, LineView>) plan.childLoads().get(0);
        assertThat(load.query().select().fields()).containsExactly(LINE_ID);
        var grouped = childField("lines", ID, null, through,
                () -> ModelQuery.builder(LINE_ROOT, row -> new LineView()).groupBy(LINE_INVOICE_ID));
        assertCode(() -> FetchPlan.of(SelectSet.of(ID)).child(grouped,
                        FetchPlan.of(SelectSet.<LineView>of(LINE_INVOICE_ID, Agg.count(LINE_ROOT)))), MqCode.MQ1704,
                "MQ1704: InvoiceView.lines: a child loaded through an association path can't be grouped, since its "
                        + "rows would have to be grouped by the parent's key too");
    }

    // ---- R-FCH-02: select and fetch

    @Test
    void ac_fch_07_build_without_select_or_fetch_throws_mq1202() {
        assertCode(() -> invoices().build(), MqCode.MQ1202,
                "MQ1202: select(...) or fetch(...) is required for a query on InvoiceEntity");
    }

    @Test
    void ac_fch_09_select_after_fetch_drops_the_plan_with_a_warning() {
        var plan = FetchPlan.of(SelectSet.of(ID, STATUS)).child(LINES, LINE);
        List<String> warnings = new ArrayList<>();

        var selected = log(Level.WARNING, warnings, () -> invoices().fetch(plan).select(SelectSet.of(NUMBER)).build());

        assertThat(selected.fetch()).isEmpty();
        assertThat(selected.select().fields()).containsExactly(NUMBER);
        assertThat(warnings).containsExactly("InvoiceView: select(...) after fetch(...) discards the fetch plan, so "
                + "no child, join plan or enricher of it runs; call fetch(...) last, with the selection in its "
                + "FetchPlan.of(...)");
        // The other way round, the plan replaces the selection and nothing is dropped.
        warnings.clear();
        var fetched = log(Level.WARNING, warnings, () -> invoices().select(SelectSet.of(NUMBER)).fetch(plan).build());
        assertThat(fetched.fetch()).containsSame(plan);
        assertThat(fetched.select().fields()).containsExactly(ID, STATUS);
        assertThat(warnings).isEmpty();
    }

    // ---- AC-FCH-09: withFetch (R-FCH-13)

    @Test
    void ac_fch_09_with_fetch_returns_a_new_definition_and_leaves_the_original_unchanged() {
        var query = invoices().select(SelectSet.of(ID, STATUS)).orderBy(STATUS.asc()).build();
        var plan = FetchPlan.of(SelectSet.of(NUMBER)).child(LINES, LINE);

        var fetching = query.withFetch(plan);

        assertThat(fetching).isNotSameAs(query);
        assertThat(fetching.definition()).isSameAs(fetching);
        assertThat(fetching.select().fields()).containsExactly(NUMBER);
        assertThat(fetching.fetch()).containsSame(plan);
        assertThat(fetching.orderBy()).containsExactly(STATUS.asc());
        assertThat(fetching.modelColumns()).contains(ID);
        assertThat(query.fetch()).isEmpty();
        assertThat(query.select().fields()).containsExactly(ID, STATUS);
    }

    @Test
    void ac_fch_09_an_ordered_by_copy_keeps_the_plan() {
        var plan = FetchPlan.of(SelectSet.of(ID, STATUS)).join(CUSTOMER_JOIN, CUSTOMER);
        var fetching = invoices().select(SelectSet.of(ID)).build().withFetch(plan);

        var sorted = fetching.orderedBy(SortSpec.of(Key.desc("customer.name")));

        assertThat(sorted.fetch()).containsSame(plan);
        assertThat(sorted.select().fields()).isEqualTo(fetching.select().fields());
        assertThat(sorted.orderBy()).containsExactly(INVOICE_CUSTOMER_NAME.desc());
        assertThat(sorted.definition()).isSameAs(fetching);
        // The other way round, too.
        var defined = invoices().fetch(plan).build();
        assertThat(defined.orderedBy(SortSpec.of(Key.asc("status"))).fetch()).containsSame(plan);
    }

    @Test
    void ac_fch_09_with_fetch_checks_and_logs_once_per_query_and_plan() {
        var query = invoices().select(SelectSet.of(ID)).build();
        var plan = FetchPlan.of(SelectSet.of(ID, STATUS));
        List<String> built = new ArrayList<>();

        var first = log(Level.FINE, built, () -> query.withFetch(plan));
        var second = log(Level.FINE, built, () -> query.withFetch(plan));

        assertThat(built).containsExactly("built InvoiceView over InvoiceEntity: select [id, status], primaryKey "
                + "[id], paging offset");
        // The same copy, so the executor's first-run checks, keyed on the definition, do not run again.
        assertThat(second).isSameAs(first);
        assertThat(second.definition()).isSameAs(second);
        assertThat(second.select().fields()).containsExactly(ID, STATUS);
        assertThat(second.fetch()).containsSame(plan);
        // Another plan, or the same plan on another query, is checked anew; a failed check is not remembered.
        log(Level.FINE, built, () -> query.withFetch(FetchPlan.of(SelectSet.of(ID, STATUS))));
        log(Level.FINE, built, () -> invoices().select(SelectSet.of(ID)).build().withFetch(plan));
        assertThat(built).hasSize(4);
        var failing = FetchPlan.of(SelectSet.of(ID)).join(CUSTOMER_JOIN, FetchPlan.of(SelectSet.<CustomerView>of()));
        assertCode(() -> query.withFetch(failing), MqCode.MQ1701, null);
        assertCode(() -> query.withFetch(failing), MqCode.MQ1701, null);
    }

    // ---- support

    private static <M, N> JoinField<M, N> joinField(String name, Class<M> model, TableField<?, ?> table) {
        return new JoinField<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public Class<M> model() {
                return model;
            }

            @Override
            public TableField<?, ?> table() {
                return table;
            }

            @Override
            public Optional<N> get(M parent) {
                return Optional.empty();
            }

            @Override
            public M with(M parent, N nested) {
                return parent;
            }
        };
    }

    /** A value child of {@code InvoiceView} named {@code name}, over the root's element collection {@code tags}. */
    private static ValueChildField<InvoiceView, String> valueField(String name) {
        return new ValueChildField<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public ColumnField<InvoiceView, ?, ?> key() {
                return ID;
            }

            @Override
            public TableField<?, ?> owner() {
                return ROOT;
            }

            @Override
            public String attribute() {
                return "tags";
            }

            @Override
            public Class<String> elementType() {
                return String.class;
            }

            @Override
            public boolean isOrdered() {
                return false;
            }

            @Override
            public boolean ordersByValue() {
                return true;
            }

            @Override
            public InvoiceView with(InvoiceView parent, List<String> values) {
                return parent;
            }
        };
    }

    @Test
    void ac_fch_28_a_value_child_is_a_copy_whose_key_is_selected_and_bounded_in_rows() {
        var base = FetchPlan.of(SelectSet.of(STATUS));
        var plan = base.values(valueField("tags"), q -> q.maxPerParent(3));

        assertThat(base.valueLoads()).isEmpty();
        assertThat(base.isSelectionOnly()).isTrue();
        assertThat(plan.isSelectionOnly()).isFalse();
        assertThat(plan.childLoads()).isEmpty();
        assertThat(plan.valueLoads()).singleElement().satisfies(load -> {
            assertThat(load.field().name()).isEqualTo("tags");
            assertThat(load.maxPerParent()).isEqualTo(3);
            assertThat(load).hasToString("InvoiceView.tags");
        });
        assertThat(plan.values(valueField("labels")).valueLoads()).hasSize(2);
        assertThat(FetchPlan.of(SelectSet.of(STATUS)).values(valueField("tags")).valueLoads().get(0).maxPerParent())
                .isZero();
        // The parent's key is needed though not selected (R-FCH-02).
        assertThat(plan.needed()).containsExactly(ID);
    }

    @Test
    void ac_fch_29_a_value_child_named_twice_or_beside_a_child_of_its_name_throws_mq1703() {
        var withTags = FetchPlan.of(SelectSet.of(ID)).values(valueField("tags"));
        var withLines = FetchPlan.of(SelectSet.of(ID)).child(LINES, LINE);

        assertCode(() -> withTags.values(valueField("tags"), q -> q.maxPerParent(2)), MqCode.MQ1703,
                "MQ1703: InvoiceView.tags: the fetch plan names this child twice; pass one plan for it, with "
                        + "everything it loads");
        assertCode(() -> withLines.values(valueField("lines")), MqCode.MQ1703,
                "MQ1703: InvoiceView.lines: the fetch plan names this child twice; pass one plan for it, with "
                        + "everything it loads");
        assertCode(() -> withTags.child(childField("tags", ID, LINE_INVOICE_ID, LINES::query), LINE),
                MqCode.MQ1703, "MQ1703: InvoiceView.tags: the fetch plan names this child twice; pass one plan for "
                        + "it, with everything it loads");
    }

    @Test
    void ac_fch_29_value_max_per_parent_below_one_throws_mq2001_and_a_grouped_query_mq1704() {
        ValueChildQuery<String> query = ValueChildQuery.empty();

        for (int n : new int[] {0, -1}) {
            assertThatThrownBy(() -> query.maxPerParent(n))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2001))
                    .hasMessage("MQ2001: maxPerParent(" + n + ") must be positive");
        }
        assertThat(query.maxPerParent(1).bound()).isEqualTo(1);
        assertThat(query.bound()).isZero();
        var grouped = FetchPlan.of(SelectSet.of(STATUS, Agg.count(ROOT))).values(valueField("tags"));
        assertCode(() -> invoices().fetch(grouped).groupBy(STATUS).build(), MqCode.MQ1704,
                "MQ1704: InvoiceView.tags: a fetch plan loads this child on a grouped query, whose rows have no "
                        + "single key to match children on; load it from an ungrouped query");
    }

    @Test
    void ac_fch_49_map_query_copies_and_replaces_filters_without_changing_the_original() {
        MapChildQuery<String, String> empty = MapChildQuery.empty(null);
        var filtered = empty.where(f -> f.add((ctx, cb) -> cb.conjunction()));
        var bounded = filtered.maxPerParent(2);
        var replaced = bounded.where(f -> f);
        assertThat(empty.filters()).isEmpty();
        assertThat(empty.bound()).isZero();
        assertThat(filtered.filters()).hasSize(1);
        assertThat(filtered.bound()).isZero();
        assertThat(bounded.filters()).hasSize(1);
        assertThat(bounded.bound()).isEqualTo(2);
        assertThat(replaced.filters()).isEmpty();
        assertThat(replaced.bound()).isEqualTo(2);
    }

    @Test
    void map_loads_with_different_filters_have_distinct_definition_keys() {
        var from = QueryParam.of("from", Long.class);
        var groups = KeyGroups.by(Long.class, key -> key).bind(from, key -> key).assumeInRange();
        var builder = ModelQuery.builder(LINE_ROOT, row -> new LineView())
                .primaryKey(PrimaryKey.of(LINE_ID)).select(SelectSet.of(LINE_ID))
                .where(f -> f.compare(LINE_ID, Op.GTE, Expr.param(from))).keyGroups(groups);
        MapChildField<InvoiceView, String, LineView> field = new MapChildField<>() {
            @Override
            public String name() {
                return "linesMap";
            }

            @Override
            public ColumnField<InvoiceView, ?, ?> key() {
                return ID;
            }

            @Override
            public TableField<?, ?> owner() {
                return ROOT;
            }

            @Override
            public String attribute() {
                return "linesMap";
            }

            @Override
            public Class<String> keyType() {
                return String.class;
            }

            @Override
            public Class<LineView> valueType() {
                return LineView.class;
            }

            @Override
            public boolean isElementModel() {
                return true;
            }

            @Override
            public ModelQuery.Builder<?, ?, LineView> elementQuery() {
                return builder;
            }

            @Override
            public InvoiceView with(InvoiceView parent, Map<String, LineView> entries) {
                return parent;
            }
        };
        var first = FetchPlan.of(SelectSet.of(ID)).map(field, q -> q.where(f -> f.eq(LINE_ID, 1L)));
        var second = FetchPlan.of(SelectSet.of(ID)).map(field, q -> q.where(f -> f.eq(LINE_ID, 2L)));

        assertThat(first.mapLoads().get(0).elementQuery().definitionKey())
                .isNotSameAs(second.mapLoads().get(0).elementQuery().definitionKey())
                .isNotSameAs(builder.build().definitionKey());
        assertThat(builder.build().keyGroups()).containsSame(groups);
        assertThat(first.mapLoads().get(0).elementQuery().keyGroups()).isEmpty();
    }

    @Test
    void ac_fch_45_a_map_child_is_a_copy_whose_key_is_selected_and_bounded_in_rows() {
        var base = FetchPlan.of(SelectSet.of(STATUS));
        var plan = base.map(mapField("tagsMap"), q -> q.maxPerParent(3));

        assertThat(base.mapLoads()).isEmpty();
        assertThat(base.isSelectionOnly()).isTrue();
        assertThat(plan.isSelectionOnly()).isFalse();
        assertThat(plan.childLoads()).isEmpty();
        assertThat(plan.valueLoads()).isEmpty();
        assertThat(plan.mapLoads()).singleElement().satisfies(load -> {
            assertThat(load.field().name()).isEqualTo("tagsMap");
            assertThat(load.maxPerParent()).isEqualTo(3);
            assertThat(load).hasToString("InvoiceView.tagsMap");
        });
        assertThat(plan.map(mapField("labelsMap")).mapLoads()).hasSize(2);
        assertThat(FetchPlan.of(SelectSet.of(STATUS)).map(mapField("tagsMap")).mapLoads().get(0).maxPerParent())
                .isZero();
        // The parent's key is needed though not selected (R-FCH-02).
        assertThat(plan.needed()).containsExactly(ID);
    }

    @Test
    void ac_fch_45_a_map_field_whose_element_model_flag_and_query_disagree_throws_mq1713() {
        var plan = FetchPlan.of(SelectSet.of(ID));

        assertCode(() -> plan.map(mapField("tagsMap", true)), MqCode.MQ1713,
                "MQ1713: map child tagsMap: isElementModel() is true but elementQuery() is null; a field overrides "
                        + "both or neither (D-261)");
    }

    @Test
    void ac_fch_45_a_map_child_named_twice_or_beside_a_child_or_value_throws_mq1703() {
        var withTagsMap = FetchPlan.of(SelectSet.of(ID)).map(mapField("tagsMap"));
        var withLines = FetchPlan.of(SelectSet.of(ID)).child(LINES, LINE);
        var withTagsValue = FetchPlan.of(SelectSet.of(ID)).values(valueField("tags"));

        assertCode(() -> withTagsMap.map(mapField("tagsMap"), q -> q.maxPerParent(2)), MqCode.MQ1703,
                "MQ1703: InvoiceView.tagsMap: the fetch plan names this child twice; pass one plan for it, with "
                        + "everything it loads");
        assertCode(() -> withLines.map(mapField("lines")), MqCode.MQ1703,
                "MQ1703: InvoiceView.lines: the fetch plan names this child twice; pass one plan for it, with "
                        + "everything it loads");
        assertCode(() -> withTagsValue.map(mapField("tags")), MqCode.MQ1703,
                "MQ1703: InvoiceView.tags: the fetch plan names this child twice; pass one plan for it, with "
                        + "everything it loads");
        assertCode(() -> withTagsMap.child(childField("tagsMap", ID, LINE_INVOICE_ID, LINES::query), LINE),
                MqCode.MQ1703, "MQ1703: InvoiceView.tagsMap: the fetch plan names this child twice; pass one plan for "
                        + "it, with everything it loads");
        assertCode(() -> withTagsMap.values(valueField("tagsMap")), MqCode.MQ1703,
                "MQ1703: InvoiceView.tagsMap: the fetch plan names this child twice; pass one plan for "
                        + "it, with everything it loads");
    }

    @Test
    void ac_fch_45_grouped_query_with_map_throws_mq1704_and_max_per_parent_below_one_throws_mq2001() {
        var grouped = FetchPlan.of(SelectSet.of(STATUS, Agg.count(ROOT))).map(mapField("tagsMap"));
        assertCode(() -> invoices().fetch(grouped).groupBy(STATUS).build(), MqCode.MQ1704,
                "MQ1704: InvoiceView.tagsMap: a fetch plan loads this child on a grouped query, whose rows have no "
                        + "single key to match children on; load it from an ungrouped query");

        for (int n : new int[] {0, -1}) {
            assertThatThrownBy(() -> FetchPlan.of(SelectSet.of(ID)).map(mapField("tagsMap"), v -> v.maxPerParent(n)))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2001))
                    .hasMessage("MQ2001: maxPerParent(" + n + ") must be positive");
        }
    }

    private static MapChildField<InvoiceView, String, String> mapField(String name) {
        return mapField(name, false);
    }

    /** A map field with the given {@code isElementModel()}, and no {@code elementQuery()} either way. */
    private static MapChildField<InvoiceView, String, String> mapField(String name, boolean elementModel) {
        return new MapChildField<>() {
            @Override
            public boolean isElementModel() {
                return elementModel;
            }

            @Override
            public String name() {
                return name;
            }

            @Override
            public ColumnField<InvoiceView, ?, ?> key() {
                return ID;
            }

            @Override
            public TableField<?, ?> owner() {
                return ROOT;
            }

            @Override
            public String attribute() {
                return "tagsMap";
            }

            @Override
            public Class<String> keyType() {
                return String.class;
            }

            @Override
            public Class<String> valueType() {
                return String.class;
            }

            @Override
            public InvoiceView with(InvoiceView parent, Map<String, String> entries) {
                return parent;
            }
        };
    }

    private static <M, C> ChildField<M, C> childField(String name, ColumnField<M, ?, ?> key,
            ColumnField<C, ?, ?> foreignKey, Supplier<ModelQuery.Builder<?, ?, C>> query) {
        return childField(name, key, foreignKey, null, query);
    }

    private static <M, C> ChildField<M, C> childField(String name, ColumnField<M, ?, ?> key,
            ColumnField<C, ?, ?> foreignKey, TableField<?, ?> through, Supplier<ModelQuery.Builder<?, ?, C>> query) {
        return new ChildField<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public ColumnField<M, ?, ?> key() {
                return key;
            }

            @Override
            public Optional<ColumnField<C, ?, ?>> foreignKey() {
                return Optional.ofNullable(foreignKey);
            }

            @Override
            public Optional<TableField<?, ?>> through() {
                return Optional.ofNullable(through);
            }

            @Override
            public boolean isToMany() {
                return true;
            }

            @Override
            public ModelQuery.Builder<?, ?, C> query() {
                return query.get();
            }

            @Override
            public M with(M parent, List<C> children) {
                return parent;
            }
        };
    }

    private static void assertCode(ThrowingCallable call, MqCode code, String message) {
        var thrown = assertThatThrownBy(call).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(code));
        if (message != null) {
            thrown.hasMessage(message);
        }
    }

    /** Runs {@code work}, adding to {@code into} the formatted messages {@code ModelQuery} logs at {@code level}. */
    private static <T> T log(Level level, List<String> into, Supplier<T> work) {
        Logger logger = Logger.getLogger(ModelQuery.class.getName());
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel() == level) {
                    into.add(MessageFormat.format(r.getMessage(),
                            r.getParameters() == null ? new Object[0] : r.getParameters()));
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Level before = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        try {
            return work.get();
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(before);
        }
    }
}
