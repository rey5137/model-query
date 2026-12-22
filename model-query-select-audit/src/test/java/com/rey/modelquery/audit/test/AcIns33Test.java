package com.rey.modelquery.audit.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.audit.AuditTestBase;
import com.rey.modelquery.audit.UnselectedColumnRead;
import com.rey.modelquery.core.SelectSet;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

/** AC-INS-33: A model or join reflection can't reach through a public getter is still audited. */
class AcIns33Test extends AuditTestBase {

    @Test
    void ac_ins_33_a_package_private_record_is_audited_through_its_join() {
        try (EntityManager em = sessions.createEntityManager()) {
            var query = QPkgOrderRecord.query()
                    .select(SelectSet.of(QPkgOrderRecord.ID, QPkgOrderRecord.CUSTOMER_ID))
                    .where(f -> f.eq(QPkgOrderRecord.ID, 1L)).build();
            var model = orderExecutor(em).one(query).orElseThrow();
            var customer = model.customer().orElseThrow();
            assertThatThrownBy(() -> customer.name()).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("PkgCustomerRecord.name was not selected");
        }
    }

    @Test
    void ac_ins_33_a_package_private_class_model_is_audited_through_its_join() {
        try (EntityManager em = sessions.createEntityManager()) {
            var query = QPkgOrderBean.query()
                    .select(SelectSet.of(QPkgOrderBean.ID, QPkgOrderBean.CUSTOMER_ID))
                    .where(f -> f.eq(QPkgOrderBean.ID, 1L)).build();
            var model = orderExecutor(em).one(query).orElseThrow();
            var customer = model.getCustomer().orElseThrow();
            assertThatThrownBy(() -> customer.name()).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("PkgCustomerRecord.name was not selected");
        }
    }

    @Test
    void ac_ins_33_a_join_with_no_getter_is_tagged_through_its_field() {
        try (EntityManager em = sessions.createEntityManager()) {
            var query = QPkgOrderPlainBean.query()
                    .select(SelectSet.of(QPkgOrderPlainBean.ID, QPkgOrderPlainBean.CUSTOMER_ID))
                    .where(f -> f.eq(QPkgOrderPlainBean.ID, 1L)).build();
            var model = orderExecutor(em).one(query).orElseThrow();
            var customer = model.getCustomer().orElseThrow();
            assertThatThrownBy(() -> customer.name()).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("PkgCustomerRecord.name was not selected");
        }
    }

    @Test
    void ac_ins_33_an_unselected_join_and_child_with_no_getter_fail_when_read() {
        try (EntityManager em = sessions.createEntityManager()) {
            var query = QPkgOrderPlainBean.query().select(SelectSet.of(QPkgOrderPlainBean.ID))
                    .where(f -> f.eq(QPkgOrderPlainBean.ID, 1L)).build();
            var model = orderExecutor(em).one(query).orElseThrow();
            assertThatThrownBy(() -> model.getCustomer()).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("PkgOrderPlainBean.customer was not selected");
            assertThatThrownBy(() -> model.lineCount()).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("PkgOrderPlainBean.lines was not selected");
        }
    }
}
