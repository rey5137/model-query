package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class WriteGateTest {

    @Test
    void ac_wrt_65_every_kind_has_an_explicit_decision_for_every_write_form() {
        for (var kind : WriteTrait.Kind.values()) {
            for (var form : WriteGate.Form.values()) {
                assertThat(WriteGate.decision(kind, form)).as("%s on %s", kind, form).isNotNull();
            }
        }
    }

    @Test
    void ac_wrt_65_a_missing_entry_skips_only_its_own_trait() {
        var abstractRoot = new WriteTrait(WriteTrait.Kind.ABSTRACT, "", "abstract");
        var several = new WriteTrait(WriteTrait.Kind.MULTIPLE_TABLES, "", "JOINED inheritance");
        var form = WriteGate.Form.VALUES;
        WriteGate.check(Number.class, form, List.of(abstractRoot), kind -> null);
        assertThatThrownBy(() -> WriteGate.check(Number.class, form, List.of(abstractRoot, several),
                kind -> kind == WriteTrait.Kind.ABSTRACT ? null : WriteGate.decision(kind, form)))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1805))
                .hasMessageContaining("JOINED inheritance");
    }

    @Test
    void ac_err_06_abstract_advice_wins_in_either_order() {
        var several = new WriteTrait(WriteTrait.Kind.MULTIPLE_TABLES, "", "JOINED inheritance");
        // A formula root can store the row, yet persist(...) refuses it all the same
        for (var kind : List.of(WriteTrait.Kind.ABSTRACT, WriteTrait.Kind.UNREADABLE_ROW)) {
            var abstractRoot = new WriteTrait(kind, "", "abstract");
            for (var traits : List.of(List.of(abstractRoot, several), List.of(several, abstractRoot))) {
                assertThatThrownBy(() -> WriteGate.check(Number.class, WriteGate.Form.VALUES, traits)).as("%s", kind)
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1805))
                        .hasMessageContaining("Number: the target is abstract")
                        .hasMessageContaining("use persist(...) on the concrete subclass");
            }
        }
    }
}
