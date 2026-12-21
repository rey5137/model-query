package com.rey.modelquery.tck.json;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.tck.json.SelectionJsonTest.Cover;
import com.rey.modelquery.tck.json.SelectionJsonTest.HideDerived;
import org.junit.jupiter.api.Test;

class SelectionJsonAuditIT {
    @Test
    void ac_jsn_06_real_agent_distinguishes_excluded_and_derived_reads() {
        assertThat(com.rey.modelquery.audit.AuditAgent.isInstalled()).isTrue();
        SelectionJsonTest.execute(executor -> {
            var cover = executor.one(QCover.query().select(SelectSet.of(QCover.ID)).build(), 1L).orElseThrow();
            Cover.READS.set(0);
            var guarded = SelectionJsonTest.mapper().addMixIn(Cover.class, HideDerived.class);
            assertThat(guarded.valueToTree(cover).toString()).isEqualTo("{\"id\":1}");
            assertThat(Cover.READS.get()).isZero();
            assertThat(com.rey.modelquery.audit.SelectAuditReport.render()).doesNotContain("Cover.name");
            assertThat(SelectionJsonTest.mapper().valueToTree(cover).get("derived").asText()).isEqualTo("initial");
            assertThat(Cover.READS.get()).isOne();
            assertThat(com.rey.modelquery.audit.SelectAuditReport.render())
                    .contains("SERIALIZER READS OF UNSELECTED COLUMNS", "Cover.name");
        });
    }
}
