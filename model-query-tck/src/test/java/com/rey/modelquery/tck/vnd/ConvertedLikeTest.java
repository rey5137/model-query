package com.rey.modelquery.tck.vnd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.AggregateField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Correlated;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.ExpressionField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Having;
import com.rey.modelquery.core.LikeMode;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.OperandBinder;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.hibernate.HibernateOperators;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.flt.OperatorProviderSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.harness.TckVendor;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Converter;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.ParameterExpression;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.SessionFactory;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Assumptions;

/**
 * What a JPA {@code @Convert} on a {@code String} attribute does to a pattern, on both lines and Tier 1: Hibernate
 * runs the attribute's {@code AttributeConverter} on {@code like}'s and {@code ilike}'s finished pattern, and on an
 * ignore-case filter's value through the binder's parameter under {@code lower(?)}, while a plain column and a run
 * without a binder keep the value lowered in Java (spec api/12 R-FLT-06, R-FLT-07, R-FLT-21, D-171, D-177; TCK
 * AC-FLT-21, AC-FLT-33, AC-FLT-34). An operand beside a nested expression over a converted column binds through it too
 * (R-COL-18, D-402; TCK AC-FLT-49).
 */
class ConvertedLikeTest {

    /** Stores {@code SKU:<code>}, as a prefixing converter of the attribute's own type. */
    static final class SkuPrefix implements AttributeConverter<String, String> {
        @Override
        public String convertToDatabaseColumn(String code) {
            return code == null ? null : "SKU:" + code;
        }

        @Override
        public String convertToEntityAttribute(String column) {
            return column == null ? null : column.substring(4);
        }
    }

    /** Stores {@code AUTO:<code>}, applied to every {@code String} attribute of its factory, no {@code @Convert}. */
    @Converter(autoApply = true)
    static final class AutoPrefix implements AttributeConverter<String, String> {
        @Override
        public String convertToDatabaseColumn(String code) {
            return code == null ? null : "AUTO:" + code;
        }

        @Override
        public String convertToEntityAttribute(String column) {
            return column == null ? null : column.substring(5);
        }
    }

    /** A {@code Boolean} stored as {@code 'Y'} or {@code 'N'}. */
    static final class YesNo implements AttributeConverter<Boolean, String> {
        @Override
        public String convertToDatabaseColumn(Boolean flag) {
            return flag == null ? null : flag ? "Y" : "N";
        }

        @Override
        public Boolean convertToEntityAttribute(String column) {
            return column == null ? null : column.equals("Y");
        }
    }

    /** A number stored 1000 higher. */
    static final class Offset implements AttributeConverter<Integer, Integer> {
        @Override
        public Integer convertToDatabaseColumn(Integer number) {
            return number == null ? null : number + 1000;
        }

        @Override
        public Integer convertToEntityAttribute(Integer column) {
            return column == null ? null : column - 1000;
        }
    }

    /** An amount stored 100 higher. */
    static final class Markup implements AttributeConverter<BigDecimal, BigDecimal> {
        @Override
        public BigDecimal convertToDatabaseColumn(BigDecimal amount) {
            return amount == null ? null : amount.add(BigDecimal.valueOf(100));
        }

        @Override
        public BigDecimal convertToEntityAttribute(BigDecimal column) {
            return column == null ? null : column.subtract(BigDecimal.valueOf(100));
        }
    }

    @Embeddable
    static class Tag {
        @Convert(converter = SkuPrefix.class)
        @Column(name = "tag_code")
        String tagCode;
    }

    @Entity
    @Table(name = "converted_like_rows")
    static class ConvertedLikeRow {
        @Id
        Long id;

        @Convert(converter = SkuPrefix.class)
        @Column(name = "code")
        String code;

        @Column(name = "grp")
        String group;

        @Embedded
        Tag tag;

        @ManyToOne
        ConvertedLikeRow parent;

        @Convert(converter = YesNo.class)
        @Column(name = "flag")
        Boolean flag;

        @Convert(converter = Offset.class)
        @Column(name = "qty")
        Integer quantity;

        @Column(name = "vip")
        Boolean vip;

        @Convert(converter = Markup.class)
        @Column(name = "price")
        BigDecimal price;

        @Column(name = "token")
        UUID token;

        ConvertedLikeRow() {}

        ConvertedLikeRow(long id, String code, String group, String tag, ConvertedLikeRow parent) {
            this.id = id;
            this.code = code;
            this.group = group;
            this.tag = new Tag();
            this.tag.tagCode = tag;
            this.parent = parent;
            // Odd rows are flagged, VIP and hold the first token; the quantity is the id.
            this.flag = id % 2 == 1;
            this.vip = id % 2 == 1;
            this.quantity = (int) id;
            this.price = BigDecimal.valueOf(id);
            this.token = id % 2 == 1 ? FIRST_TOKEN : SECOND_TOKEN;
        }
    }

    /** A {@code String} attribute the factory's auto-applied {@link AutoPrefix} converts. */
    @Entity
    @Table(name = "converted_like_auto_rows")
    static class AutoRow {
        @Id
        Long id;

        String code;

        AutoRow() {}

        AutoRow(long id, String code) {
            this.id = id;
            this.code = code;
        }
    }

    static final UUID FIRST_TOKEN = new UUID(0, 1);
    static final UUID SECOND_TOKEN = new UUID(0, 2);

    record R(Long id) {}

    static final TableField<ConvertedLikeRow, ConvertedLikeRow> ROWS = TableField.root(ConvertedLikeRow.class);
    static final TableField<ConvertedLikeRow, ConvertedLikeRow> PARENT = TableField.join(ROWS, "parent", JoinType.LEFT);
    static final ColumnField<R, ConvertedLikeRow, Long> ID = ColumnField.of(R.class, ROWS, "id", Long.class);
    static final ColumnField<R, ConvertedLikeRow, String> CODE = ColumnField.of(R.class, ROWS, "code", String.class);
    static final ColumnField<R, ConvertedLikeRow, String> GROUP = ColumnField.of(R.class, ROWS, "group", String.class);
    static final ColumnField<R, ConvertedLikeRow, String> TAG =
            ColumnField.of(R.class, ROWS, "tag.tagCode", String.class);
    static final ColumnField<R, ConvertedLikeRow, String> PARENT_CODE =
            ColumnField.of(R.class, PARENT, "code", String.class);
    static final ModelQuery.Builder<ConvertedLikeRow, Object, R> QUERY =
            ModelQuery.builder(ROWS, row -> new R(row.get(ID))).select(SelectSet.of(ID)).orderBy(ID.asc());

    static final ColumnField<R, ConvertedLikeRow, Boolean> FLAG =
            ColumnField.of(R.class, ROWS, "flag", Boolean.class);
    static final ColumnField<R, ConvertedLikeRow, Integer> QUANTITY =
            ColumnField.of(R.class, ROWS, "quantity", Integer.class);
    static final ColumnField<R, ConvertedLikeRow, Boolean> VIP =
            ColumnField.of(R.class, ROWS, "vip", Boolean.class);
    static final ColumnField<R, ConvertedLikeRow, BigDecimal> PRICE =
            ColumnField.of(R.class, ROWS, "price", BigDecimal.class);
    static final ColumnField<R, ConvertedLikeRow, UUID> TOKEN =
            ColumnField.of(R.class, ROWS, "token", UUID.class);

    /** A group of rows with the least and the greatest of its converted codes. */
    record G(String group, String low, String high) {}

    static final ColumnField<G, ConvertedLikeRow, String> G_GROUP =
            ColumnField.of(G.class, ROWS, "group", String.class);
    static final AggregateField<G, String> LOW = Agg.min(ColumnField.of(G.class, ROWS, "code", String.class));
    static final AggregateField<G, String> HIGH = Agg.max(ColumnField.of(G.class, ROWS, "code", String.class));

    static final OrderedColumnField<G, ConvertedLikeRow, String> G_CODE =
            ColumnField.of(G.class, ROWS, "code", String.class);
    static final ColumnField<G, ConvertedLikeRow, Integer> G_QUANTITY =
            ColumnField.of(G.class, ROWS, "quantity", Integer.class);

    static final TableField<AutoRow, AutoRow> AUTO_ROWS = TableField.root(AutoRow.class);
    static final ColumnField<R, AutoRow, Long> AUTO_ID = ColumnField.of(R.class, AUTO_ROWS, "id", Long.class);
    static final ColumnField<R, AutoRow, String> AUTO_CODE =
            ColumnField.of(R.class, AUTO_ROWS, "code", String.class);

    /** One statement's rows (ids, or groups), the values it bound and its SQL. */
    record Run(List<?> ids, List<Object> bound, String sql) {

        /** The pattern the statement compared with: its one bound value, or its inlined literal. */
        String pattern() {
            if (!bound.isEmpty()) {
                assertThat(bound).hasSize(1);
                return (String) bound.get(0);
            }
            int start = sql.indexOf("like '") + "like '".length();
            return sql.substring(start, sql.indexOf('\'', start));
        }
    }

    @TckTest
    void ac_flt_21_a_convert_attribute_converts_like_ilike_and_like_ignore_case_patterns(TckDatabase db) {
        for (String handling : List.of("bind", "inline")) {
            List<Run> runs = new ArrayList<>();
            run(db, handling, runs, f -> f.like(CODE, "a12", LikeMode.EXACT));
            run(db, handling, runs, f -> f.like(CODE, "12", LikeMode.STARTS_WITH));
            run(db, handling, runs, f -> f.like(CODE, "12", LikeMode.CONTAINS));
            // The finished pattern goes through the converter, so a prefix lands before the wildcards: under either
            // value handling a like's value, and an ilike's parameter (D-170), is the converted pattern.
            assertThat(runs).as(handling).extracting(Run::ids).containsExactly(List.of(1L), List.of(2L),
                    List.of(1L, 2L));
            assertThat(runs).as(handling).extracting(Run::pattern).containsExactly("SKU:a12", "SKU:12%", "SKU:%12%");
            // A parameter under inline value handling too, the binder's, typed by the column (R-FLT-08, D-177).
            assertThat(runs).as(handling).allSatisfy(run -> assertThat(run.bound()).hasSize(1));
            // likeIgnoreCase's pattern goes through the binder's parameter, never inlined, under lower(?) (D-177).
            List<Run> ignoreCase = new ArrayList<>();
            run(db, handling, ignoreCase, f -> f.likeIgnoreCase(CODE, "A12", LikeMode.EXACT));
            run(db, handling, ignoreCase, f -> f.likeIgnoreCase(CODE, "12", LikeMode.STARTS_WITH));
            assertThat(ignoreCase).as(handling).extracting(Run::ids).containsExactly(List.of(1L), List.of(2L));
            assertThat(ignoreCase).as(handling).extracting(Run::bound)
                    .containsExactly(List.of("SKU:A12"), List.of("SKU:12%"));
            if (db.vendor() != TckVendor.MYSQL) {
                List<Run> ilike = new ArrayList<>();
                run(db, handling, ilike, f -> f.op(HibernateOperators.ilike(LikeMode.EXACT), CODE, "A12"));
                run(db, handling, ilike, f -> f.op(HibernateOperators.ilike(LikeMode.STARTS_WITH), CODE, "12"));
                assertThat(ilike).as(handling).extracting(Run::ids).containsExactly(List.of(1L), List.of(2L));
                assertThat(ilike).as(handling).extracting(Run::bound)
                        .containsExactly(List.of("SKU:A12"), List.of("SKU:12%"));
            }
        }
    }

    @TckTest
    void ac_flt_33_ignore_case_filters_over_a_convert_attribute_bind_through_the_converter_and_fold_both_sides(
            TckDatabase db) {
        for (String handling : List.of("bind", "inline")) {
            List<Run> runs = new ArrayList<>();
            run(db, handling, runs, f -> f.eqIgnoreCase(CODE, "A12"));
            run(db, handling, runs, f -> f.likeIgnoreCase(CODE, "A12", LikeMode.EXACT));
            run(db, handling, runs, f -> f.likeIgnoreCase(CODE, "12B", LikeMode.STARTS_WITH));
            run(db, handling, runs, f -> f.likeIgnoreCase(CODE, "2B", LikeMode.CONTAINS));
            run(db, handling, runs, f -> f.likeIgnoreCase(CODE, "B7", LikeMode.ENDS_WITH));
            // Escaped before the converter: only Q_1 holds a literal underscore, where a bare _ would match every row.
            run(db, handling, runs, f -> f.likeIgnoreCase(CODE, "_", LikeMode.CONTAINS));
            // Through a join, and through an embeddable.
            run(db, handling, runs, f -> f.eqIgnoreCase(PARENT_CODE, "A12"));
            run(db, handling, runs, f -> f.likeIgnoreCase(PARENT_CODE, "12B", LikeMode.EXACT));
            run(db, handling, runs, f -> f.eqIgnoreCase(TAG, "t1"));
            run(db, handling, runs, f -> f.likeIgnoreCase(TAG, "t3", LikeMode.ENDS_WITH));
            assertThat(runs).as(handling).extracting(Run::ids).containsExactly(List.of(1L), List.of(1L),
                    List.of(2L), List.of(2L), List.of(5L), List.of(4L), List.of(2L, 5L), List.of(3L), List.of(1L),
                    List.of(3L));
            // The value, or its pattern, unlowered and converted: a parameter even under inline handling (D-170).
            assertThat(runs).as(handling).extracting(Run::bound).containsExactly(List.of("SKU:A12"),
                    List.of("SKU:A12"), List.of("SKU:12B%"), List.of("SKU:%2B%"), List.of("SKU:%B7"),
                    List.of("SKU:%\\_%"), List.of("SKU:A12"), List.of("SKU:12B"), List.of("SKU:t1"),
                    List.of("SKU:%t3"));
            assertThat(runs).as(handling).allSatisfy(run -> assertThat(run.sql()).contains("lower(?)"));
            if (handling.equals("bind")) {
                SqlSnapshots.assertMatches(db, "flt-33-converted-ignore-case", runs.stream().map(Run::sql).toList());
            }
        }
    }

    @TckTest
    void ac_flt_33_having_ignore_case_over_min_and_max_of_a_convert_attribute_binds_through_the_converter(
            TckDatabase db) {
        for (String handling : List.of("bind", "inline")) {
            List<Run> runs = new ArrayList<>();
            group(db, handling, runs, h -> h.eqIgnoreCase(HIGH, "B7"));
            group(db, handling, runs, h -> h.likeIgnoreCase(LOW, "12B", LikeMode.EXACT));
            group(db, handling, runs, h -> h.likeIgnoreCase(LOW, "A", LikeMode.STARTS_WITH));
            group(db, handling, runs, h -> h.likeIgnoreCase(HIGH, "X", LikeMode.ENDS_WITH));
            assertThat(runs).as(handling).extracting(Run::ids).containsExactly(List.of("g1"), List.of("g2"),
                    List.of("g1"), List.of("g2"));
            assertThat(runs).as(handling).extracting(Run::bound).containsExactly(List.of("SKU:B7"),
                    List.of("SKU:12B"), List.of("SKU:A%"), List.of("SKU:%X"));
            assertThat(runs).as(handling).allSatisfy(run -> assertThat(run.sql()).contains("lower(?)"));
        }
    }

    @TckTest
    void ac_flt_33_ignore_case_filters_over_an_auto_applied_converter_bind_through_it(TckDatabase db) {
        for (String handling : List.of("bind", "inline")) {
            List<Run> runs = new ArrayList<>();
            auto(db, handling, runs, f -> f.eqIgnoreCase(AUTO_CODE, "A12"));
            auto(db, handling, runs, f -> f.likeIgnoreCase(AUTO_CODE, "12B", LikeMode.STARTS_WITH));
            assertThat(runs).as(handling).extracting(Run::ids).containsExactly(List.of(1L), List.of(2L));
            assertThat(runs).as(handling).extracting(Run::bound)
                    .containsExactly(List.of("AUTO:A12"), List.of("AUTO:12B%"));
        }
    }

    @TckTest
    void ac_flt_34_a_plain_column_and_a_run_without_a_binder_keep_the_value_lowered_in_java(TckDatabase db) {
        for (String handling : List.of("bind", "inline")) {
            List<Run> runs = new ArrayList<>();
            run(db, handling, runs, f -> f.eqIgnoreCase(GROUP, "G1"));
            run(db, handling, runs, f -> f.likeIgnoreCase(GROUP, "G", LikeMode.STARTS_WITH));
            // Without a binder a @Convert attribute keeps R-FLT-07's limitation: the lowered value never meets the
            // stored SKU: prefix, so a12 and 12b are missed without an error.
            OperatorProviderSupport.serving(feature -> false, null, () -> {
                run(db, handling, runs, f -> f.eqIgnoreCase(CODE, "A12"));
                run(db, handling, runs, f -> f.likeIgnoreCase(CODE, "A12", LikeMode.EXACT));
                run(db, handling, runs, f -> f.likeIgnoreCase(CODE, "12B", LikeMode.STARTS_WITH));
            });
            assertThat(runs).as(handling).extracting(Run::ids).containsExactly(List.of(1L, 5L),
                    List.of(1L, 2L, 3L, 4L, 5L), List.of(), List.of(), List.of());
            assertThat(runs).as(handling).allSatisfy(run -> assertThat(run.sql()).doesNotContain("lower(?)"));
            // Bound under inline value handling too: the binder's parameter, or with none a String's (R-FLT-08).
            assertThat(runs).as(handling).extracting(Run::bound).containsExactly(List.of("g1"), List.of("g%"),
                    List.of("a12"), List.of("a12"), List.of("12b%"));
            if (handling.equals("bind")) {
                SqlSnapshots.assertMatches(db, "flt-34-unconverted-ignore-case",
                        runs.stream().map(Run::sql).toList());
            }
        }
    }

    @TckTest
    void ac_flt_24_regex_match_pattern_is_never_converted_by_a_convert_attribute_d174(TckDatabase db) {
        Assumptions.assumeTrue(db.vendor() == TckVendor.POSTGRESQL, "only PostgreSQL has REGEX_MATCH");
        for (String handling : List.of("bind", "inline")) {
            List<Run> runs = new ArrayList<>();
            // SkuPrefix would turn the pattern into "SKU:^SKU:a", which matches nothing; the raw one meets the
            // stored SKU:a12 and SKU:12b.
            run(db, handling, runs, f -> f.op(HibernateOperators.regexMatch(), CODE, "^SKU:(a12|12b)$"));
            run(db, handling, runs, f -> f.op(HibernateOperators.regexMatch(), CODE, "^SKU:a"));
            run(db, handling, runs, f -> f.op(HibernateOperators.regexMatch(), CODE, "^a"));
            assertThat(runs).as(handling).extracting(Run::ids)
                    .containsExactly(List.of(1L, 2L), List.of(1L), List.of());
        }
    }

    @TckTest
    void ac_flt_49_a_raw_operand_beside_a_nested_expression_over_a_converted_string_binds_through_it(TckDatabase db) {
        List<Run> expected = assertSameAsBound(db, List.of(
                f -> f.isNotNull(Expr.nullIf(Expr.nullIf(CODE, "zz"), "a12")),
                f -> f.isNotNull(Expr.nullIf(Expr.coalesce(CODE, "zz"), "a12")),
                f -> f.isNotNull(Expr.nullIf(Expr.coalesce(PARENT_CODE, CODE), "a12")),
                f -> f.isNull(Expr.nullIf(Expr.coalesce(Expr.nullIf(CODE, "zz"), "a12"), "a12")),
                f -> f.isNotNull(Expr.concat(Expr.coalesce(CODE, "zz"), "y")),
                f -> f.isNotNull(Expr.concat("y", Expr.concat("x", CODE)))));
        assertThat(expected).first().satisfies(run -> assertThat(run.ids()).isEqualTo(List.of(2L, 3L, 4L, 5L)));
    }

    @TckTest
    void ac_flt_49_a_raw_operand_beside_a_nested_expression_over_other_types_binds_as_its_column(TckDatabase db) {
        assertSameAsBound(db, List.of(
                f -> f.isNull(Expr.nullIf(Expr.coalesce(Expr.nullIf(FLAG, false), true), true)),
                f -> f.isNull(Expr.nullIf(Expr.coalesce(Expr.nullIf(VIP, false), true), true)),
                f -> f.isNull(Expr.nullIf(Expr.coalesce(Expr.nullIf(TOKEN, FIRST_TOKEN), SECOND_TOKEN), SECOND_TOKEN)),
                f -> f.isNull(Expr.nullIf(Expr.coalesce(Expr.nullIf(QUANTITY, 1), 2), 2)),
                f -> f.isNotNull(Expr.coalesce(Expr.plus(QUANTITY, 1), 2)),
                f -> f.isNotNull(Expr.plus(Expr.coalesce(QUANTITY, 1), 2))));
        // The scale is definition text: a bind by default and a literal inline, and the values beside it convert.
        assertRounded(db, f -> f.isNull(Expr.nullIf(Expr.round(PRICE, 1), BigDecimal.valueOf(2))), "[102]");
    }

    private static void assertRounded(TckDatabase db, UnaryOperator<Filters<R>> shape, String bound) {
        List<Run> expected = new ArrayList<>();
        List<Run> actual = new ArrayList<>();
        run(db, "bind", expected, shape);
        run(db, "inline", actual, shape);
        assertThat(actual.get(0).ids()).isNotEmpty().isEqualTo(expected.get(0).ids());
        assertThat(actual.get(0).bound()).hasToString(bound);
        assertThat(expected.get(0).bound()).hasToString(bound.replace("[", "[1, "));
    }

    @TckTest
    void ac_flt_49_a_comparison_with_an_expression_over_a_converted_column_binds_through_it(TckDatabase db) {
        ExpressionField<R, String> code = Expr.coalesce(CODE, "zz");
        List<Run> expected = assertSameAsBound(db, List.of(
                f -> f.eq(code, "a12"),
                f -> f.ne(Expr.nullIf(CODE, "zz"), "a12"),
                f -> f.in(code, List.of("a12", "b7")),
                f -> f.notIn(code, List.of("a12")),
                f -> f.like(code, "a12", LikeMode.EXACT),
                f -> f.between(code, "a", "b"),
                f -> f.distinctFrom(code, "a12"),
                f -> f.notDistinctFrom(code, "a12")));
        assertThat(expected).first().satisfies(run -> assertThat(run.ids()).isEqualTo(List.of(1L)));
        assertRounded(db, f -> f.eq(Expr.coalesce(Expr.round(PRICE, 1), BigDecimal.TEN), BigDecimal.valueOf(2)),
                "[110, 102]");
    }

    @TckTest
    void ac_flt_49_a_having_over_an_aggregate_of_an_expression_binds_through_the_converter(TckDatabase db) {
        AggregateField<G, String> greatest = Agg.max(Expr.coalesce(G_CODE, "zz"));
        AggregateField<G, Integer> quantity = Agg.max(Expr.coalesce(G_QUANTITY, 0));
        List<UnaryOperator<Having<G>>> shapes = new ArrayList<>(List.of(
                h -> h.eq(greatest, "b7"),
                h -> h.eq(quantity, 5),
                h -> h.in(Agg.min(Expr.coalesce(G_CODE, "zz")), List.of("a12"))));
        // MySQL and MariaDB serve no firstBy (R-AGG-24).
        if (db.vendor() == TckVendor.POSTGRESQL || db.vendor() == TckVendor.H2) {
            AggregateField<G, String> first = Agg.firstBy(G_CODE, G_CODE.asc());
            AggregateField<G, String> firstOrElse = Agg.firstBy(Expr.coalesce(G_CODE, "zz"), G_CODE.asc());
            shapes.add(h -> h.eq(first, "a12"));
            shapes.add(h -> h.eq(firstOrElse, "a12"));
        }
        for (UnaryOperator<Having<G>> shape : shapes) {
            List<Run> expected = new ArrayList<>();
            List<Run> actual = new ArrayList<>();
            group(db, "bind", expected, shape);
            group(db, "inline", actual, shape);
            assertThat(actual.get(0).ids()).isEqualTo(List.of("g1")).isEqualTo(expected.get(0).ids());
        }
    }

    @TckTest
    void ac_flt_49_an_update_excluding_a_value_of_an_expression_writes_the_default_rows(TckDatabase db) {
        ModelUpdate<ConvertedLikeRow, R> update = ModelUpdate.builder(ROWS).primaryKey(PrimaryKey.of(ID))
                .set(GROUP, "hit")
                .where(f -> f.notIn(Expr.coalesce(CODE, "zz"), List.of("a12")))
                .build();
        for (String handling : List.of("bind", "inline")) {
            try (SessionFactory sf = factory(JoinTestSupport.dataSource(db), handling)) {
                sf.inTransaction(em -> {
                    var executor = ModelQueryExecutor.create(em, ConvertedLikeRow.class, ModelQueryConfig.defaults());
                    assertThat(executor.update(update)).as(handling).isEqualTo(4);
                });
            }
        }
    }

    @TckTest
    void ac_flt_49_a_value_over_a_case_reading_a_converted_column_is_refused_on_every_line(TckDatabase db) {
        ExpressionField<R, String> code = Expr.cases(R.class, String.class).when(f -> f.gt(ID, 0L), CODE).orNull();
        ExpressionField<R, String> group = Expr.cases(R.class, String.class).when(f -> f.gt(ID, 0L), GROUP).orNull();
        List<ExpressionField<R, String>> expressions = List.of(
                code,
                // A converted column first, a CASE over a plain one later.
                Expr.coalesce(CODE, group),
                // A CASE in a CASE, its result a coalesce.
                Expr.cases(R.class, String.class).when(f -> f.gt(ID, 0L), Expr.cases(R.class, String.class)
                        .when(f -> f.gt(ID, 0L), Expr.coalesce(Expr.coalesce(CODE, CODE), "zz")).orNull()).orNull(),
                // A raw first result beside a converted column.
                Expr.cases(R.class, String.class).when(f -> f.gt(ID, 1L), "b7").otherwise(CODE));
        for (ExpressionField<R, String> expression : expressions) {
            for (UnaryOperator<Filters<R>> shape : List.<UnaryOperator<Filters<R>>>of(
                    f -> f.eq(expression, "a12"),
                    f -> f.ne(expression, "a12"),
                    f -> f.notIn(expression, List.of("a12")),
                    f -> f.like(expression, "a12", LikeMode.EXACT),
                    f -> f.isNull(Expr.nullIf(expression, "a12")))) {
                run(db, "bind", new ArrayList<>(), shape);
                assertRefused(() -> run(db, "inline", new ArrayList<>(), shape));
            }
        }
        assertRefused(() -> run(db, "inline", new ArrayList<>(), f -> f.eq(Expr.plus(
                Expr.cases(R.class, Integer.class).when(g -> g.gt(ID, 0L), QUANTITY).orNull(), 1), 2)));
        AggregateField<G, String> greatest = Agg.max(Expr.cases(G.class, String.class)
                .when(g -> g.isNotNull(G_CODE), G_CODE).orNull());
        assertRefused(() -> group(db, "inline", new ArrayList<>(), h -> h.eq(greatest, "b7")));
    }

    @TckTest
    void ac_flt_49_a_value_over_a_case_over_plain_columns_binds_by_its_class(TckDatabase db) {
        ExpressionField<R, String> group = Expr.cases(R.class, String.class).when(f -> f.gt(ID, 0L), GROUP).orNull();
        // A condition on a converted column is no result: it doesn't refuse.
        ExpressionField<R, String> guarded = Expr.cases(R.class, String.class)
                .when(f -> f.isNotNull(CODE), GROUP).orNull();
        List<Run> expected = assertSameAsBound(db, List.of(
                f -> f.eq(group, "g1"),
                f -> f.ne(Expr.coalesce(group, "zz"), "g1"),
                f -> f.isNull(Expr.nullIf(guarded, "g1"))));
        assertThat(expected).first().satisfies(run -> assertThat(run.ids()).isNotEmpty());
    }

    private static void assertRefused(ThrowingCallable work) {
        assertThatThrownBy(work).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1502));
    }

    @TckTest
    void ac_flt_49_without_a_binder_a_value_over_a_nested_expression_reading_a_column_is_refused(TckDatabase db) {
        ExpressionField<R, String> group = Expr.coalesce(GROUP, "zz");
        AggregateField<G, String> greatest = Agg.max(Expr.coalesce(G_CODE, "zz"));
        OperatorProviderSupport.serving(feature -> false, null, () -> {
            for (UnaryOperator<Filters<R>> shape : List.<UnaryOperator<Filters<R>>>of(
                    f -> f.eq(group, "g1"),
                    f -> f.eq(Expr.nullIf(CODE, "zz"), "a12"),
                    f -> f.isNotNull(Expr.nullIf(group, "g1")),
                    f -> f.isNotNull(Expr.nullIf(Expr.nullIf(CODE, "zz"), "a12")),
                    f -> f.eq(Expr.cases(R.class, String.class).when(g -> g.gt(ID, 0L), CODE).orNull(), "a12"))) {
                assertThatThrownBy(() -> run(db, "inline", new ArrayList<>(), shape))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1502))
                        .hasMessageContaining("no operand binder");
            }
            assertRefused(() -> group(db, "inline", new ArrayList<>(), h -> h.eq(greatest, "b7")));
            // A direct column, and a function's result, which the provider doesn't convert, keep binding by class.
            List<Run> runs = new ArrayList<>();
            run(db, "inline", runs, f -> f.isNotNull(Expr.nullIf(GROUP, "g1")));
            run(db, "inline", runs, f -> f.eq(Expr.function("lower", String.class, GROUP), "g1"));
            assertThat(runs).extracting(Run::ids).containsExactly(List.of(2L, 3L, 4L), List.of(1L, 5L));
        });
    }

    @TckTest
    void ac_flt_49_a_binder_that_throws_from_converts_is_mq1502_keeping_the_cause(TckDatabase db) {
        ExpressionField<R, String> code = Expr.cases(R.class, String.class).when(f -> f.gt(ID, 0L), CODE).orNull();
        List<UnaryOperator<Filters<R>>> shapes = List.of(f -> f.eqIgnoreCase(CODE, "a12"), f -> f.eq(code, "a12"));
        for (UnaryOperator<Filters<R>> shape : shapes) {
            OperandBinder throwing = new OperandBinder() {
                @Override
                public boolean typesBy(Expression<?> typedBy) {
                    return true;
                }

                @Override
                public <T> ParameterExpression<T> parameter(CriteriaBuilder cb, Expression<?> typedBy,
                        Class<T> type) {
                    return cb.parameter(type);
                }

                @Override
                public boolean converts(Expression<?> typedBy) {
                    throw new IllegalStateException("boom");
                }
            };
            OperatorProviderSupport.serving(feature -> false, throwing, () -> assertThatThrownBy(
                    () -> run(db, "inline", new ArrayList<>(), shape))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1502))
                    .hasRootCauseMessage("boom"));
        }
    }

    /** Each shape returns and binds under inline value handling what it does by default; the default runs. */
    private static List<Run> assertSameAsBound(TckDatabase db, List<UnaryOperator<Filters<R>>> shapes) {
        List<Run> expected = new ArrayList<>();
        List<Run> actual = new ArrayList<>();
        for (UnaryOperator<Filters<R>> shape : shapes) {
            run(db, "bind", expected, shape);
            run(db, "inline", actual, shape);
        }
        assertThat(actual).extracting(Run::ids).containsExactlyElementsOf(expected.stream().map(Run::ids).toList());
        // Every value as the provider binds it by default, converted where its column is.
        // As text: MySQL binds a UUID as its bytes.
        assertThat(actual).extracting(run -> Arrays.deepToString(run.bound().toArray()))
                .containsExactlyElementsOf(
                        expected.stream().map(run -> Arrays.deepToString(run.bound().toArray())).toList());
        return expected;
    }

    @TckTest
    void ac_flt_49_an_update_filters_on_an_operand_beside_a_nested_expression_through_the_converter(TckDatabase db) {
        ModelUpdate<ConvertedLikeRow, R> update = ModelUpdate.builder(ROWS).primaryKey(PrimaryKey.of(ID))
                .set(GROUP, "hit")
                .where(f -> f.isNull(Expr.nullIf(Expr.coalesce(Expr.nullIf(CODE, "zz"), "b"), "a12")))
                .build();
        for (String handling : List.of("bind", "inline")) {
            try (SessionFactory sf = factory(JoinTestSupport.dataSource(db), handling)) {
                sf.inTransaction(em -> {
                    var executor = ModelQueryExecutor.create(em, ConvertedLikeRow.class, ModelQueryConfig.defaults());
                    assertThat(executor.update(update)).as(handling).isEqualTo(1);
                });
            }
        }
    }

    @TckTest
    void ac_flt_49_a_value_the_provider_converts_beside_a_case_is_refused_rather_than_bound_unconverted(
            TckDatabase db) {
        ExpressionField<R, String> code = Expr.cases(R.class, String.class).when(f -> f.gt(ID, 0L), CODE).orNull();
        ExpressionField<R, Boolean> vip = Expr.cases(R.class, Boolean.class).when(f -> f.gt(ID, 0L), VIP).orNull();
        List<UnaryOperator<Filters<R>>> refused = List.of(
                f -> f.isNotNull(Expr.coalesce(code, "b")),
                f -> f.isNotNull(Expr.nullIf(code, "a12")),
                f -> f.isNotNull(Expr.concat(code, "y")),
                f -> f.isNotNull(Expr.coalesce(Expr.coalesce(GROUP, code), "b")),
                f -> f.isNotNull(Expr.coalesce(Expr.round(
                        Expr.cases(R.class, BigDecimal.class).when(g -> g.gt(ID, 0L), PRICE).orNull(), 1),
                        BigDecimal.ONE)),
                // No converter, but no column either: a Boolean binds by no class.
                f -> f.isNotNull(Expr.coalesce(vip, true)));
        for (UnaryOperator<Filters<R>> shape : refused) {
            run(db, "bind", new ArrayList<>(), shape);
            assertThatThrownBy(() -> run(db, "inline", new ArrayList<>(), shape))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1502));
        }
        // A String beside a CASE over a plain column, and one beside a sub-query, which the provider converts itself.
        ExpressionField<R, String> group = Expr.cases(R.class, String.class).when(f -> f.gt(ID, 0L), GROUP).orNull();
        ExpressionField<R, String> first = Correlated.first(R.class, SubSelect.of(CODE),
                (f, outer) -> f.compare(ID, Op.EQ, outer.column(ID)), CODE.asc());
        for (UnaryOperator<Filters<R>> shape : List.<UnaryOperator<Filters<R>>>of(
                f -> f.isNull(Expr.nullIf(Expr.coalesce(group, "b"), "g1")),
                f -> f.isNull(Expr.nullIf(first, "a12")))) {
            List<Run> expected = new ArrayList<>();
            List<Run> actual = new ArrayList<>();
            run(db, "bind", expected, shape);
            run(db, "inline", actual, shape);
            assertThat(actual.get(0).ids()).isNotEmpty().isEqualTo(expected.get(0).ids());
        }
    }

    /** {@code where}'s run over {@link ConvertedLikeRow}, its ids in order. */
    private static void run(TckDatabase db, String handling, List<Run> runs, UnaryOperator<Filters<R>> where) {
        runs.add(capture(db, handling, ConvertedLikeRow.class, "converted_like_rows", (em, executor) -> executor
                .list(QUERY.where(where).build(), Limit.unlimited()).stream().map(R::id).toList()));
    }

    /** {@code having}'s run over {@link ConvertedLikeRow} grouped by {@code grp}, its groups in order. */
    private static void group(TckDatabase db, String handling, List<Run> runs, UnaryOperator<Having<G>> having) {
        ModelQuery<ConvertedLikeRow, Object, G> query = ModelQuery.builder(ROWS,
                        row -> new G(row.get(G_GROUP), row.get(LOW), row.get(HIGH)))
                .select(SelectSet.of(G_GROUP, LOW, HIGH)).groupBy(G_GROUP).having(having).orderBy(G_GROUP.asc())
                .build();
        runs.add(capture(db, handling, ConvertedLikeRow.class, "converted_like_rows", (em, executor) -> executor
                .list(query, Limit.unlimited()).stream().map(G::group).toList()));
    }

    /** {@code where}'s run over {@link AutoRow}, its ids in order. */
    private static void auto(TckDatabase db, String handling, List<Run> runs, UnaryOperator<Filters<R>> where) {
        ModelQuery<AutoRow, Object, R> query = ModelQuery.builder(AUTO_ROWS, row -> new R(row.get(AUTO_ID)))
                .select(SelectSet.of(AUTO_ID)).orderBy(AUTO_ID.asc()).where(where).build();
        runs.add(capture(db, handling, AutoRow.class, "converted_like_auto_rows", (em, executor) -> executor
                .list(query, Limit.unlimited()).stream().map(R::id).toList()));
    }

    /** Runs {@code work} on a fresh factory of {@code entity}, recording the one select it issues on {@code table}. */
    private static <E> Run capture(TckDatabase db, String handling, Class<E> entity, String table,
            BiFunction<EntityManager, ModelQueryExecutor<E>, List<?>> work) {
        List<Object> bound = new ArrayList<>();
        List<String> sql = new ArrayList<>();
        DataSource recording = ProxyDataSourceBuilder.create(JoinTestSupport.dataSource(db))
                .afterQuery((exec, queries) -> queries.forEach(q -> {
                    if (q.getQuery().startsWith("select") && q.getQuery().contains(table)) {
                        q.getParametersList().forEach(set -> set.forEach(op -> bound.add(op.getArgs()[1])));
                        sql.add(SqlSnapshots.normalize(q.getQuery()));
                    }
                }))
                .build();
        List<Object> ids = new ArrayList<>();
        try (SessionFactory sf = entity == AutoRow.class ? autoFactory(recording, handling)
                : factory(recording, handling)) {
            sf.inSession(em -> ids.addAll(work.apply(em,
                    ModelQueryExecutor.create(em, entity, ModelQueryConfig.defaults()))));
        }
        assertThat(sql).hasSize(1);
        return new Run(ids, bound, sql.get(0));
    }

    /**
     * A factory of {@link ConvertedLikeRow} alone over {@code ds}, its table created, seeded and dropped with it, and
     * {@code hibernate.criteria.value_handling_mode} set to {@code handling}.
     */
    private static SessionFactory factory(DataSource ds, String handling) {
        SessionFactory sf = new Configuration().addAnnotatedClass(ConvertedLikeRow.class)
                .buildSessionFactory(registry(ds, handling));
        // Codes stored as SKU:a12, SKU:12b, SKU:x, SKU:q_1 and SKU:b7; tags as SKU:T1, SKU:t2 and so on.
        sf.inTransaction(session -> {
            ConvertedLikeRow first = new ConvertedLikeRow(1, "a12", "g1", "T1", null);
            ConvertedLikeRow second = new ConvertedLikeRow(2, "12b", "g2", "t2", first);
            session.persist(first);
            session.persist(second);
            session.persist(new ConvertedLikeRow(3, "x", "g2", "T3", second));
            session.persist(new ConvertedLikeRow(4, "q_1", "g2", "t4", null));
            session.persist(new ConvertedLikeRow(5, "b7", "g1", "T5", first));
        });
        return sf;
    }

    /** A factory of {@link AutoRow} with {@link AutoPrefix} auto-applied, as {@link #factory}. */
    private static SessionFactory autoFactory(DataSource ds, String handling) {
        SessionFactory sf = new Configuration().addAnnotatedClass(AutoRow.class).addAnnotatedClass(AutoPrefix.class)
                .buildSessionFactory(registry(ds, handling));
        // Stored as AUTO:a12 and AUTO:12b.
        sf.inTransaction(session -> {
            session.persist(new AutoRow(1, "a12"));
            session.persist(new AutoRow(2, "12b"));
        });
        return sf;
    }

    private static StandardServiceRegistry registry(DataSource ds, String handling) {
        return new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, ds)
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "create-drop")
                .applySetting(AvailableSettings.CRITERIA_VALUE_HANDLING_MODE, handling)
                .build();
    }
}
