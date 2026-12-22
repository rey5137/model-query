package com.rey.modelquery.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rey.modelquery.audit.test.AuditDisplayRecord;
import com.rey.modelquery.audit.test.AuditDisplayView;
import com.rey.modelquery.audit.test.AuditOpenView;
import com.rey.modelquery.audit.test.QAuditDisplayRecord;
import com.rey.modelquery.audit.test.QAuditDisplayView;
import com.rey.modelquery.audit.test.QAuditOpenView;
import com.rey.modelquery.core.SelectSet;
import jakarta.persistence.EntityManager;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** AC-INS-32: A field read inside a model's accessor counts as a read of that field's property. */
class AcIns32Test extends AuditTestBase {

    private static AuditDisplayView load(EntityManager em, boolean all) {
        var query = QAuditDisplayView.query()
                .select(all ? QAuditDisplayView.ALL : SelectSet.of(QAuditDisplayView.ID))
                .where(f -> f.eq(QAuditDisplayView.ID, 1L)).build();
        return orderExecutor(em).one(query).orElseThrow();
    }

    @Test
    void ac_ins_32_a_computed_getter_over_an_unselected_column_throws_at_the_test_line() {
        try (EntityManager em = sessions.createEntityManager()) {
            AuditDisplayView model = load(em, false);
            int line = new Throwable().getStackTrace()[0].getLineNumber() + 1;
            assertThatThrownBy(() -> { model.getDisplay(); }).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("AuditDisplayView.notes was not selected")
                    .hasMessageContaining("AcIns32Test.java:" + line + ")");
            line = new Throwable().getStackTrace()[0].getLineNumber() + 1;
            assertThatThrownBy(() -> { model.isFlagged(); }).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("AuditDisplayView.total was not selected")
                    .hasMessageContaining("AcIns32Test.java:" + line + ")");
        }
    }

    @Test
    void ac_ins_32_selected_reads_through_computed_getters_leave_no_unread_line(@TempDir Path dir) throws Exception {
        ReadEvents.clear();
        try (EntityManager em = sessions.createEntityManager()) {
            AuditDisplayView model = load(em, true);
            model.getId();
            assertThat(model.getDisplay()).isEqualTo("First order 100");
            assertThat(model.isFlagged()).isTrue();
        }
        assertThat(AuditProbe.mergedReport(dir)).doesNotContain("UNREAD");
    }

    @Test
    void ac_ins_32_each_read_is_counted_once() {
        String previous = System.getProperty("modelquery.selectAudit.failOn");
        System.setProperty("modelquery.selectAudit.failOn", "none");
        try (EntityManager em = sessions.createEntityManager()) {
            ReadEvents.clear();
            AuditDisplayView model = load(em, false);
            model.getNotes();
            assertThat(ReadEvents.snapshot().values()).containsExactly(1L);
            ReadEvents.clear();
            model.getDisplay();
            assertThat(ReadEvents.snapshot()).hasSize(2).containsValue(1L).doesNotContainValue(2L);

            ReadEvents.clear();
            AuditDisplayView selected = load(em, true);
            long captures = ReadSite.CAPTURES.sum();
            selected.getNotes();
            assertThat(AuditObserver.tagOf(selected).wasRead("notes")).isTrue();
            assertThat(AuditObserver.tagOf(selected).wasRead("total")).isFalse();
            assertThat(ReadSite.CAPTURES.sum()).isEqualTo(captures);
            assertThat(ReadEvents.snapshot()).isEmpty();
        } finally {
            if (previous == null) {
                System.clearProperty("modelquery.selectAudit.failOn");
            } else {
                System.setProperty("modelquery.selectAudit.failOn", previous);
            }
        }
    }

    @Test
    void ac_ins_32_jackson_over_a_computed_getter_warns_and_does_not_fail() throws Exception {
        var records = new ArrayList<LogRecord>();
        Logger logger = Logger.getLogger(ReadAccess.class.getName());
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        logger.addHandler(handler);
        try (EntityManager em = sessions.createEntityManager()) {
            new ObjectMapper().writeValueAsString(load(em, false));
        } finally {
            logger.removeHandler(handler);
        }
        assertThat(records).extracting(LogRecord::getMessage)
                .anyMatch(message -> message.startsWith("AuditDisplayView.total was not selected"));
    }

    @Test
    void ac_ins_32_object_methods_calling_a_computed_getter_do_not_count() {
        try (EntityManager em = sessions.createEntityManager()) {
            AuditDisplayView model = load(em, false);
            AuditDisplayView other = load(em, false);
            assertThat(model).isEqualTo(other).hasSameHashCodeAs(other);
            assertThat(model.toString()).isEqualTo("null null");
            Tag tag = AuditObserver.tagOf(model);
            assertThat(List.of("notes", "total")).noneMatch(tag::wasRead);
            assertThat(tag.unselectedReads()).isEmpty();
        }
    }

    @Test
    void ac_ins_32_a_record_accessor_reading_another_component_is_seen() {
        try (EntityManager em = sessions.createEntityManager()) {
            var query = QAuditDisplayRecord.query()
                    .select(SelectSet.of(QAuditDisplayRecord.ID, QAuditDisplayRecord.NOTES))
                    .where(f -> f.eq(QAuditDisplayRecord.ID, 1L)).build();
            AuditDisplayRecord model = orderExecutor(em).one(query).orElseThrow();
            assertThatThrownBy(model::notes).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("AuditDisplayRecord.total was not selected");
        }
    }

    @Test
    void ac_ins_32_a_public_field_with_no_getter_has_no_unread_line_and_a_private_one_keeps_it(@TempDir Path dir)
            throws Exception {
        ReadEvents.clear();
        try (EntityManager em = sessions.createEntityManager()) {
            var all = QAuditOpenView.query().select(QAuditOpenView.ALL)
                    .where(f -> f.eq(QAuditOpenView.ID, 1L)).build();
            AuditOpenView model = orderExecutor(em).one(all).orElseThrow();
            model.getId();
            assertThat(model.total).isEqualTo(100L);
        }
        assertThat(AuditProbe.mergedReport(dir)).contains("AuditOpenView.notes")
                .doesNotContain("AuditOpenView.total");
    }

    @Test
    void ac_ins_32_an_unselected_public_field_read_inside_a_model_method_throws() {
        try (EntityManager em = sessions.createEntityManager()) {
            var query = QAuditOpenView.query().select(SelectSet.of(QAuditOpenView.ID))
                    .where(f -> f.eq(QAuditOpenView.ID, 1L)).build();
            AuditOpenView model = orderExecutor(em).one(query).orElseThrow();
            assertThatThrownBy(() -> model.getLabel()).isInstanceOf(UnselectedColumnRead.class)
                    .hasMessageContaining("AuditOpenView.total was not selected");
        }
    }
}
