package com.rey.modelquery.core;

import static com.rey.modelquery.core.ModelUpdateTest.fake;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.metamodel.Attribute;
import java.lang.reflect.Member;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The parts of a composite key an insert writes one by one (spec api/14 R-WRT-30, D-422). */
class KeyPartTest {

    static class Base {
        private final Long serial;

        Base(Long serial) {
            this.serial = serial;
        }
    }

    /** Its first part is a superclass's field, its second a getter over a field of another name. */
    static final class Key extends Base {
        private static final String plant = "static";
        private final String stored;

        Key(Long serial, String stored) {
            super(serial);
            this.stored = stored;
        }

        String getPlant() {
            if (stored == null) {
                throw new UnsupportedOperationException("no plant");
            }
            return stored;
        }
    }

    record Rack(Key batch, long slot) {}

    @Test
    void ac_wrt_57_a_part_is_read_from_a_field_a_superclass_or_a_getter_at_any_depth() {
        var batch = KeyPart.property(Rack.class, "batch", false);
        var serial = new KeyPart("rack.batch.serial", List.of(batch, KeyPart.property(Key.class, "serial", false)));
        var plant = new KeyPart("rack.batch.plant", List.of(batch, KeyPart.property(Key.class, "plant", false)));
        var rack = new Rack(new Key(2L, "p2"), 3L);

        assertThat(serial.of(rack)).isEqualTo(2L);
        assertThat(plant.of(rack)).isEqualTo("p2");
        assertThat(new KeyPart("rack.slot", List.of(KeyPart.property(Rack.class, "slot", false))).of(rack))
                .isEqualTo(3L);
        assertThat(new KeyPart("rack", List.of()).of(rack)).isSameAs(rack);
        assertThat(KeyPart.property(Key.class, "slot", false)).isNull();
    }

    @Test
    void ac_wrt_57_each_part_of_a_null_key_is_null_and_a_getters_failure_is_its_own() {
        var plant = new KeyPart("batch.plant", List.of(KeyPart.property(Rack.class, "batch", false),
                KeyPart.property(Key.class, "plant", false)));

        assertThat(plant.of(null)).isNull();
        assertThat(plant.of(new Rack(null, 3L))).isNull();
        assertThatThrownBy(() -> plant.of(new Rack(new Key(1L, null), 3L)))
                .isInstanceOf(UnsupportedOperationException.class).hasMessage("no plant");
    }

    /** Its getters change the values its fields hold. */
    static final class Changed {
        private final String plant;

        Changed(String plant) {
            this.plant = plant;
        }

        String getPlant() {
            return plant + "-got";
        }
    }

    @Test
    void ac_wrt_57_a_part_is_read_by_the_access_type_of_its_key_as_the_provider_reads_it() throws Exception {
        var key = new Changed("p2");
        assertThat(value(KeyPart.property(Changed.class, "plant", true), key)).isEqualTo("p2-got");
        assertThat(value(KeyPart.property(Changed.class, "plant", false), key)).isEqualTo("p2");
        // One that has no such member is read by the other
        assertThat(value(KeyPart.property(Base.class, "serial", true), new Base(2L))).isEqualTo(2L);

        assertThat(value(KeyPart.embedded(Changed.class, attribute(Changed.class.getDeclaredMethod("getPlant"))), key))
                .isEqualTo("p2-got");
        assertThat(value(KeyPart.embedded(Changed.class, attribute(Changed.class.getDeclaredField("plant"))), key))
                .isEqualTo("p2");
        assertThat(value(KeyPart.embedded(Changed.class, attribute(null)), key)).isEqualTo("p2");
    }

    private static Object value(Member member, Object key) {
        return new KeyPart("part", List.of(member)).of(key);
    }

    private static Attribute<?, ?> attribute(Member member) {
        return fake(Attribute.class, member == null ? Map.of("getName", "plant")
                : Map.of("getName", "plant", "getJavaMember", member));
    }
}
