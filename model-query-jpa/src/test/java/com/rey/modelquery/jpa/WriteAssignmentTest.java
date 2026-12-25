package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.persistence.metamodel.Type;
import java.lang.reflect.Proxy;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * {@link WriteAssignment}'s construction checks, and the types a declared one gives an attribute as the provider
 * reports it (spec api/14 R-WRT-49, AC-WRT-39, AC-WRT-54).
 */
class WriteAssignmentTest {

    static class Audited {
        @Temporal(TemporalType.DATE) Date day;
        @Temporal(TemporalType.TIME) Date time;
        @Temporal(TemporalType.TIMESTAMP) Date moment;
        Date plain;
    }

    private static final Supplier<Timestamp> NOW = () -> new Timestamp(0L);

    @Test
    void ac_wrt_39_of_reads_back_what_it_was_given() {
        var assignment = WriteAssignment.of(Audited.class, "audit.updatedAt", Timestamp.class,
                WriteKind.INSERT_AND_UPDATE, NOW);

        assertThat(assignment.entity()).isEqualTo(Audited.class);
        assertThat(assignment.attribute()).isEqualTo("audit.updatedAt");
        assertThat(assignment.type()).isEqualTo(Timestamp.class);
        assertThat(assignment.kind()).isEqualTo(WriteKind.INSERT_AND_UPDATE);
        assertThat(assignment.value()).isSameAs(NOW);
        assertThat(assignment).hasToString("WriteAssignment[Audited.audit.updatedAt: Timestamp, INSERT_AND_UPDATE]");
        assertThat(WriteAssignment.of(Audited.class, "version_2", int.class, WriteKind.UPDATE, () -> 1).type())
                .isEqualTo(int.class);
    }

    @Test
    void ac_wrt_39_of_rejects_a_null_argument() {
        assertThatThrownBy(() -> WriteAssignment.of(null, "updatedAt", Timestamp.class, WriteKind.UPDATE, NOW))
                .isInstanceOf(NullPointerException.class).hasMessage("entity");
        assertThatThrownBy(() -> WriteAssignment.of(Audited.class, null, Timestamp.class, WriteKind.UPDATE, NOW))
                .isInstanceOf(NullPointerException.class).hasMessage("attribute");
        assertThatThrownBy(() -> WriteAssignment.of(Audited.class, "updatedAt", null, WriteKind.UPDATE, NOW))
                .isInstanceOf(NullPointerException.class).hasMessage("type");
        assertThatThrownBy(() -> WriteAssignment.of(Audited.class, "updatedAt", Timestamp.class, null, NOW))
                .isInstanceOf(NullPointerException.class).hasMessage("kind");
        assertThatThrownBy(() -> WriteAssignment.of(Audited.class, "updatedAt", Timestamp.class, WriteKind.UPDATE,
                null)).isInstanceOf(NullPointerException.class).hasMessage("value");
    }

    @Test
    void ac_wrt_39_of_rejects_a_blank_or_malformed_path() {
        for (String path : new String[] {"", " ", "updated At", ".updatedAt", "audit.", "audit..updatedAt",
                "1st", "audit.-x", "audit/updatedAt"}) {
            assertThatThrownBy(() -> WriteAssignment.of(Audited.class, path, Timestamp.class, WriteKind.UPDATE, NOW))
                    .as(path)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Audited: \"" + path + "\" is not an attribute path; name the attribute, "
                            + "dot-separated through embeddables");
        }
    }

    @Test
    void ac_wrt_39_of_rejects_a_primitive_or_array_entity_class() {
        assertThatThrownBy(() -> WriteAssignment.of(int.class, "updatedAt", Timestamp.class, WriteKind.UPDATE, NOW))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("int is not an entity class");
        assertThatThrownBy(() -> WriteAssignment.of(Audited[].class, "updatedAt", Timestamp.class, WriteKind.UPDATE,
                NOW)).isInstanceOf(IllegalArgumentException.class).hasMessageEndingWith(" is not an entity class");
    }

    // ---- AC-WRT-54

    @Test
    void ac_wrt_54_a_declared_date_is_written_as_the_java_sql_type_the_provider_reports() {
        // a moment of 6 May 2024, 07:08:09.125 local time
        var date = new GregorianCalendar(2024, Calendar.MAY, 6, 7, 8, 9);
        date.set(Calendar.MILLISECOND, 125);
        Date value = date.getTime();
        Date day = new java.sql.Date(new GregorianCalendar(2024, Calendar.MAY, 6).getTimeInMillis());
        var firstDay = new GregorianCalendar(1970, Calendar.JANUARY, 1, 7, 8, 9);
        firstDay.set(Calendar.MILLISECOND, 125);

        assertThat(written("plain", java.sql.Date.class, Date.class, value)).isInstanceOf(java.sql.Date.class)
                .isEqualTo(day);
        assertThat(written("plain", Time.class, Date.class, value)).isInstanceOf(Time.class)
                .isEqualTo(new Time(firstDay.getTimeInMillis()));
        assertThat(written("plain", Timestamp.class, Date.class, value))
                .isEqualTo(new Timestamp(value.getTime()));
        // a provider reporting Date itself: the type its @Temporal names, or the value as it is
        assertThat(written("day", Date.class, Date.class, value)).isInstanceOf(java.sql.Date.class).isEqualTo(day);
        assertThat(written("time", Date.class, Date.class, value)).isInstanceOf(Time.class)
                .isEqualTo(new Time(firstDay.getTimeInMillis()));
        assertThat(written("moment", Date.class, Date.class, value)).isEqualTo(new Timestamp(value.getTime()));
        assertThat(written("plain", Date.class, Date.class, value)).isSameAs(value);
    }

    @Test
    void ac_wrt_54_a_supplied_subtype_of_date_is_converted_and_a_timestamp_keeps_its_nanoseconds() {
        Timestamp nanos = Timestamp.valueOf("2024-05-06 07:08:09.123456789");
        assertThat(written("plain", Timestamp.class, Date.class, nanos)).isEqualTo(nanos);
        assertThat(written("plain", java.sql.Date.class, Date.class, nanos))
                .isEqualTo(java.sql.Date.valueOf("2024-05-06"));
        assertThat(written("plain", Timestamp.class, Date.class, java.sql.Date.valueOf("2024-05-06")))
                .isEqualTo(Timestamp.valueOf("2024-05-06 00:00:00"));
    }

    @Test
    void ac_wrt_54_no_other_type_is_widened() {
        for (var pair : List.<List<Class<?>>>of(List.of(java.sql.Date.class, Timestamp.class),
                List.of(Timestamp.class, java.sql.Date.class), List.of(Time.class, java.sql.Date.class),
                List.of(String.class, Date.class), List.of(Long.class, Date.class),
                List.of(Timestamp.class, Long.class))) {
            assertThatThrownBy(() -> written("plain", pair.get(0), pair.get(1), null)).as("%s", pair)
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1612))
                    .hasMessageContaining("Audited.plain is a " + pair.get(0).getSimpleName() + ", which a "
                            + pair.get(1).getSimpleName() + " is not");
        }
        // still the declared type, whatever the attribute takes
        assertThatThrownBy(() -> written("plain", Timestamp.class, Date.class, 42L))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1612))
                .hasMessageContaining("its supplier returned a Long, where a write needs a Date");
    }

    /** What an assignment declared {@code type} writes to {@code attribute}, reported as {@code reported}. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object written(String attribute, Class<?> reported, Class type, Object value) {
        Object member;
        try {
            member = Audited.class.getDeclaredField(attribute);
        } catch (NoSuchFieldException e) {
            throw new IllegalArgumentException(e);
        }
        var singular = fake(SingularAttribute.class, Map.of("getName", attribute, "getJavaType", reported,
                "getJavaMember", member, "getType", fake(Type.class, Map.of())));
        var entity = fake(EntityType.class, Map.of("getJavaType", Audited.class, "getAttribute", singular));
        var assignments = WriteAssignments.of(fake(EntityManagerFactory.class, Map.of()),
                fake(Metamodel.class, Map.of("entity", entity)), Audited.class,
                List.of(WriteAssignment.of(Audited.class, attribute, type, WriteKind.UPDATE, () -> value)));
        return assignments.execution().values(WriteKind.UPDATE, Set.of()).get(0).value();
    }

    /** A {@code type} answering each method named in {@code answers} with its value, another by its default. */
    private static <T> T fake(Class<T> type, Map<String, Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> answers.getOrDefault(method.getName(),
                            method.getReturnType() == boolean.class ? false : null);
                }));
    }
}
