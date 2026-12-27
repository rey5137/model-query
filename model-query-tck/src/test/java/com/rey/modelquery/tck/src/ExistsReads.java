package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.assertj.core.api.SoftAssertions;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Compare the keys, including paged reads, or check that neither read sends SQL. */
final class ExistsReads {

    private ExistsReads() {}

    static <E> ModelQuery.Builder<E, Long, Object> query(Class<E> type, UnaryOperator<Filters<Object>> where) {
        var root = TableField.root(type);
        var id = ColumnField.of(Object.class, root, "id", Long.class);
        return ModelQuery.builder(root, row -> (Object) row.get(id).toString())
                .select(SelectSet.of(id)).primaryKey(PrimaryKey.of(id)).where(where).orderBy(id.asc());
    }

    static <E> List<String> check(TckDatabase db, Session session, Class<E> type, String table,
            UnaryOperator<Filters<Object>> where, String condition) throws SQLException {
        return check(db, session, type, table, where, condition, builder -> builder);
    }

    static <E> List<String> check(TckDatabase db, Session session, Class<E> type, String table,
            UnaryOperator<Filters<Object>> where, String condition,
            UnaryOperator<ModelQuery.Builder<E, Long, Object>> configure) throws SQLException {
        Supplier<ModelQuery.Builder<E, Long, Object>> build = () -> configure.apply(query(type, where));
        var keys = SourceJoinExecutionTest.rows(db, "select id from " + table + " order by id").stream()
                .map(Long::valueOf).toList();
        var expected = SourceJoinExecutionTest.rows(db,
                "select s.id from " + table + " s where " + condition + " order by s.id");
        var executor = ModelQueryExecutor.create(session, type, ModelQueryConfig.defaults());
        assertThat(executor.list(build.get().build(), Limit.unlimited())).as(condition).isEqualTo(expected);
        var soft = new SoftAssertions();
        Reads.assertPaged(executor, soft, build, expected, keys, 2, true, condition);
        soft.assertAll();
        return expected;
    }

    static <E> void refused(SessionFactory factory, Class<E> type, MqCode code,
            Supplier<ModelQuery.Builder<E, Long, Object>> query) {
        var sql = new ArrayList<String>();
        StatementInspector inspector = statement -> {
            sql.add(statement);
            return statement;
        };
        try (var session = factory.withOptions().statementInspector(inspector).openSession()) {
            var executor = ModelQueryExecutor.create(session, type, ModelQueryConfig.defaults());
            assertThatThrownBy(() -> executor.list(query.get().build(), Limit.unlimited()))
                    .isInstanceOfSatisfying(ModelQueryException.class, e -> assertThat(e.code()).isEqualTo(code));
            assertThatThrownBy(() -> executor.count(query.get().build()))
                    .isInstanceOfSatisfying(ModelQueryException.class, e -> assertThat(e.code()).isEqualTo(code));
            assertThat(sql).isEmpty();
        }
    }
}
