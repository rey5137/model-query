package com.rey.modelquery.tck.fch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnConverter;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.vendor.ChildStatements;
import com.rey.modelquery.portability.PortabilityCheck;
import com.rey.modelquery.portability.Target;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.portability.NoEntityJoinProviderSupport;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import com.rey.modelquery.tck.src.KeyJoinFixture;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Convert;
import jakarta.persistence.Converter;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import java.io.Serializable;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;

class FirstPerParentKeyTest {
    @Entity
    static class DecimalKey {
        @Id BigDecimal id;
    }

    @Entity
    static class DoubleKey {
        @Id Double id;
    }

    @Entity
    static class PrimitiveDoubleKey {
        @Id double id;
    }

    @Entity
    static class FloatKey {
        @Id Float id;
    }

    @Entity
    static class PrimitiveFloatKey {
        @Id float id;
    }

    @Entity(name = "LongKey")
    static class LongKey {
        @Id Long id;
    }

    @Entity(name = "IntegerKey")
    static class IntegerKey {
        @Id Integer id;
    }

    @Entity(name = "ShortKey")
    static class ShortKey {
        @Id Short id;
    }

    @Entity(name = "ByteKey")
    static class ByteKey {
        @Id Byte id;
    }

    @Entity(name = "BigIntegerKey")
    static class BigIntegerKey {
        @Id BigInteger id;
    }

    @Entity(name = "BooleanKey")
    static class BooleanKey {
        @Id Boolean id;
    }

    @Entity(name = "UuidKey")
    static class UuidKey {
        @Id UUID id;
    }

    record Code(String value) implements Serializable {}

    @Converter
    public static class CodeConverter implements AttributeConverter<Code, String> {
        @Override
        public String convertToDatabaseColumn(Code code) {
            return code == null ? null : code.value();
        }

        @Override
        public Code convertToEntityAttribute(String stored) {
            return stored == null ? null : new Code(stored);
        }
    }

    @Entity
    static class TextKeys {
        @Id Long id;
        Character letter;
        @Convert(converter = CodeConverter.class) Code code;
        @Enumerated(EnumType.STRING) Op named;
        @Enumerated(EnumType.ORDINAL) Op numbered;
        LocalDate day;
        Instant moment;
    }

    private record Parent(Object id, List<Parent> rows) {}

    private record Rows(ColumnField<Parent, ?, ?> key, ModelQuery.Builder<?, ?, Parent> query)
            implements CorrelatedChildField<Parent, Parent> {
        public String name() { return "rows"; }
        public boolean isToMany() { return true; }
        public Parent with(Parent parent, List<Parent> rows) { return new Parent(parent.id(), rows); }
    }

    private static <E, K> ModelQuery<E, K, Parent> ranked(Class<E> entity, Class<K> type) {
        var root = TableField.root(entity);
        return ranked(root, ColumnField.of(Parent.class, root, "id", type), Op.GTE);
    }

    private static <E, K> ModelQuery<E, K, Parent> ranked(TableField<E, E> root, ColumnField<Parent, E, K> id,
            Op match) {
        var rows = ModelQuery.builder(root, row -> new Parent(row.get(id), List.of())).primaryKey(PrimaryKey.of(id));
        var plan = FetchPlan.of(SelectSet.of(id));
        var child = plan.child(new Rows(id, rows), plan,
                (f, outer) -> f.compare(id, match, outer.column(id)), c -> c.firstPerParent(1));
        return rows.fetch(child).build();
    }

    @TckTest
    void ac_fch_61_sql_equal_java_distinct_parent_keys_cannot_partition_a_correlated_round(TckDatabase db) {
        var sql = SqlSnapshots.capture(db, ds -> {
            try (var factory = JoinTestSupport.sessionFactory(ds, DecimalKey.class, DoubleKey.class,
                    PrimitiveDoubleKey.class, FloatKey.class, PrimitiveFloatKey.class)) {
                factory.inSession(em -> {
                    refused(em, ranked(DecimalKey.class, BigDecimal.class), new BigDecimal("1.0"),
                            new BigDecimal("1.00"), "a BigDecimal parent key");
                    refused(em, ranked(DoubleKey.class, Double.class), -0.0, 0.0, "a floating-point parent key");
                    refused(em, ranked(PrimitiveDoubleKey.class, double.class), -0.0, 0.0,
                            "a floating-point parent key");
                    refused(em, ranked(FloatKey.class, Float.class), -0.0f, 0.0f, "a floating-point parent key");
                    refused(em, ranked(PrimitiveFloatKey.class, float.class), -0.0f, 0.0f,
                            "a floating-point parent key");
                });
            }
        });
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_fch_61_a_text_enum_or_date_parent_key_is_refused_before_sql(TckDatabase db) {
        var sql = SqlSnapshots.capture(db, ds -> {
            try (var factory = JoinTestSupport.sessionFactory(ds, TextKeys.class)) {
                factory.inSession(em -> {
                    refused(em, textKey("letter", Character.class), 'a', 'A', "a parent key of type Character");
                    refused(em, textKey("letter", char.class), 'a', 'A', "a parent key of type Character");
                    refused(em, textKey("code", Code.class), new Code("a"), new Code("A"), "a parent key of type Code");
                    refused(em, textKey("named", Op.class), Op.EQ, Op.NE, "a parent key of type Op");
                    refused(em, textKey("numbered", Op.class), Op.EQ, Op.NE, "a parent key of type Op");
                    refused(em, textKey("day", LocalDate.class), LocalDate.EPOCH, LocalDate.MAX,
                            "a parent key of type LocalDate");
                    refused(em, textKey("moment", Instant.class), Instant.EPOCH, Instant.MAX,
                            "a parent key of type Instant");
                });
            }
        });
        assertThat(sql).isEmpty();
    }

    private static <K> ModelQuery<TextKeys, K, Parent> textKey(String attribute, Class<K> type) {
        var root = TableField.root(TextKeys.class);
        return ranked(root, ColumnField.of(Parent.class, root, attribute, type), Op.EQ);
    }

    @TckTest
    void ac_fch_61_integer_boolean_and_uuid_parent_keys_rank(TckDatabase db) throws SQLException {
        try (var scratch = DifferentialDatabases.open(db.target());
                var factory = KeyJoinFixture.factory(JoinTestSupport.dataSource(scratch.database()), null,
                        LongKey.class, IntegerKey.class, ShortKey.class, ByteKey.class, BigIntegerKey.class,
                        BooleanKey.class, UuidKey.class)) {
            loads(factory, LongKey.class, Long.class, 1L, 2L);
            loads(factory, LongKey.class, long.class, 1L, 2L);
            loads(factory, IntegerKey.class, Integer.class, 1, 2);
            loads(factory, IntegerKey.class, int.class, 1, 2);
            loads(factory, ShortKey.class, Short.class, (short) 1, (short) 2);
            loads(factory, ShortKey.class, short.class, (short) 1, (short) 2);
            loads(factory, ByteKey.class, Byte.class, (byte) 1, (byte) 2);
            loads(factory, ByteKey.class, byte.class, (byte) 1, (byte) 2);
            loads(factory, BigIntegerKey.class, BigInteger.class, BigInteger.ONE, BigInteger.TWO);
            loads(factory, BooleanKey.class, Boolean.class, false, true);
            loads(factory, BooleanKey.class, boolean.class, false, true);
            loads(factory, UuidKey.class, UUID.class, new UUID(0, 1), new UUID(0, 2));
        }
    }

    @TckTest
    void ac_fch_61_a_model_converter_over_an_integer_attribute_still_ranks(TckDatabase db) throws SQLException {
        record Ref(long value) {}
        var root = TableField.root(LongKey.class);
        var id = ColumnField.of(Parent.class, root, "id", Ref.class, Long.class,
                new ColumnConverter<Ref, Long>() {
                    @Override
                    public Ref toModel(Long value) {
                        return new Ref(value);
                    }

                    @Override
                    public Long toAttribute(Ref ref) {
                        return ref.value();
                    }
                });
        try (var scratch = DifferentialDatabases.open(db.target());
                var factory = KeyJoinFixture.factory(JoinTestSupport.dataSource(scratch.database()), null,
                        LongKey.class)) {
            loads(factory, ranked(root, id, Op.EQ), LongKey.class, List.of(1L, 2L), List.of(new Ref(1), new Ref(2)));
        }
    }

    @SafeVarargs
    private static <E, K> void loads(SessionFactory factory, Class<E> entity, Class<K> type, K... keys) {
        var root = TableField.root(entity);
        var query = ranked(root, ColumnField.of(Parent.class, root, "id", type), Op.EQ);
        loads(factory, query, entity, List.of(keys), List.of(keys));
    }

    /** Each key loads itself as its one child, from an empty page too. */
    private static <E> void loads(SessionFactory factory, ModelQuery<E, ?, Parent> query, Class<E> entity,
            List<?> keys, List<?> models) {
        factory.inSession(session -> {
            var executor = ModelQueryExecutor.create(session, entity, ModelQueryConfig.defaults());
            session.beginTransaction();
            try {
                assertThat(executor.list(query, Limit.unlimited())).as("%s, no rows", entity).isEmpty();
                for (var key : keys) {
                    session.createNativeMutationQuery("insert into " + entity.getSimpleName() + " (id) values (:id)")
                            .setParameter("id", key).executeUpdate();
                }
                assertThat(executor.list(query, Limit.unlimited())).as("%s", query).containsExactlyInAnyOrderElementsOf(
                        models.stream().map(id -> new Parent(id, List.of(new Parent(id, List.of())))).toList());
            } finally {
                session.getTransaction().rollback();
            }
        });
        dryRun(query);
    }

    private static <E> void dryRun(ModelQuery<E, ?, Parent> query) {
        PortabilityCheck.of(List.of(query.rootEntity()), ModelQueryConfig.defaults())
                .targets(Target.of(DatabaseVendor.H2, "2.3.232"))
                .call("RANKED", query.rootEntity(), executor -> executor.list(query, Limit.unlimited()))
                .assertPortable();
    }

    private static <E, K> void refused(EntityManager em, ModelQuery<E, K, Parent> query, K first, K second,
            String reason) {
        var executor = ModelQueryExecutor.create(em, query.rootEntity(), ModelQueryConfig.defaults());
        var load = query.fetch().orElseThrow().childLoads().get(0);
        assertThatThrownBy(() -> executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715))
                .hasMessageContaining(reason);
        assertThatThrownBy(() -> ChildStatements.run(executor, load, List.of(first, second)))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715))
                .hasMessageContaining(reason);
    }

    @Test
    void ac_fch_61_dry_run_refuses_an_unsafe_partition_or_a_missing_padding_bound() {
        dryRun(ranked(DecimalKey.class, BigDecimal.class), MqCode.MQ1715, "BigDecimal parent key");
        dryRun(textKey("letter", Character.class), MqCode.MQ1715, "parent key of type Character");
        dryRun(textKey("code", Code.class), MqCode.MQ1715, "parent key of type Code");
        dryRun(textKey("named", Op.class), MqCode.MQ1715, "parent key of type Op");
        dryRun(textKey("day", LocalDate.class), MqCode.MQ1715, "parent key of type LocalDate");
        NoEntityJoinProviderSupport.serving(() ->
                dryRun(ranked(LongKey.class, Long.class), MqCode.MQ4014, "cannot bound bind padding"));
    }

    private static <E> void dryRun(ModelQuery<E, ?, Parent> query, MqCode code, String reason) {
        var target = Target.of(DatabaseVendor.H2, "2.3.232");
        var check = PortabilityCheck.of(List.of(query.rootEntity()), ModelQueryConfig.defaults()).targets(target)
                .call("RANKED", query.rootEntity(), executor -> executor.list(query, Limit.unlimited()));
        assertThatThrownBy(check::assertPortable).isInstanceOf(AssertionError.class)
                .hasMessageContaining("RANKED on " + target + ": REFUSED " + code.code())
                .hasMessageContaining(reason);
    }
}
