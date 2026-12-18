package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.LikeMode;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.RequestFilters.ValueConverter;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.hibernate.SessionFactory;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Request fragments and their typed equivalents on H2 (R-FLT-30, R-FLT-31). */
class RequestFiltersExecutionTest {
    enum Status { OPEN, CLOSED }

    @Entity
    public static class RequestRow {
        @Id Long id;
        String label;
        Status status;
        int total;
        Integer units;
        BigDecimal price;
        Boolean active;
        UUID token;
        LocalDate placed;
        LocalDateTime created;
        Instant updated;
        OffsetDateTime shipped;

        protected RequestRow() {}

        RequestRow(int n, String label) {
            id = (long) n;
            this.label = label;
            status = n == 1 ? Status.OPEN : Status.CLOSED;
            total = n * 10;
            units = n == 3 ? null : n;
            price = BigDecimal.valueOf(n, 1);
            active = n == 1;
            token = new UUID(0, n);
            placed = LocalDate.of(2025, 1, n);
            created = placed.atTime(12, 0);
            shipped = created.atOffset(java.time.ZoneOffset.UTC);
            updated = shipped.toInstant();
        }
    }

    record Row(Long id) {}

    private static final TableField<RequestRow, RequestRow> ROOT = TableField.root(RequestRow.class);
    private static final ColumnField<Row, RequestRow, Long> ID = column("id", Long.class);
    private static final List<String> SQL = new ArrayList<>();
    private static SessionFactory sessions;

    private static <C> ColumnField<Row, RequestRow, C> column(String name, Class<C> type) {
        return ColumnField.of(Row.class, ROOT, name, type).named(name);
    }

    @BeforeAll
    static void seed() {
        sessions = new Configuration().addAnnotatedClass(RequestRow.class)
                .buildSessionFactory(new StandardServiceRegistryBuilder()
                        .applySetting(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:request-filters")
                        .applySetting(AvailableSettings.JAKARTA_JDBC_USER, "sa")
                        .applySetting(AvailableSettings.HBM2DDL_AUTO, "create-drop")
                        .applySetting(AvailableSettings.STATEMENT_INSPECTOR, (StatementInspector) sql -> {
                            SQL.add(sql);
                            return sql;
                        }).build());
        try (EntityManager em = sessions.createEntityManager()) {
            em.getTransaction().begin();
            em.persist(new RequestRow(1, "beforeann%_after"));
            em.persist(new RequestRow(2, "ann%X"));
            em.persist(new RequestRow(3, "annX_"));
            em.getTransaction().commit();
        }
    }

    @AfterAll
    static void close() {
        sessions.close();
    }

    private List<Row> rows(UnaryOperator<Filters<Row>> fragment) {
        ModelQuery<RequestRow, ?, Row> query = ModelQuery.builder(ROOT, r -> new Row(r.get(ID)))
                .select(SelectSet.of(ID)).where(f -> f.apply(fragment)).build();
        try (EntityManager em = sessions.createEntityManager()) {
            SQL.clear();
            return ModelQueryExecutor.create(em, RequestRow.class, ModelQueryConfig.defaults())
                    .list(query, Limit.unlimited());
        }
    }

    @Test
    void ac_flt_40_bound_operators_match_typed_rows_and_sql() {
        var sample = new RequestRow(2, "ann%X");
        check(ID, sample.id);
        check(column("label", String.class), sample.label);
        check(column("status", Status.class), sample.status);
        check(column("total", int.class), sample.total);
        check(column("units", Integer.class), sample.units);
        check(column("price", BigDecimal.class), sample.price);
        check(column("active", Boolean.class), sample.active);
        check(column("token", UUID.class), sample.token);
        check(column("placed", LocalDate.class), sample.placed);
        check(column("created", LocalDateTime.class), sample.created);
        check(column("updated", Instant.class), sample.updated);
        check(column("shipped", OffsetDateTime.class), sample.shipped);
    }

    private <C extends Comparable<? super C>> void check(ColumnField<Row, RequestRow, C> field, C value) {
        var binder = RequestFilters.over(
                FieldIndex.builder(Row.class).select(field).build(), ValueConverter.standard());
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

    private void compare(RequestFilters<Row> binder, String key, String raw, UnaryOperator<Filters<Row>> typed) {
        var expected = rows(typed);
        var sql = List.copyOf(SQL);
        assertThat(rows(binder.bind(Map.of(key, List.of(raw))))).as(key).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(SQL).as(key).isNotEmpty().isEqualTo(sql);
    }

    @Test
    void ac_flt_41_like_escapes_both_wildcards_and_ranges_coexist_with_dotted_names() {
        var name = column("label", String.class).named("customer.name");
        var index = FieldIndex.builder(Row.class).select(name, column("total", int.class),
                column("units", Integer.class).named("total.gte")).build();
        var binder = RequestFilters.over(index, ValueConverter.standard());
        compare(binder, "customer.name[like]", "ann%_", f -> f.like(name, "ann%_", LikeMode.CONTAINS));
        assertThat(rows(binder.bind(Map.of("customer.name[like]", List.of("ann%_"))))).containsExactly(new Row(1L));
        assertThat(rows(binder.bind(Map.of("total[gte]", List.of("10"), "total.gte", List.of("2")))))
                .containsExactly(new Row(2L));
        assertThat(rows(binder.bind(Map.of("total[gte]", List.of("30"), "total.gte", List.of("2"))))).isEmpty();
    }

    @Test
    void ac_gql_11_allowed_fields_take_precedence_over_group_names() {
        for (String name : List.of("or", "and", "not")) {
            var flag = column("active", Boolean.class).named(name);
            var index = FieldIndex.builder(Row.class).select(ID, flag).build();
            var binder = RequestFilters.over(index, ValueConverter.standard());
            assertThat(rows(binder.bindValues(Map.of(name, Map.of("eq", true))))).containsExactly(new Row(1L));
            var group = List.of(Map.of("id", Map.of("eq", 1L)));
            var error = assertThrows(ModelQueryDefinitionException.class, () -> binder.bindValues(Map.of(name, group)));
            assertThat(error.code()).isEqualTo(MqCode.MQ1319);
        }
    }

    @Test
    void ac_gql_11_or_is_a_group_when_absent_or_excluded() {
        var flag = column("active", Boolean.class).named("or");
        var excluded = FieldIndex.builder(Row.class).select(ID, flag).build().only(List.of("id"));
        var absent = FieldIndex.builder(Row.class).select(ID).build();
        var group = List.of(Map.of("id", Map.of("eq", 1L)), Map.of("id", Map.of("eq", 3L)));
        for (var index : List.of(excluded, absent)) {
            var binder = RequestFilters.over(index, ValueConverter.standard());
            assertThat(rows(binder.bindValues(Map.of("or", group))))
                    .containsExactlyInAnyOrder(new Row(1L), new Row(3L));
        }
    }

    @Test
    void ac_flt_43_standard_and_custom_conversion_without_spring() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("org.springframework.core.SpringVersion"));
        var index = FieldIndex.builder(Row.class).select(ID, column("total", int.class)).build();
        var standard = RequestFilters.over(index, ValueConverter.standard());
        var custom = RequestFilters.over(index, (raw, type) -> {
            assertThat(type).isEqualTo(Integer.class);
            return Integer.valueOf(raw, 16);
        });
        assertThat(rows(custom.bind(Map.of("total", List.of("a"))))).containsExactly(new Row(1L));
        for (var values : List.of(List.of("1", "3"), List.of("1,3"))) {
            for (String key : List.of("id", "id[eq]", "id[in]")) {
                assertThat(rows(standard.bind(Map.of(key, values)))).as("%s %s", key, values)
                        .containsExactlyInAnyOrder(new Row(1L), new Row(3L));
            }
            for (String key : List.of("id[ne]", "id[notIn]")) {
                assertThat(rows(standard.bind(Map.of(key, values)))).as("%s %s", key, values)
                        .containsExactly(new Row(2L));
            }
        }
    }
}
