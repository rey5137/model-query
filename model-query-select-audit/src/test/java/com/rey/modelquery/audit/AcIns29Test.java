package com.rey.modelquery.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.Column;
import java.util.BitSet;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AcIns29Test {
    private static final String IGNORE = "modelquery.selectAudit.ignore";

    interface Named {
        String getName();
    }

    static class Base {
        public String getInherited() { return "base"; }
    }

    static final class Model extends Base implements Named {
        @Column private final Long id = 1L;
        @Column private final String name = null;
        @Column private final String other = null;

        public Long getId() { return id; }
        @Override public String getName() { return name; }
        public String getOther() { return other; }
    }

    private final String previous = System.getProperty(IGNORE);
    private final Model model = new Model();
    private final Tag tag = new Tag("AcIns29Test.load:1", "list", null, BitSet.valueOf(new long[] {1}),
            Map.of("id", 0, "name", 1, "other", 2));

    @BeforeEach
    @SuppressWarnings("unchecked")
    void tagModel() throws Exception {
        var field = AuditObserver.class.getDeclaredField("TAGS");
        field.setAccessible(true);
        ((WeakIdentityMap<Object, Tag>) field.get(null)).put(model, tag);
    }

    @AfterEach
    void restoreIgnore() {
        if (previous == null) {
            System.clearProperty(IGNORE);
        } else {
            System.setProperty(IGNORE, previous);
        }
    }

    @Test
    void ac_ins_29_property_rule_suppresses_only_the_named_read_and_its_report_entry() {
        String type = Model.class.getName();
        System.setProperty(IGNORE, type + "#id, " + type + "#name");
        var before = ReadEvents.snapshot();
        long captures = ReadSite.CAPTURES.sum();
        model.getId();
        assertThat(ReadSite.CAPTURES.sum()).isEqualTo(captures);
        assertThat(tag.wasRead("id")).isTrue();
        model.getName();
        assertThat(tag.unselectedReads()).isEmpty();
        assertThat(ReadEvents.snapshot()).isEqualTo(before);
        assertThatThrownBy(model::getOther).isInstanceOf(UnselectedColumnRead.class);
        assertThat(tag.unselectedReads()).extracting(Tag.ReadEvent::property).containsExactly("other");
    }

    @Test
    void ac_ins_29_superclass_matches_but_interface_and_getter_name_do_not() {
        System.setProperty(IGNORE, Base.class.getName() + "#name");
        model.getName();
        assertThat(tag.unselectedReads()).isEmpty();
        System.setProperty(IGNORE, Named.class.getName() + "#name," + Model.class.getName() + "#getName");
        assertThatThrownBy(model::getName).isInstanceOf(UnselectedColumnRead.class);
    }

    @Test
    void ac_ins_29_inherited_read_is_ignored_only_while_configured() {
        System.setProperty(IGNORE, Base.class.getName() + "#inherited");
        var before = ReadEvents.inheritedReads();
        model.getInherited();
        assertThat(tag.inheritedReads()).isEmpty();
        assertThat(ReadEvents.inheritedReads()).isEqualTo(before);
        System.clearProperty(IGNORE);
        model.getInherited();
        assertThat(tag.inheritedReads()).containsExactly(Base.class.getName() + ".inherited");
    }

    private void reader() {
        model.getName();
    }

    @Test
    void ac_ins_29_method_rule_still_ignores_the_reading_frame() {
        System.setProperty(IGNORE, getClass().getName() + "#reader");
        reader();
        assertThat(tag.unselectedReads()).isEmpty();
        assertThatThrownBy(model::getName).isInstanceOf(UnselectedColumnRead.class);
    }
}
