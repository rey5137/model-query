package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.src.KeyJoinFixture.OrderLine;
import com.rey.modelquery.tck.src.KeyJoinFixture.Sku;
import java.sql.SQLException;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class KeyJoinExecutionTest {

    record Row(Long id, Long targetId, String name) {}

    private static final TableField<OrderLine, OrderLine> LINES = TableField.root(OrderLine.class);
    private static final OrderedColumnField<Row, OrderLine, Long> ID =
            ColumnField.of(Row.class, LINES, "id", Long.class);
    private static final ColumnField<Row, OrderLine, String> CODE =
            ColumnField.of(Row.class, LINES, "skuCode", String.class);

    static Stream<TckTarget> targets() {
        return KeyJoinFixture.targets();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_72_pairs_match_database_values_and_do_not_match_null(TckTarget target) throws SQLException {
        try (var database = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(database.database(), OrderLine.class, Sku.class)) {
            factory.inTransaction(session -> {
                session.persist(new OrderLine(1, "stored:A"));
                session.persist(new OrderLine(2, "A"));
                session.persist(new OrderLine(3, null));
                session.persist(new Sku(101, "A", "matched"));
                session.persist(new Sku(102, null, "null key"));
            });

            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                for (var validation : KeyJoinValidation.values()) {
                    assertThat(executor.list(query(JoinKind.LEFT, validation), Limit.unlimited())).containsExactly(
                            new Row(1L, 101L, "matched"), new Row(2L, null, null), new Row(3L, null, null));
                    assertThat(executor.list(query(JoinKind.INNER, validation), Limit.unlimited()))
                            .containsExactly(new Row(1L, 101L, "matched"));
                }
            });
        }
    }

    private static ModelQuery<OrderLine, Long, Row> query(JoinKind kind, KeyJoinValidation validation) {
        var sku = EntityJoin.ofKey("sku", Sku.class, kind, Uniqueness.DECLARED, validation,
                List.of(EntityJoin.onKey(CODE, "code")));
        var targetId = ColumnField.of(Row.class, sku.root(), "id", Long.class);
        var name = ColumnField.of(Row.class, sku.root(), "name", String.class);
        return ModelQuery.builder(LINES, row -> new Row(row.get(ID), row.get(targetId), row.get(name)))
                .joinEntity(sku).select(SelectSet.of(ID, targetId, name)).primaryKey(PrimaryKey.of(ID))
                .orderBy(ID.asc()).build();
    }
}
