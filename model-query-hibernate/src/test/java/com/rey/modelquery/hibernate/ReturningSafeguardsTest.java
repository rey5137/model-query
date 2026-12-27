package com.rey.modelquery.hibernate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.jpa.spi.ReturningShape;
import com.rey.modelquery.jpa.spi.WriteStatement;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.metamodel.spi.MappingMetamodelImplementor;
import org.hibernate.query.spi.DomainQueryExecutionContext;
import org.hibernate.query.spi.QueryOptions;
import org.hibernate.query.sqm.tree.SqmDmlStatement;
import org.hibernate.sql.exec.spi.ExecutionContext;
import org.junit.jupiter.api.Test;

/**
 * The Hibernate-internals safeguards of R-WRT-50 (RFC 0010 §Compatibility): per-line probed adapter selection, the
 * declared tested range with its one {@code WARN} per factory, and the first-use SQL check that refuses a translation
 * that disagrees with {@code MQ4011} rather than running SQL that may be wrong (INV-5).
 */
class ReturningSafeguardsTest {

    @Entity(name = "Probe")
    static class Probe {
        @Id
        Long id;
    }

    // ---- probe-based selection, one adapter per line

    @Test
    void ac_wrt_42_the_adapter_is_chosen_by_probing_and_exactly_one_line_serves_the_running_hibernate() {
        try (SessionFactoryImplementor sf = factory()) {
            boolean hibernate6 = new Hibernate6Mutations().probes(sf);
            boolean hibernate7 = new Hibernate7Mutations().probes(sf);
            assertThat(hibernate6 ^ hibernate7).as("exactly one line serves %s",
                    org.hibernate.Version.getVersionString()).isTrue();
            assertThat(HibernateMutations.line(sf).orElseThrow().tested())
                    .isEqualTo(hibernate6 ? Hibernate6Mutations.TESTED : Hibernate7Mutations.TESTED);
        }
    }

    // ---- the declared tested range and its one WARN per factory

    @Test
    void ac_wrt_42_the_tested_range_is_the_major_minor_line_and_warns_once_per_factory_outside_it() {
        assertThat(HibernateMutations.withinTestedRange("6.6.58.Final", "6.6.58.Final")).isTrue();
        assertThat(HibernateMutations.withinTestedRange("6.6.99.Final", "6.6.58.Final")).isTrue();
        assertThat(HibernateMutations.withinTestedRange("6.7.0.Final", "6.6.58.Final")).isFalse();
        assertThat(HibernateMutations.withinTestedRange("7.4.11.Final", "6.6.58.Final")).isFalse();
        try (SessionFactoryImplementor sf = factory(); SessionFactoryImplementor other = factory()) {
            Mutations outside = outsideLine();
            assertThat(HibernateMutations.warned(sf, outside)).as("the one WARN for this factory").isTrue();
            assertThat(HibernateMutations.warned(sf, outside)).as("not again for the same factory").isFalse();
            assertThat(HibernateMutations.warned(other, outside)).as("its own WARN").isTrue();
        }
    }

    // ---- a metamodel type that moved

    @Test
    void ac_vnd_14_a_metamodel_type_that_moved_refuses_a_returning_delete_rather_than_raising_a_linkage_error() {
        try (SessionFactoryImplementor sf = factory()) {
            SessionFactoryImplementor moved = answering(SessionFactoryImplementor.class, sf, Map.of(
                    "unwrap", (proxy, args) -> proxy,
                    "getMappingMetamodel", (proxy, args) -> answering(MappingMetamodelImplementor.class,
                            (MappingMetamodelImplementor) sf.getMappingMetamodel(),
                            Map.of("getEntityDescriptor", (metamodel, type) -> {
                                throw new NoSuchMethodError("getEntityDescriptor");
                            }))));
            for (SessionFactoryImplementor factory : List.of(sf, moved)) {
                assertThat(HibernateMutations.INSTANCE.rendered(factory, Probe.class, ReturningShape.SUFFIX,
                        WriteStatement.UPDATE)).isTrue();
                assertThat(HibernateMutations.INSTANCE.rendered(factory, Probe.class, ReturningShape.SUFFIX,
                        WriteStatement.DELETE)).isEqualTo(factory == sf);
            }
        }
    }

    /** {@code target} behind a proxy that answers the methods named in {@code answers} itself. */
    private static <T> T answering(Class<T> type, T target, Map<String, BiFunction<Object, Object[], Object>> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            BiFunction<Object, Object[], Object> answer = answers.get(method.getName());
            return answer == null ? method.invoke(target, args) : answer.apply(proxy, args);
        }));
    }

    // ---- the first-use SQL check

    @Test
    void ac_wrt_42_the_first_use_check_accepts_the_shapes_of_vendor_41_section_7() {
        assertThatCode(() -> HibernateMutations.checkSql("update Item i1_0 set name=? where i1_0.id=?",
                "update Item i1_0 set name=? where i1_0.id=? returning name,qty", 2, WriteStatement.UPDATE))
                .doesNotThrowAnyException();
        assertThatCode(() -> HibernateMutations.checkSql("delete from Item i1_0 where i1_0.id=?",
                "delete from Item i1_0 where i1_0.id=? returning name,qty", 1, WriteStatement.DELETE))
                .doesNotThrowAnyException();
        assertThatCode(() -> HibernateMutations.checkSql("update Item i1_0 set name=? where i1_0.id=?",
                "select name, qty from final table (update Item i1_0 set name=? where i1_0.id=?)", 2,
                WriteStatement.UPDATE))
                .doesNotThrowAnyException();
        assertThatCode(() -> HibernateMutations.checkSql("delete from Item i1_0 where i1_0.id=?",
                "select name, qty from old table (delete from Item i1_0 where i1_0.id=?)", 1,
                WriteStatement.DELETE))
                .doesNotThrowAnyException();
        assertThatCode(() -> HibernateMutations.checkSql("insert into Item(id,qty) values (?,?)",
                "insert into Item(id,qty) values (?,?) returning id,qty", 2, WriteStatement.INSERT))
                .doesNotThrowAnyException();
        assertThatCode(() -> HibernateMutations.checkSql("insert into Item(id,qty) values (?,?)",
                "select id, qty from final table (insert into Item(id,qty) values (?,?))", 2,
                WriteStatement.INSERT))
                .doesNotThrowAnyException();
        assertThatCode(() -> HibernateMutations.checkSql("merge into Item i1_0 using (values (?,?)) on (i1_0.id=?)",
                "select id, qty from final table (merge into Item i1_0 using (values (?,?)) on (i1_0.id=?))", 3,
                WriteStatement.INSERT))
                .doesNotThrowAnyException();
    }

    @Test
    void ac_wrt_42_the_first_use_check_refuses_a_keyword_a_placeholder_count_or_an_anchor_that_disagrees() {
        refuses("delete from Item i1_0 where i1_0.id=?",
                "delete from Item i1_0 where i1_0.id=? returning name", 1, WriteStatement.UPDATE,
                "it does not start with update");
        refuses("update Item i1_0 set name=? where i1_0.id=?", "update Item i1_0 set name=? returning name", 2,
                WriteStatement.UPDATE, "placeholders");
        refuses("update Item i1_0 set name=? where i1_0.id=?",
                "update Item i1_0 set name=? where i1_0.id=?", 2, WriteStatement.UPDATE, "returning");
        refuses("delete from Item i1_0 where i1_0.id=?",
                "delete from Item i1_0 where i1_0.id=? returning name returning qty", 1, WriteStatement.DELETE,
                "single returning");
        refuses("update Item i1_0 set name=? where i1_0.id=?",
                "select name from final table (update Item i1_0 set name=? where i1_0.id=?) returning name", 2,
                WriteStatement.UPDATE, "do not agree");
        refuses("delete from Item i1_0 where i1_0.id=?",
                "delete from Item i1_0 where i1_0.id=? returning id,qty", 1, WriteStatement.INSERT,
                "it does not start with insert or merge");
    }

    @Test
    void ac_wrt_42_the_first_use_check_ignores_a_placeholder_or_an_anchor_inside_a_string_literal() {
        assertThatCode(() -> HibernateMutations.checkSql("update Item i1_0 set name='a?b' where i1_0.id=?",
                "update Item i1_0 set name='a?b' where i1_0.id=? returning name", 1, WriteStatement.UPDATE))
                .doesNotThrowAnyException();
        String quoted = "update Item i1_0 set name=' returning ''x'' ' where i1_0.id=?";
        assertThatCode(() -> HibernateMutations.checkSql(quoted, quoted + " returning name", 1, WriteStatement.UPDATE))
                .doesNotThrowAnyException();
    }

    @Test
    void ac_wrt_42_first_use_checks_keep_only_the_most_recent_sql_per_factory_including_arbiters() {
        try (SessionFactoryImplementor sf = factory()) {
            for (int id = 0; id < HibernateMutations.CHECKED_LIMIT; id++) {
                checkLiteral(sf, id, 1);
            }
            checkLiteral(sf, 0, 2); // touch the oldest entry without rechecking it
            checkLiteral(sf, HibernateMutations.CHECKED_LIMIT, 1);
            assertThat(HibernateMutations.checkedCount(sf)).isEqualTo(HibernateMutations.CHECKED_LIMIT);

            String upsert = "insert into Item(id) values (?) on conflict(id) do nothing";
            HibernateMutations.checkArbiter(sf, WriteStatement.INSERT, null, upsert, upsert, upsert, 1);
            assertThat(HibernateMutations.checkedCount(sf)).isEqualTo(HibernateMutations.CHECKED_LIMIT);
            checkLiteral(sf, 0, 2);
            for (int use = 1; use <= 2; use++) {
                for (int evicted : new int[] {1, 2}) {
                    assertThatThrownBy(() -> checkLiteral(sf, evicted, 2))
                            .as("evicted id %d, use %d", evicted, use)
                            .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011))
                            .hasMessageContaining("placeholders with 2 binders");
                }
            }
        }
    }

    private static void checkLiteral(SessionFactoryImplementor sf, int id, int binders) {
        String rendered = "update Item set name=? where id=" + id;
        HibernateMutations.check(sf, WriteStatement.UPDATE, ReturningShape.SUFFIX, rendered,
                rendered + " returning name", binders);
    }

    /** A statement that failed its first-use check is not recorded as checked, so its next use refuses again. */
    @Test
    void ac_wrt_42_a_statement_that_failed_the_first_use_check_is_refused_again_on_its_next_use() {
        String rendered = "update Item i1_0 set name=? where i1_0.id=?";
        String unanchored = "update Item i1_0 set name=? where i1_0.id=?";
        String anchored = rendered + " returning name";
        try (SessionFactoryImplementor sf = factory()) {
            for (int use = 1; use <= 2; use++) {
                assertThatThrownBy(() -> HibernateMutations.check(sf, WriteStatement.UPDATE, ReturningShape.SUFFIX,
                        rendered, unanchored, 2))
                        .as("use %d", use)
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011))
                        .hasMessageContaining("no single returning clause");
            }
            assertThatCode(() -> HibernateMutations.check(sf, WriteStatement.UPDATE, ReturningShape.SUFFIX, rendered,
                    anchored, 2)).doesNotThrowAnyException();
            assertThatCode(() -> HibernateMutations.check(sf, WriteStatement.UPDATE, ReturningShape.SUFFIX, rendered,
                    anchored, 3)).as("a passed statement is not checked again").doesNotThrowAnyException();
            assertThatThrownBy(() -> HibernateMutations.check(sf, WriteStatement.UPDATE, ReturningShape.DELTA_TABLE,
                    rendered, anchored, 3))
                    .as("another shape is another statement")
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011))
                    .hasMessageContaining("placeholders with 3 binders");
            assertThatThrownBy(() -> HibernateMutations.check(sf, WriteStatement.DELETE, ReturningShape.SUFFIX,
                    rendered, anchored, 2))
                    .as("another kind is another statement")
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011))
                    .hasMessageContaining("it does not start with delete");
        }
    }

    /**
     * An arbiter upsert's first-use check is recorded by the SQL Hibernate translated, before the predicate's literals
     * were spliced in, so a statement shape is one entry whatever its values (D-132).
     */
    @Test
    void ac_wrt_45_the_arbiter_check_is_recorded_once_per_translated_statement_whatever_its_literals() {
        String translated = "insert into Item(id,qty) values (?,?) on conflict(id) do nothing";
        String spliced = "insert into Item(id,qty) values (?,?) on conflict(id) where qty > 0 do nothing";
        String unanchored = "insert into Item(id,qty) values (?,?) where qty > 1 do nothing";
        try (SessionFactoryImplementor sf = factory()) {
            assertThatCode(() -> HibernateMutations.checkArbiter(sf, WriteStatement.INSERT, null, translated, spliced,
                    spliced, 2)).doesNotThrowAnyException();
            assertThatCode(() -> HibernateMutations.checkArbiter(sf, WriteStatement.INSERT, null, translated,
                    unanchored, unanchored, 2)).as("another literal, the same statement").doesNotThrowAnyException();
            assertThatThrownBy(() -> HibernateMutations.checkArbiter(sf, WriteStatement.INSERT, null,
                    translated + " ", unanchored, unanchored, 2))
                    .as("another translated statement is checked")
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011))
                    .hasMessageContaining("not there exactly once");
        }
    }

    @Test
    void ac_wrt_45_the_arbiter_check_refuses_a_conflict_target_that_is_missing_or_occurs_twice() {
        String once = "insert into Item(id,qty) values (?,?) on conflict(id)";
        assertThatCode(() -> HibernateMutations.checkArbiterSql(once, once + " where qty > 0", 2,
                WriteStatement.INSERT, false)).doesNotThrowAnyException();

        String missing = "insert into Item(id,qty) values (?,?)";
        assertThatThrownBy(() -> HibernateMutations.checkArbiterSql(missing, missing + " where qty > 0", 2,
                WriteStatement.INSERT, false))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011))
                .hasMessageContaining("not there exactly once");

        String twice = "insert into Item(id,qty) values (?,?) on conflict(id) on conflict(id)";
        assertThatThrownBy(() -> HibernateMutations.checkArbiterSql(twice, twice + " where qty > 0", 2,
                WriteStatement.INSERT, false))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011))
                .hasMessageContaining("not there exactly once");
    }

    @Test
    void ac_wrt_45_the_arbiter_is_spliced_after_the_one_conflict_target_outside_a_string_literal() {
        assertThat(HibernateMutations.splice("insert into T(a,b) values ('on conflict (x)',?) on conflict (b) do "
                + "nothing", "a = 'it''s'")).isEqualTo("insert into T(a,b) values ('on conflict (x)',?) on conflict "
                + "(b) where a = 'it''s' do nothing");
        assertThat(HibernateMutations.splice("insert into T(a,b) values (?,?) ON CONFLICT(a,b) do update set "
                + "a=(excluded.a)", "b > 0")).isEqualTo("insert into T(a,b) values (?,?) ON CONFLICT(a,b) where b > 0 "
                + "do update set a=(excluded.a)");

        for (String unanchored : List.of("insert into T(a) values (?)",
                "insert into T(a) values (?) on conflict on constraint uq_t do update set a=(excluded.a)",
                "insert into T(a) values (?) on conflict(a) do nothing on conflict(a)")) {
            assertThatThrownBy(() -> HibernateMutations.splice(unanchored, "a > 0"))
                    .as(unanchored)
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011))
                    .hasMessageContaining("not there exactly once");
        }
    }

    private static void refuses(String rendered, String sql, int binders, WriteStatement kind, String message) {
        assertThatThrownBy(() -> HibernateMutations.checkSql(rendered, sql, binders, kind))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011))
                .hasMessageContaining(message);
    }

    /**
     * A stand-in adapter whose declared line is never the running one, to exercise the WARN without a second
     * Hibernate.
     */
    private static Mutations outsideLine() {
        return new Mutations() {
            @Override
            public boolean probes(SessionFactoryImplementor sf) {
                return false;
            }

            @Override
            public String tested() {
                return "1.0.0.Final";
            }

            @Override
            public String restriction(org.hibernate.sql.ast.tree.predicate.Predicate predicate) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Translation translate(SessionFactoryImplementor sf, SqmDmlStatement<?> dml, QueryOptions options,
                    DomainQueryExecutionContext context) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void invalidate(SharedSessionContractImplementor session, SqmDmlStatement<?> dml) {
                throw new UnsupportedOperationException();
            }

            @Override
            public ExecutionContext execution(DomainQueryExecutionContext context) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private static SessionFactoryImplementor factory() {
        StandardServiceRegistryBuilder registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL,
                        "jdbc:h2:mem:returning-safeguards-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1")
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, "sa")
                .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, "")
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        return (SessionFactoryImplementor) new Configuration().addAnnotatedClass(Probe.class)
                .buildSessionFactory(registry.build());
    }
}
