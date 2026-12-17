package com.rey.modelquery.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.audit.test.QAuditLineView;
import com.rey.modelquery.audit.test.QAuditOrderView;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.SelectSet;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

class AcIns30Test extends AuditTestBase {
    @Test
    void ac_ins_30_or_empty_skips_unselected_reads_but_direct_reads_still_fail() {
        try (EntityManager em = sessions.createEntityManager()) {
            var query = QAuditOrderView.query().select(SelectSet.of(QAuditOrderView.ID))
                    .where(f -> f.eq(QAuditOrderView.ID, 1L)).build();
            var order = orderExecutor(em).one(query).orElseThrow();
            var selected = order.selected();
            assertThat(selected.orEmpty(QAuditOrderView.LINES, order::lines)).isEmpty();
            assertThat(selected.orEmpty(QAuditOrderView.CUSTOMER_JOIN, order::customer)).isEmpty();
            assertThat(selected.orEmpty(QAuditOrderView.TOTAL, order::total)).isEmpty();

            var tag = AuditObserver.tagOf(order);
            assertThat(tag.unselectedReads()).isEmpty();
            assertThat(tag.wasRead("lines")).isFalse();
            assertThat(tag.wasRead("customer")).isFalse();
            assertThat(tag.wasRead("total")).isFalse();
            assertThatThrownBy(order::lines).isInstanceOf(UnselectedColumnRead.class);
            assertThatThrownBy(order::customer).isInstanceOf(UnselectedColumnRead.class);
            assertThatThrownBy(order::total).isInstanceOf(UnselectedColumnRead.class);
            assertThat(tag.unselectedReads()).extracting(Tag.ReadEvent::property)
                    .containsExactly("lines", "customer", "total");
        }
    }

    @Test
    void ac_ins_30_or_empty_records_reads_of_loaded_and_selected_values() {
        try (EntityManager em = sessions.createEntityManager()) {
            var plan = FetchPlan.of(QAuditOrderView.ALL.with(QAuditOrderView.CUSTOMER))
                    .child(QAuditOrderView.LINES, FetchPlan.of(QAuditLineView.ALL));
            var query = QAuditOrderView.query().where(f -> f.eq(QAuditOrderView.ID, 1L)).fetch(plan).build();
            var order = orderExecutor(em).one(query).orElseThrow();
            var selected = order.selected();
            assertThat(selected.orEmpty(QAuditOrderView.LINES, order::lines)).hasSize(2);
            assertThat(selected.orEmpty(QAuditOrderView.CUSTOMER_JOIN, order::customer).orElseThrow().name())
                    .isEqualTo("Alice");
            assertThat(selected.orEmpty(QAuditOrderView.TOTAL, order::total)).contains(100L);

            var tag = AuditObserver.tagOf(order);
            assertThat(tag.wasRead("lines")).isTrue();
            assertThat(tag.wasRead("customer")).isTrue();
            assertThat(tag.wasRead("total")).isTrue();
        }
    }
}
