package com.rey.modelquery.tck.flt;

import static com.rey.modelquery.tck.flt.IsolatedFilterTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.spring.data.SpringFilters;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class SpringFiltersTest {

    private static <E> UnaryOperator<Filters<Key>> specification(TableField<E, E> table,
            BiFunction<Root<E>, CriteriaBuilder, Predicate> test) {
        return SpringFilters.spec(LABEL, table, (r, q, cb) -> test.apply(r, cb));
    }

    @TckTest
    void ac_agg_22_default_label_specifications_keep_both_counts(TckDatabase db) {
        record Counts(Long all, Long none) {}
        var id = ColumnField.of(Counts.class, ORDERS, "id", Long.class);
        var all = SubSelect.of(id).where(SpringFilters.spec(ORDERS, (r, q, cb) -> cb.conjunction()));
        var none = SubSelect.of(id).where(SpringFilters.spec(ORDERS, (r, q, cb) -> cb.disjunction()));
        assertThat(all.conditions()).isEqualTo(none.conditions());
        var first = Agg.count(id).filter(f -> f.in(id, all));
        var second = Agg.count(id).filter(f -> f.in(id, none));
        var query = ModelQuery.builder(ORDERS, row -> new Counts(row.get(first), row.get(second)))
                .select(SelectSet.of(first, second)).where(f -> f.lte(id, 2L)).build();
        transaction(JoinTestSupport.dataSource(db), em -> assertThat(executor(em, OrderEntity.class)
                .list(query, Limit.unlimited())).containsExactly(new Counts(2L, 0L)));
    }

    @Test
    void ac_spr_29_root_error_names_both_adapters() {
        assertThat(MqCode.MQ1316.defaultMessage()).contains("Wrapped and direct filters", "own entity root",
                "supported render site");
    }

    @Test
    void ac_spr_23_default_label_describes_the_root() {
        var query = filtered(SpringFilters.spec(ORDERS, (r, q, cb) -> cb.conjunction())).build();
        assertThat(query.conditions().where().get(1).label()).contains("spring-specification:root OrderEntity");
    }

    @TckTest
    void ac_spr_23_plural_specification_matches_exists(TckDatabase db) {
        var plural = specification(ORDERS, (r, cb) -> cb.gt(r.join("items").get("quantity"), 7));
        readRoutes(db, plural, "spring-specification:" + LABEL);
        groupedRoutes(db, plural);
    }

    @TckTest
    void ac_spr_24_specification_join_shapes(TckDatabase db) {
        joinShapes(db, SpringFiltersTest::specification);
    }

    @TckTest
    void ac_spr_25_specification_preserves_the_other_operand(TckDatabase db) {
        orOperands(db, SpringFiltersTest::specification);
    }

    @TckTest
    void ac_spr_29_direct_uses_the_statement_root(TckDatabase db) {
        var query = filtered(SpringFilters.direct(LABEL, ORDERS, (r, q, cb) -> cb.equal(r.get("id"), 1L))).build();
        var sql = SqlSnapshots.assertMatches(db, "spr-29-direct", ds -> transaction(ds, em ->
                assertThat(executor(em, OrderEntity.class).list(query, Limit.unlimited()))
                        .containsExactly(new Key(1L))));
        assertThat(sql).singleElement().asString().doesNotContainIgnoringCase("exists");
    }

    @Test
    void ac_spr_29_validates_labels_before_prefixing() {
        for (String label : new String[] {null, "", " "}) {
            rejected(MqCode.MQ1301, () ->
                    filtered(SpringFilters.spec(label, ORDERS, (r, q, cb) -> cb.conjunction())));
            rejected(MqCode.MQ1301, () ->
                    filtered(SpringFilters.direct(label, ORDERS, (r, q, cb) -> cb.conjunction())));
        }
    }

    @TckTest
    void ac_spr_29_refuses_join_fields_and_null_predicates(TckDatabase db) {
        TableField<OrderEntity, OrderEntity> join = TableField.join(ORDERS, "other", JoinType.INNER);
        rejected(MqCode.MQ1316, () -> filtered(SpringFilters.spec(LABEL, join, (r, q, cb) -> cb.conjunction())));
        transaction(JoinTestSupport.dataSource(db), em -> {
            var executor = executor(em, OrderEntity.class);
            var bad = filtered(SpringFilters.direct(LABEL, join, (r, q, cb) -> cb.conjunction())).build();
            rejected(MqCode.MQ1316, () -> executor.list(bad, Limit.unlimited()));
            var direct = filtered(SpringFilters.direct(LABEL, ORDERS, (r, q, cb) -> null)).build();
            var wrapped = filtered(SpringFilters.spec(LABEL, ORDERS, (r, q, cb) -> null)).build();
            rejected(MqCode.MQ1305, () -> executor.list(direct, Limit.unlimited()));
            rejected(MqCode.MQ1305, () -> executor.list(wrapped, Limit.unlimited()));
        });
    }

    @TckTest
    void ac_spr_23_distinct_fails_inside_the_specification(TckDatabase db) {
        transaction(JoinTestSupport.dataSource(db), em -> {
            var query = filtered(SpringFilters.spec(ORDERS, (r, q, cb) -> {
                q.distinct(true);
                return cb.conjunction();
            })).build();
            assertThatThrownBy(() -> executor(em, OrderEntity.class).list(query, Limit.unlimited()))
                    .isInstanceOf(NullPointerException.class)
                    .satisfies(e -> assertThat(e.getStackTrace()[0].getClassName()).isEqualTo(getClass().getName()));
        });
    }
}
