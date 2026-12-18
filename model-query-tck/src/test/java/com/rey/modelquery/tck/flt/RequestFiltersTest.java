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
import com.rey.modelquery.tck.col.CompositeKeyItemEntity;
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
import java.time.ZoneOffset;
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

    @TckTest
    void ac_gql_11_typed_operands_match_hand_written_filters(TckDatabase db) {
        try (var factory = JoinTestSupport.sessionFactory(recording(db), RequestDates.class);
                var em = factory.openSession()) {
            var constants = new Cases<>(em, ConstantRowEntity.class);
            constants.typed("id", Long.class, 2L);
            constants.typed("label", String.class, "padded");
            constants.typed("status", ConstantStatus.class, ConstantStatus.PENDING);
            constants.typed("state", ConstantStatus.class, ConstantStatus.CLOSED);
            constants.typed("active", Boolean.class, true);
            new Cases<>(em, SampleValueEntity.class).typed("intValue", int.class, 2);
            var keys = new Cases<>(em, KeysetTypeEntity.class);
            keys.typed("tie", Integer.class, 2);
            keys.typed("amount", BigDecimal.class, new BigDecimal("0.0074"));
            keys.typed("token", UUID.class, new UUID(0, 2));
            var dates = new Cases<>(em, RequestDates.class);
            var sample = em.find(RequestDates.class, 2L);
            dates.typed("born", LocalDate.class, sample.born);
            dates.typed("logged", LocalDateTime.class, sample.logged);
            dates.typed("updated", Instant.class, sample.updated);
            dates.typed("shipped", OffsetDateTime.class, sample.shipped.withOffsetSameInstant(ZoneOffset.ofHours(7)));
        }
    }

    @TckTest
    void ac_gql_11_each_conjunct_excludes_its_own_row_and_commas_stay_literal(TckDatabase db) {
        transaction(recording(db), em -> {
            em.createNativeQuery("update constant_rows set label = 'a,b' where id in (1,5,6)").executeUpdate();
            em.createNativeQuery("update constant_rows set label = 'a' where id = 3").executeUpdate();
            var rows = new Cases<>(em, ConstantRowEntity.class);
            var state = rows.column("state", ConstantStatus.class);
            var active = rows.column("active", Boolean.class);
            var label = rows.column("label", String.class);
            var index = FieldIndex.builder(Key.class).select(state, active, label, rows.id).build();
            var binder = RequestFilters.over(index, ValueConverter.standard()).reserving("label");
            var states = List.of(ConstantStatus.PENDING, ConstantStatus.CLOSED);
            var allowed = Map.of("state", Map.of("in", states));
            var enabled = Map.of("active", Map.of("eq", true));
            var literal = Map.of("label", Map.of("eq", "a,b"));
            var all = binder.bindValues(Map.of("and", List.of(allowed, enabled, literal)));
            var expected = rows.rows(f -> f.in(state, states).eq(active, true).eq(label, "a,b"));
            assertThat(rows.rows(f -> f.apply(all))).isEqualTo(expected).containsExactly(new Key(1L));
            assertThat(rows.rows(binder.bindValues(Map.of("and", List.of(enabled, literal)))))
                    .containsExactly(new Key(1L), new Key(6L));
            assertThat(rows.rows(binder.bindValues(Map.of("and", List.of(allowed, literal)))))
                    .containsExactly(new Key(1L), new Key(5L));
            assertThat(rows.rows(binder.bindValues(Map.of("and", List.of(allowed, enabled)))))
                    .containsExactly(new Key(1L), new Key(3L));
            assertThat(rows.rows(binder.bindValues(Map.of("label", Map.of("in", List.of("a,b"))))))
                    .containsExactly(new Key(1L), new Key(5L), new Key(6L));
            assertThat(rows.rows(binder.bindValues(Map.of("id", Map.of("gte", 2, "lt", 6L),
                    "label", Map.of("like", ","))))).containsExactly(new Key(5L));
            assertThat(rows.rows(binder.bindValues(Map.of("id", Map.of("ne", 1, "lte", 4, "notIn", List.of(2, 4))))))
                    .containsExactly(new Key(3L));
            assertThat(rows.rows(binder.bindValues(Map.of("active", Map.of("isNull", false)))))
                    .containsExactly(new Key(1L), new Key(2L), new Key(3L), new Key(5L), new Key(6L));
            assertThat(rows.rows(binder.bindValues(Map.of("active", Map.of("isNull", true)))))
                    .containsExactly(new Key(4L));
        });
    }

    record Item(Integer tenant, Integer number) {}

    @TckTest
    void ac_gql_12_or_in_both_orders_and_not_stay_inside_the_tenant_for_list_and_count(TckDatabase db) {
        var root = TableField.root(CompositeKeyItemEntity.class);
        var tenant = ColumnField.of(Item.class, root, "tenantId", Integer.class).named("tenant");
        var number = ColumnField.of(Item.class, root, "itemNo", Integer.class).named("number");
        var index = FieldIndex.builder(Item.class).select(tenant, number).build().only(List.of("number"));
        var binder = RequestFilters.over(index, ValueConverter.standard());
        var items = ModelQuery.builder(root, row -> new Item(row.get(tenant), row.get(number)))
                .select(SelectSet.of(tenant, number)).primaryKey(PrimaryKey.composite(tenant, number))
                .orderBy(number.asc());
        var one = Map.of("number", Map.of("eq", 1));
        var two = Map.of("number", Map.of("eq", 2));
        transaction(recording(db), em -> {
            var executor = executor(em, CompositeKeyItemEntity.class);
            for (var input : List.of(Map.of("or", List.of(one, two)), Map.of("or", List.of(two, one)),
                    Map.of("not", Map.of("number", Map.of("gt", 2))))) {
                var client = binder.bindValues(input);
                var query = items.where(f -> f.eq(tenant, 1).apply(client)).build();
                assertThat(executor.list(query, Limit.unlimited())).containsExactly(new Item(1, 1), new Item(1, 2));
                assertThat(executor.count(query)).isEqualTo(2L);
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

        <C> void typed(String path, Class<C> valueType, C value) {
            var field = column(path, valueType);
            var binder = RequestFilters.over(FieldIndex.builder(Key.class).select(field).build(),
                    ValueConverter.standard());
            var expected = rows(f -> f.eq(field, value));
            var actual = rows(binder.bindValues(Map.of(path, Map.of("eq", value))));
            assertThat(actual).as("%s", path).isNotEmpty().isEqualTo(expected);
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
