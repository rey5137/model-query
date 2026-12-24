package com.rey.modelquery.portability.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.jpa.ModelQueryExecutor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** AC-INS-42: every method a recorder records has a rule for the mark of its replay. */
class ReplayMarksTest {

    @Test
    void ac_ins_42_every_executor_method_has_a_replay_mark_rule() {
        List<String> recordable = Arrays.stream(ModelQueryExecutor.class.getMethods())
                .filter(method -> !Modifier.isStatic(method.getModifiers()) && !method.isSynthetic())
                .map(ReplayMarks::signature)
                .toList();

        assertThat(recordable).isNotEmpty().containsExactlyInAnyOrderElementsOf(ReplayMarks.signatures());
    }

    @Test
    void ac_ins_42_a_method_with_no_rule_fails_rather_than_printing_no_mark() throws NoSuchMethodException {
        Method unknown = Object.class.getMethod("toString");

        assertThatThrownBy(() -> ReplayMarks.of(unknown, List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("no replay mark rule for ModelQueryExecutor.toString()");
    }
}
