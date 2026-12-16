package com.rey.modelquery.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.audit.test.AuditChildCustomerView;
import com.rey.modelquery.audit.test.AuditCorrelatedOrderView;
import com.rey.modelquery.audit.test.AuditCustomerView;
import com.rey.modelquery.audit.test.AuditLineView;
import com.rey.modelquery.audit.test.AuditLabelledOrderView;
import com.rey.modelquery.audit.test.AuditOrderEntity;
import com.rey.modelquery.audit.test.AuditOrderView;
import com.rey.modelquery.audit.test.AuditTaggedOrderView;
import com.rey.modelquery.audit.test.ProjectionAuditCustomerView;
import com.rey.modelquery.audit.test.QAuditChildCustomerView;
import com.rey.modelquery.audit.test.QAuditCorrelatedOrderView;
import com.rey.modelquery.audit.test.QAuditJoinedCustomerOrderView;
import com.rey.modelquery.audit.test.QAuditLabelledOrderView;
import com.rey.modelquery.audit.test.QAuditLineView;
import com.rey.modelquery.audit.test.QAuditOrderView;
import com.rey.modelquery.audit.test.QAuditTaggedOrderView;
import com.rey.modelquery.core.ChildProperty;
import com.rey.modelquery.core.ChildQuery;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import jakarta.persistence.EntityManager;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * AC-INS-20: A {@code @Join} is selected by its presence key, an empty {@code Optional} tags nothing;
 * a {@code @Child} loaded by the plan is tagged from the child query's rows and reported as {@code child}; a value
 * child loaded by {@code FetchPlan#values} is selected.
 */
class AcIns20Test extends AuditTestBase {

    @Test
    void ac_ins_20_deep_join_uses_parent_paths_for_a_cross_package_bound_q() {
        try (EntityManager em = sessions.createEntityManager()) {
            var query = QAuditOrderView.query().select(QAuditOrderView.ALL.with(QAuditOrderView.CUSTOMER)
                    .with(QAuditOrderView.fields().set("customer.colleague").orElseThrow()))
                    .where(f -> f.eq(QAuditOrderView.ID, 1L)).build();
            var order = orderExecutor(em).one(query).orElseThrow();
            var customer = order.customer().orElseThrow();
            var colleague = customer.colleague().orElseThrow();
            assertThat(AuditObserver.tagOf(customer).isSelected("colleague")).isTrue();
            assertThat(AuditObserver.tagOf(colleague).isSelected("id")).isTrue();
            assertThat(AuditObserver.tagOf(colleague).isSelected("name")).isTrue();
        }
    }

    @Test
    void ac_ins_20_join_presence_uses_parent_paths_with_configured_q_prefix() {
        try (EntityManager em = sessions.createEntityManager()) {
            ModelQueryExecutor<AuditOrderEntity> executor = orderExecutor(em);
            ModelQuery<AuditOrderEntity, Long, AuditOrderView> query = QAuditOrderView.query()
                    .select(QAuditOrderView.ALL.with(QAuditOrderView.CUSTOMER))
                    .where(f -> f.eq(QAuditOrderView.ID, 1L))
                    .build();

            AuditOrderView order = executor.one(query).orElseThrow();
            Tag orderTag = AuditObserver.tagOf(order);
            assertThat(orderTag).isNotNull();
            assertThat(orderTag.isSelected("customer")).isTrue();

            assertThat(order.customer()).isPresent();
            AuditCustomerView customer = order.customer().get();
            Tag customerTag = AuditObserver.tagOf(customer);
            assertThat(customerTag).isNotNull();
            assertThat(customerTag.callSite()).isEqualTo(orderTag.callSite());
            assertThat(customerTag.isSelected("id")).isTrue();
            assertThat(customerTag.isSelected("name")).isTrue();
        }
    }

    @Test
    void ac_ins_20_empty_optional_tags_nothing() {
        try (EntityManager em = sessions.createEntityManager()) {
            ModelQueryExecutor<AuditOrderEntity> executor = orderExecutor(em);
            ModelQuery<AuditOrderEntity, Long, AuditOrderView> query = QAuditOrderView.query()
                    .select(QAuditOrderView.ALL.with(QAuditOrderView.CUSTOMER))
                    .where(f -> f.eq(QAuditOrderView.ID, 3L))
                    .build();

            AuditOrderView order = executor.one(query).orElseThrow();
            Tag orderTag = AuditObserver.tagOf(order);
            assertThat(orderTag).isNotNull();
            assertThat(order.customer()).isEmpty();
        }
    }

    @Test
    void ac_ins_20_child_loaded_by_plan_is_tagged_from_child_query_rows_and_reported_as_child() {
        try (EntityManager em = sessions.createEntityManager()) {
            ModelQueryExecutor<AuditOrderEntity> executor = orderExecutor(em);
            FetchPlan<AuditOrderView> plan = FetchPlan.of(QAuditOrderView.ALL)
                    .child(QAuditOrderView.LINES, FetchPlan.of(QAuditLineView.ALL));

            ModelQuery<AuditOrderEntity, Long, AuditOrderView> query = QAuditOrderView.query()
                    .where(f -> f.eq(QAuditOrderView.ID, 1L))
                    .fetch(plan)
                    .build();

            AuditOrderView order = executor.one(query).orElseThrow();
            Tag orderTag = AuditObserver.tagOf(order);
            assertThat(orderTag).isNotNull();
            agrees(orderTag, order.selected(), QAuditOrderView.LINES);
            assertThat(orderTag.isSelected("lines")).isTrue();

            List<AuditLineView> lines = order.lines();
            assertThat(lines).hasSize(2);
            for (AuditLineView line : lines) {
                Tag lineTag = AuditObserver.tagOf(line);
                assertThat(lineTag).isNotNull();
                assertThat(lineTag.callSite()).isEqualTo(orderTag.callSite());
                assertThat(lineTag.method()).contains("child lines");
                assertThat(lineTag.isSelected("sku")).isTrue();
            }
        }
    }

    @Test
    void ac_ins_20_unloaded_child_is_unselected() {
        try (EntityManager em = sessions.createEntityManager()) {
            ModelQueryExecutor<AuditOrderEntity> executor = orderExecutor(em);
            ModelQuery<AuditOrderEntity, Long, AuditOrderView> query = QAuditOrderView.query()
                    .select(QAuditOrderView.ALL.with(QAuditOrderView.CUSTOMER))
                    .where(f -> f.eq(QAuditOrderView.ID, 1L))
                    .build();

            AuditOrderView order = executor.one(query).orElseThrow();
            Tag orderTag = AuditObserver.tagOf(order);
            assertThat(orderTag).isNotNull();
            agrees(orderTag, order.selected(), QAuditOrderView.LINES);
            assertThat(orderTag.isSelected("lines")).isFalse();
        }
    }

    @Test
    void ac_ins_20_correlated_child_loaded_by_plan_is_selected_and_unloaded_is_unselected() {
        // The field index leaves a correlated child out; the audit finds it as a keyed child's (R-FCH-25).
        try (EntityManager em = sessions.createEntityManager()) {
            ModelQueryExecutor<AuditOrderEntity> executor = orderExecutor(em);
            var plan = FetchPlan.of(QAuditCorrelatedOrderView.ALL).child(QAuditCorrelatedOrderView.LINES,
                    FetchPlan.of(QAuditLineView.ALL), (f, outer) -> f.compare(QAuditLineView.ORDER_ID, Op.EQ,
                            outer.column(QAuditCorrelatedOrderView.ID)), ChildQuery::unbounded);
            AuditCorrelatedOrderView loaded = executor.one(QAuditCorrelatedOrderView.query()
                    .where(f -> f.eq(QAuditCorrelatedOrderView.ID, 1L)).fetch(plan).build()).orElseThrow();

            agrees(AuditObserver.tagOf(loaded), loaded.selected(), QAuditCorrelatedOrderView.LINES);
            assertThat(AuditObserver.tagOf(loaded).isSelected("lines")).isTrue();
            assertThat(loaded.lines()).hasSize(2);
            assertThat(AuditObserver.tagOf(loaded).unselectedReads()).isEmpty();

            AuditCorrelatedOrderView unloaded = executor.one(QAuditCorrelatedOrderView.query()
                    .select(QAuditCorrelatedOrderView.ALL).where(f -> f.eq(QAuditCorrelatedOrderView.ID, 1L))
                    .build()).orElseThrow();

            agrees(AuditObserver.tagOf(unloaded), unloaded.selected(), QAuditCorrelatedOrderView.LINES);
            assertThat(AuditObserver.tagOf(unloaded).isSelected("lines")).isFalse();
            assertThatThrownBy(unloaded::lines).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("AuditCorrelatedOrderView.lines was not selected")
                    .hasMessageContaining("load lines in the fetch plan")
                    .hasMessageContaining("selected().loaded(...)");
            assertThat(AuditObserver.tagOf(unloaded).unselectedReads()).hasSize(1);
        }
    }

    @Test
    void ac_ins_20_children_of_a_joined_model_are_selected_when_its_join_plan_loads_them() {
        // A @Join model's children are in its own generated class, not the root's field index (R-FCH-25).
        try (EntityManager em = sessions.createEntityManager()) {
            ModelQueryExecutor<AuditOrderEntity> executor = orderExecutor(em);
            var customerPlan = FetchPlan.of(QAuditChildCustomerView.ALL)
                    .child(QAuditChildCustomerView.LINES, FetchPlan.of(QAuditLineView.ALL))
                    .child(QAuditChildCustomerView.RECENT, FetchPlan.of(QAuditLineView.ALL), (f, outer) -> f.compare(
                            QAuditLineView.ORDER_ID, Op.EQ, outer.column(QAuditChildCustomerView.ID)),
                            ChildQuery::unbounded);
            AuditChildCustomerView customer = executor.one(QAuditJoinedCustomerOrderView.query()
                    .where(f -> f.eq(QAuditJoinedCustomerOrderView.ID, 1L))
                    .fetch(FetchPlan.of(QAuditJoinedCustomerOrderView.ALL)
                            .join(QAuditJoinedCustomerOrderView.CUSTOMER_JOIN, customerPlan))
                    .build()).orElseThrow().customer().orElseThrow();

            Tag tag = AuditObserver.tagOf(customer);
            agrees(tag, customer.selected(), QAuditChildCustomerView.RECENT);
            assertThat(tag.isSelected("recent")).isTrue();
            agrees(tag, customer.selected(), QAuditChildCustomerView.LINES);
            assertThat(tag.isSelected("lines")).isTrue();
            assertThat(customer.recent()).hasSize(2);
            assertThat(customer.lines()).hasSize(2);
            assertThat(tag.unselectedReads()).isEmpty();
            assertThat(tag.inheritedReads()).isEmpty();
        }
    }

    @Test
    void ac_ins_20_unloaded_children_of_a_joined_model_are_refused() {
        try (EntityManager em = sessions.createEntityManager()) {
            AuditChildCustomerView customer = orderExecutor(em).one(QAuditJoinedCustomerOrderView.query()
                    .where(f -> f.eq(QAuditJoinedCustomerOrderView.ID, 1L))
                    .fetch(FetchPlan.of(QAuditJoinedCustomerOrderView.ALL).join(
                            QAuditJoinedCustomerOrderView.CUSTOMER_JOIN, FetchPlan.of(QAuditChildCustomerView.ALL)))
                    .build()).orElseThrow().customer().orElseThrow();

            Tag tag = AuditObserver.tagOf(customer);
            agrees(tag, customer.selected(), QAuditChildCustomerView.RECENT);
            assertThat(tag.isSelected("recent")).isFalse();
            agrees(tag, customer.selected(), QAuditChildCustomerView.LINES);
            assertThat(tag.isSelected("lines")).isFalse();
            agrees(tag, customer.selected(), QAuditChildCustomerView.TAGS);
            agrees(tag, customer.selected(), QAuditChildCustomerView.LABELS);
            assertThatThrownBy(customer::tags).isInstanceOf(UnselectedColumnRead.class);
            assertThatThrownBy(customer::labels).isInstanceOf(UnselectedColumnRead.class);
            assertThatThrownBy(customer::recent).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("AuditChildCustomerView.recent was not selected");
            assertThatThrownBy(customer::lines).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("AuditChildCustomerView.lines was not selected");
            assertThat(tag.unselectedReads()).hasSize(4);
            assertThat(tag.inheritedReads()).isEmpty();
        }
    }

    @Test
    void ac_ins_20_value_child_loaded_by_plan_is_selected_and_unloaded_is_unselected() {
        try (EntityManager em = sessions.createEntityManager()) {
            ModelQueryExecutor<AuditOrderEntity> executor = orderExecutor(em);
            FetchPlan<AuditTaggedOrderView> plan = FetchPlan.of(QAuditTaggedOrderView.ALL)
                    .values(QAuditTaggedOrderView.TAGS);
            AuditTaggedOrderView loaded = executor.one(QAuditTaggedOrderView.query()
                    .where(f -> f.eq(QAuditTaggedOrderView.ID, 1L)).fetch(plan).build()).orElseThrow();

            agrees(AuditObserver.tagOf(loaded), loaded.selected(), QAuditTaggedOrderView.TAGS);
            assertThat(AuditObserver.tagOf(loaded).isSelected("tags")).isTrue();
            assertThat(loaded.tags()).containsExactlyInAnyOrder("rush", "gift");
            assertThat(AuditObserver.tagOf(loaded).unselectedReads()).isEmpty();

            AuditTaggedOrderView unloaded = executor.one(QAuditTaggedOrderView.query()
                    .select(QAuditTaggedOrderView.ALL).where(f -> f.eq(QAuditTaggedOrderView.ID, 1L)).build())
                    .orElseThrow();

            agrees(AuditObserver.tagOf(unloaded), unloaded.selected(), QAuditTaggedOrderView.TAGS);
            assertThat(AuditObserver.tagOf(unloaded).isSelected("tags")).isFalse();
            assertThatThrownBy(unloaded::tags).isInstanceOf(UnselectedColumnRead.class);
            assertThat(AuditObserver.tagOf(unloaded).unselectedReads()).hasSize(1);
        }
    }

    @Test
    void ac_ins_20_map_child_loaded_by_plan_is_selected_and_unloaded_is_unselected() {
        try (EntityManager em = sessions.createEntityManager()) {
            ModelQueryExecutor<AuditOrderEntity> executor = orderExecutor(em);
            FetchPlan<AuditLabelledOrderView> plan = FetchPlan.of(QAuditLabelledOrderView.ALL)
                    .map(QAuditLabelledOrderView.LABELS);
            AuditLabelledOrderView loaded = executor.one(QAuditLabelledOrderView.query()
                    .where(f -> f.eq(QAuditLabelledOrderView.ID, 1L)).fetch(plan).build()).orElseThrow();

            agrees(AuditObserver.tagOf(loaded), loaded.selected(), QAuditLabelledOrderView.LABELS);
            assertThat(AuditObserver.tagOf(loaded).isSelected("labels")).isTrue();
            assertThat(loaded.labels()).containsEntry("tier", "gold");
            assertThat(AuditObserver.tagOf(loaded).unselectedReads()).isEmpty();

            AuditLabelledOrderView unloaded = executor.one(QAuditLabelledOrderView.query()
                    .select(QAuditLabelledOrderView.ALL).where(f -> f.eq(QAuditLabelledOrderView.ID, 1L)).build())
                    .orElseThrow();

            agrees(AuditObserver.tagOf(unloaded), unloaded.selected(), QAuditLabelledOrderView.LABELS);
            assertThat(AuditObserver.tagOf(unloaded).isSelected("labels")).isFalse();
            assertThatThrownBy(unloaded::labels).isInstanceOf(UnselectedColumnRead.class);
            assertThat(AuditObserver.tagOf(unloaded).unselectedReads()).hasSize(1);
        }
    }

    private static <M> void agrees(Tag tag, SelectSet<M> selected, ChildProperty<M> child) {
        assertThat(selected.loaded(child)).isEqualTo(tag.isSelected(child.name()));
        assertThat(tag.wasRead(child.name())).isFalse();
        assertThat(tag.wasRead("selected")).isFalse();
        assertThat(tag.unselectedReads()).isEmpty();
    }

    @Test
    void ac_ins_28_all_four_children_of_a_joined_model_are_loaded_even_without_rows() {
        try (EntityManager em = sessions.createEntityManager()) {
            var plan = FetchPlan.of(SelectSet.of(QAuditChildCustomerView.ID))
                    .child(QAuditChildCustomerView.LINES, FetchPlan.of(QAuditLineView.ALL),
                            q -> q.where(f -> f.eq(QAuditLineView.ORDER_ID, 0L)))
                    .child(QAuditChildCustomerView.RECENT, FetchPlan.of(QAuditLineView.ALL), (f, outer) -> f.compare(
                            QAuditLineView.ORDER_ID, Op.LT, outer.column(QAuditChildCustomerView.ID)),
                            ChildQuery::unbounded)
                    .values(QAuditChildCustomerView.TAGS).map(QAuditChildCustomerView.LABELS);
            var customer = orderExecutor(em).one(QAuditJoinedCustomerOrderView.query()
                    .where(f -> f.eq(QAuditJoinedCustomerOrderView.ID, 1L))
                    .fetch(FetchPlan.of(QAuditJoinedCustomerOrderView.ALL)
                            .join(QAuditJoinedCustomerOrderView.CUSTOMER_JOIN, plan))
                    .build()).orElseThrow().customer().orElseThrow();

            var tag = AuditObserver.tagOf(customer);
            agrees(tag, customer.selected(), QAuditChildCustomerView.LINES);
            agrees(tag, customer.selected(), QAuditChildCustomerView.RECENT);
            assertThat(customer.selected().loaded(QAuditChildCustomerView.LINES)).isTrue();
            assertThat(customer.selected().loaded(QAuditChildCustomerView.RECENT)).isTrue();
            assertThat(customer.lines()).isEmpty();
            assertThat(customer.recent()).isEmpty();
            agrees(tag, customer.selected(), QAuditChildCustomerView.TAGS);
            agrees(tag, customer.selected(), QAuditChildCustomerView.LABELS);
            assertThat(customer.selected().loaded(QAuditChildCustomerView.TAGS)).isTrue();
            assertThat(customer.selected().loaded(QAuditChildCustomerView.LABELS)).isTrue();
            assertThat(customer.tags()).isEmpty();
            assertThat(customer.labels()).isEmpty();
            assertThat(tag.wasRead("tags")).isTrue();
            assertThat(tag.wasRead("labels")).isTrue();
            assertThat(tag.unselectedReads()).isEmpty();
        }
    }

    @Test
    void ac_ins_20_join_without_presence_key_is_unselected() {
        try (EntityManager em = sessions.createEntityManager()) {
            ModelQueryExecutor<AuditOrderEntity> executor = orderExecutor(em);
            // Select only id and total (leaving out customer's columns)
            ModelQuery<AuditOrderEntity, Long, AuditOrderView> query = QAuditOrderView.query()
                    .select(SelectSet.of(QAuditOrderView.ID, QAuditOrderView.TOTAL))
                    .where(f -> f.eq(QAuditOrderView.ID, 1L))
                    .build();

            AuditOrderView order = executor.one(query).orElseThrow();
            Tag orderTag = AuditObserver.tagOf(order);
            assertThat(orderTag).isNotNull();
            assertThat(orderTag.isSelected("customer")).isFalse();
        }
    }
}
