package com.rey.modelquery.hibernate;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.ParameterExpression;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.dialect.H2Dialect;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The padding charged for a key guard's IN list against the binds Hibernate renders (R-SRC-27). */
class KeyGuardPaddingTest {

    public static class SmallInDialect extends H2Dialect {
        @Override
        public int getInExpressionCountLimit() {
            return 3;
        }
    }

    @Entity(name = "PaddedRow")
    static class Row {
        @Id
        long id;
    }

    @ParameterizedTest(name = "{0} values, {1} padding")
    @CsvSource({"3, 0", "4, 2", "7, 5"})
    void ac_vnd_28_padding_binds_match_the_rendered_in_list(int size, int padding) {
        var statements = new ArrayList<String>();
        try (SessionFactory sf = new Configuration().addAnnotatedClass(Row.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:key-guard-padding")
                .setProperty(AvailableSettings.DIALECT, SmallInDialect.class.getName())
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop")
                .setProperty(AvailableSettings.IN_CLAUSE_PARAMETER_PADDING, "true")
                .setStatementInspector(sql -> { statements.add(sql); return sql; }).buildSessionFactory()) {
            sf.inSession(em -> {
                var cb = em.getCriteriaBuilder();
                var query = cb.createQuery(Tuple.class);
                var root = query.from(Row.class);
                List<ParameterExpression<Long>> parameters = new ArrayList<>();
                for (int i = 0; i < size; i++) {
                    parameters.add(cb.parameter(Long.class));
                }
                query.multiselect(root.get("id"))
                        .where(root.get("id").in(parameters.toArray(ParameterExpression[]::new)));

                assertThat(HibernateEntityJoinRenderer.INSTANCE.keyGuardPaddingBinds(query)).hasValue(padding);

                var typed = em.createQuery(query);
                parameters.forEach(parameter -> typed.setParameter(parameter, 1L));
                statements.clear();
                typed.getResultList();
                assertThat(statements).singleElement().satisfies(sql ->
                        assertThat(sql.chars().filter(c -> c == '?').count() - size).isEqualTo(padding));
            });
        }
    }
}
