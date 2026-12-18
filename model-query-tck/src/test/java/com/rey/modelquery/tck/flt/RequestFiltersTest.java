package com.rey.modelquery.tck.flt;

import static com.rey.modelquery.tck.flt.IsolatedFilterTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.LikeMode;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.RequestFilters;
import com.rey.modelquery.jpa.RequestFilters.ValueConverter;
import com.rey.modelquery.tck.col.ConstantRowEntity;
import com.rey.modelquery.tck.col.ConstantStatus;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.KeysetTypeEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.SampleValueEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;

class RequestFiltersTest {
    // Read the existing dated_rows seed through the request converter's java.time types.
    @Entity
    @Table(name = "dated_rows")
    public static class RequestDates {
        @Id Long id;
        @Column(name = "born_on") LocalDate born;
        @Column(name = "logged_at") LocalDateTime logged;
        @Column(name = "logged_at", insertable = false, updatable = false) Instant updated;
        @Column(name = "logged_at", insertable = false, updatable = false) OffsetDateTime shipped;
    }

    private final List<String> sql = new ArrayList<>();

    private javax.sql.DataSource recording(TckDatabase db) {
        return ProxyDataSourceBuilder.create(JoinTestSupport.dataSource(db))
                .afterQuery((info, queries) -> queries.forEach(q -> sql.add(SqlSnapshots.normalize(q.getQuery()))))
                .build();
    }

    @TckTest
    void ac_flt_40_bound_operators_match_typed_rows_and_sql(TckDatabase db) {
        try (var factory = JoinTestSupport.sessionFactory(recording(db), RequestDates.class);
                var em = factory.openSession()) {
            var constants = new Cases<>(em, ConstantRowEntity.class);
            constants.check("id", Long.class, 2L);
            constants.check("label", String.class, "padded");
            constants.check("status", ConstantStatus.class, ConstantStatus.PENDING);
            constants.check("active", Boolean.class, true);
            new Cases<>(em, SampleValueEntity.class).check("intValue", int.class, 2);
            var keys = new Cases<>(em, KeysetTypeEntity.class);
            keys.check("tie", Integer.class, 2);
            keys.check("amount", BigDecimal.class, new BigDecimal("0.0074"));
            keys.check("token", UUID.class, new UUID(0, 2));
            var dates = new Cases<>(em, RequestDates.class);
            var sample = em.find(RequestDates.class, 2L);
            dates.check("born", LocalDate.class, sample.born);
            dates.check("logged", LocalDateTime.class, sample.logged);
            dates.check("updated", Instant.class, sample.updated);
            dates.check("shipped", OffsetDateTime.class, sample.shipped);
        }
    }

    @TckTest
    void ac_flt_40_multi_value_membership(TckDatabase db) {
        try (var factory = JoinTestSupport.sessionFactory(recording(db)); var em = factory.openSession()) {
            var orders = new Cases<>(em, OrderEntity.class);
            var binder = RequestFilters.over(FieldIndex.builder(Key.class).select(orders.id).build(),
                    ValueConverter.standard());
            var ids = List.of(1L, 2L, 3L);
            var values = List.of("1,2", "3");
            for (String key : List.of("id", "id[eq]", "id[in]")) {
                assertThat(orders.compare(Map.of(key, values), binder, f -> f.in(orders.id, ids)))
                        .containsExactly(new Key(1L), new Key(2L), new Key(3L));
            }
            for (String key : List.of("id[ne]", "id[notIn]")) {
                assertThat(orders.compare(Map.of(key, values), binder, f -> f.notIn(orders.id, ids)))
                        .isNotEmpty().doesNotContain(new Key(1L), new Key(2L), new Key(3L));
            }
        }
    }

    @TckTest
    void ac_flt_41_literal_like_and_dotted_range(TckDatabase db) {
        transaction(recording(db), em -> {
            em.createNativeQuery("update orders set status = 'ann%_', total = 5 where id = 1").executeUpdate();
            em.createNativeQuery("update orders set status = 'ann%X', total = 20 where id = 2").executeUpdate();
            em.createNativeQuery("update orders set status = 'annX_', total = 20 where id = 3").executeUpdate();
            var orders = new Cases<>(em, OrderEntity.class);
            var name = orders.column("status", String.class).named("customer.name");
            var total = orders.column("total", BigDecimal.class);
            var dotted = orders.id.named("total.gte");
            var index = FieldIndex.builder(Key.class).select(name, total, dotted).build();
            var binder = RequestFilters.over(index, ValueConverter.standard());
            assertThat(orders.compare(binder, "customer.name[like]", "ann%_",
                    f -> f.like(name, "ann%_", LikeMode.CONTAINS))).containsExactly(new Key(1L));
            for (String lower : List.of("10", "30")) {
                var params = new LinkedHashMap<String, List<String>>();
                params.put("total[gte]", List.of(lower));
                params.put("total.gte", List.of("2"));
                var rows = orders.compare(params, binder, f -> f.gte(total, new BigDecimal(lower)).eq(dotted, 2L));
                assertThat(rows).isEqualTo(lower.equals("10") ? List.of(new Key(2L)) : List.of());
            }
        });
    }

    private final class Cases<E> {
        private final EntityManager em;
        private final Class<E> type;
        private final TableField<E, E> root;
        private final ColumnField<Key, E, Long> id;

        Cases(EntityManager em, Class<E> type) {
            this.em = em;
            this.type = type;
            root = TableField.root(type);
            id = column("id", Long.class);
        }

        <C> ColumnField<Key, E, C> column(String name, Class<C> valueType) {
            return ColumnField.of(Key.class, root, name, valueType).named(name);
        }

        <C extends Comparable<? super C>> void check(String path, Class<C> valueType, C value) {
            var field = column(path, valueType);
            var binder = RequestFilters.over(
                    FieldIndex.builder(Key.class).select(field).build(), ValueConverter.standard());
            String name = field.name();
            String raw = value.toString();
            compare(binder, name, raw, f -> f.eq(field, value));
            compare(binder, name + "[eq]", raw, f -> f.eq(field, value));
            compare(binder, name + "[ne]", raw, f -> f.ne(field, value));
            compare(binder, name + "[in]", raw, f -> f.in(field, List.of(value)));
            compare(binder, name + "[notIn]", raw, f -> f.notIn(field, List.of(value)));
            compare(binder, name + "[gt]", raw, f -> f.gt(field, value));
            compare(binder, name + "[gte]", raw, f -> f.gte(field, value));
            compare(binder, name + "[lt]", raw, f -> f.lt(field, value));
            compare(binder, name + "[lte]", raw, f -> f.lte(field, value));
            compare(binder, name + "[isNull]", "true", f -> f.isNull(field));
            compare(binder, name + "[isNull]", "false", f -> f.isNotNull(field));
        }

        List<Key> compare(RequestFilters<Key> binder, String key, String raw, UnaryOperator<Filters<Key>> typed) {
            return compare(Map.of(key, List.of(raw)), binder, typed);
        }

        List<Key> compare(Map<String, List<String>> params, RequestFilters<Key> binder,
                UnaryOperator<Filters<Key>> typed) {
            var expected = rows(typed);
            var expectedSql = List.copyOf(sql);
            var actual = rows(binder.bind(params));
            assertThat(actual).as("%s", params).isEqualTo(expected);
            assertThat(sql).as("%s", params).isNotEmpty().isEqualTo(expectedSql);
            return actual;
        }

        private List<Key> rows(UnaryOperator<Filters<Key>> term) {
            var query = ModelQuery.builder(root, row -> new Key(row.get(id))).select(SelectSet.of(id))
                    .primaryKey(PrimaryKey.of(id)).orderBy(id.asc()).where(f -> term.apply(f)).build();
            sql.clear();
            return executor(em, type).list(query, Limit.unlimited());
        }
    }
}
