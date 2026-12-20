package com.rey.modelquery.tck.fch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.portability.NoEntityJoinProviderSupport;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import java.math.BigDecimal;
import java.util.List;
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

    @Entity
    static class LongKey {
        @Id Long id;
    }

    private record Parent(Number id, List<Parent> rows) {}

    private record Rows(ColumnField<Parent, ?, ?> key, ModelQuery.Builder<?, ?, Parent> query)
            implements CorrelatedChildField<Parent, Parent> {
        public String name() { return "rows"; }
        public boolean isToMany() { return true; }
        public Parent with(Parent parent, List<Parent> rows) { return new Parent(parent.id(), rows); }
    }

    private static <E, K extends Number> ModelQuery<E, K, Parent> ranked(Class<E> entity, Class<K> type) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Parent.class, root, "id", type);
        var rows = ModelQuery.builder(root, row -> new Parent(row.get(id), List.of())).primaryKey(PrimaryKey.of(id));
        var plan = FetchPlan.of(SelectSet.of(id));
        var child = plan.child(new Rows(id, rows), plan,
                (f, outer) -> f.compare(id, Op.GTE, outer.column(id)), c -> c.firstPerParent(1));
        return rows.fetch(child).build();
    }

    @TckTest
    void ac_fch_61_sql_equal_java_distinct_parent_keys_cannot_partition_a_correlated_round(TckDatabase db) {
        var sql = SqlSnapshots.capture(db, ds -> {
            try (var factory = JoinTestSupport.sessionFactory(ds, DecimalKey.class, DoubleKey.class,
                    PrimitiveDoubleKey.class, FloatKey.class, PrimitiveFloatKey.class)) {
                factory.inSession(em -> {
                    refused(em, ranked(DecimalKey.class, BigDecimal.class), new BigDecimal("1.0"),
                            new BigDecimal("1.00"), "BigDecimal");
                    refused(em, ranked(DoubleKey.class, Double.class), -0.0, 0.0, "floating-point");
                    refused(em, ranked(PrimitiveDoubleKey.class, double.class), -0.0, 0.0, "floating-point");
                    refused(em, ranked(FloatKey.class, Float.class), -0.0f, 0.0f, "floating-point");
                    refused(em, ranked(PrimitiveFloatKey.class, float.class), -0.0f, 0.0f, "floating-point");
                });
            }
        });
        assertThat(sql).isEmpty();
    }

    private static <E, K> void refused(EntityManager em, ModelQuery<E, K, Parent> query, K first, K second,
            String reason) {
        var executor = ModelQueryExecutor.create(em, query.rootEntity(), ModelQueryConfig.defaults());
        var load = query.fetch().orElseThrow().childLoads().get(0);
        assertThatThrownBy(() -> executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715))
                .hasMessageContaining(reason + " parent key");
        assertThatThrownBy(() -> ChildStatements.run(executor, load, List.of(first, second)))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715))
                .hasMessageContaining(reason + " parent key");
    }

    @Test
    void ac_fch_61_dry_run_refuses_an_unsafe_partition_or_a_missing_padding_bound() {
        dryRun(ranked(DecimalKey.class, BigDecimal.class), MqCode.MQ1715, "BigDecimal parent key");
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
