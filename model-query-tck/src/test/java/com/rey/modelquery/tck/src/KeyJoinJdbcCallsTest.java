package com.rey.modelquery.tck.src;

import static com.rey.modelquery.tck.src.KeyJoinProofTest.CHECKED;
import static com.rey.modelquery.tck.src.KeyJoinProofTest.TRUSTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.portability.PortabilityCheck;
import com.rey.modelquery.portability.Target;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.KeyJoinDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.portability.NoSourceProviderSupport;
import com.rey.modelquery.tck.src.KeyJoinFixture.OrderLine;
import com.rey.modelquery.tck.src.KeyJoinFixture.Sku;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.listener.MethodExecutionContext;
import net.ttddyy.dsproxy.listener.MethodExecutionListener;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class KeyJoinJdbcCallsTest {

    private static final Set<String> CONNECTION_CALLS = Set.of("setSavepoint", "releaseSavepoint", "rollback",
            "prepareStatement", "createStatement", "prepareCall", "createArrayOf", "getAutoCommit");

    static Stream<TckTarget> targets() {
        return KeyJoinFixture.targets();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_75_cached_proof_adds_no_jdbc_calls_and_outside_transaction_does_not_cache(TckTarget target)
            throws SQLException {
        assumeTrue(KeyJoinDatabases.servesProof(target));
        var jdbc = new JdbcCalls();
        try (var scratch = DifferentialDatabases.open(target); var factory = factory(scratch, jdbc)) {
            KeyJoinProofTest.seed(factory);
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                jdbc.clear();
                assertThat(executor.list(CHECKED, Limit.of(2))).hasSize(2);
                assertThat(jdbc.calls).doesNotContain("setSavepoint");
                assertThat(jdbc.preparedSql).singleElement().asString().contains("select count(");
            });
            var page = PageSpec.ofOffset(0, 2);
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                jdbc.clear();
                var warmed = executor.page(CHECKED, page, CountMode.NO_COUNT).content();
                assertThat(warmed).hasSize(2);
                assertThat(jdbc.calls).containsOnlyOnce("setSavepoint", "releaseSavepoint").doesNotContain("rollback");

                jdbc.clear();
                assertThat(executor.page(TRUSTED, page, CountMode.NO_COUNT).content()).isEqualTo(warmed);
                assertThat(executor.count(TRUSTED)).isEqualTo(2);
                var trustedCalls = List.copyOf(jdbc.calls);
                var trustedSql = List.copyOf(jdbc.preparedSql);
                assertThat(trustedSql).hasSize(2);

                jdbc.clear();
                assertThat(executor.page(CHECKED, page, CountMode.NO_COUNT).content()).isEqualTo(warmed);
                assertThat(executor.count(CHECKED)).isEqualTo(2);
                assertThat(jdbc.calls).containsExactlyElementsOf(trustedCalls);
                // The proof elides the check, but only TRUST can leave the join out of the count (R-EXE-05).
                assertThat(trustedSql.get(1)).startsWith("select count(").doesNotContain("join mq_skus");
                assertThat(jdbc.preparedSql).hasSize(2).startsWith(trustedSql.get(0));
                assertThat(jdbc.preparedSql.get(1)).startsWith(trustedSql.get(1) + " left join mq_skus ")
                        .containsPattern(" on (\\w+)\\.code=\\w+\\.sku_code$");

                jdbc.clear();
                assertThat(executor.count(KeyJoinProofTest.customized(KeyJoinValidation.TRUST))).isEqualTo(2);
                assertThat(executor.count(KeyJoinProofTest.customized(KeyJoinValidation.CHECK))).isEqualTo(2);
                assertThat(jdbc.preparedSql).hasSize(2);
                assertThat(jdbc.preparedSql.get(0)).contains("left join mq_skus ").isEqualTo(jdbc.preparedSql.get(1));
            });
        }
    }

    @Test
    @org.junit.jupiter.api.condition.DisabledIfSystemProperty(named = "tck.h2-only", matches = "(?i)true")
    void ac_src_75_failed_probe_rolls_back_logs_once_and_caches_negative_across_executors() throws SQLException {
        var jdbc = new JdbcCalls();
        var warnings = new ArrayList<LogRecord>();
        var logger = Logger.getLogger("com.rey.modelquery.jpa.KeyJoinProofs");
        var handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel() == Level.WARNING) {
                    warnings.add(record);
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        logger.addHandler(handler);
        try (var scratch = DifferentialDatabases.open(TckTarget.postgresql("17"));
                var factory = factory(scratch, jdbc)) {
            KeyJoinProofTest.seed(factory);
            jdbc.failProbe = true;
            factory.inTransaction(session -> {
                jdbc.clear();
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.list(CHECKED, Limit.of(2))).hasSize(2);
                assertThat(jdbc.calls).containsSubsequence("setSavepoint", "rollback", "releaseSavepoint");
                assertThat(jdbc.preparedSql).anyMatch(sql -> sql.contains("select count("));
            });
            assertThat(jdbc.failProbe).isFalse();
            factory.inTransaction(session -> {
                jdbc.clear();
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.list(CHECKED, Limit.of(2))).hasSize(2);
                assertThat(jdbc.calls).doesNotContain("setSavepoint", "releaseSavepoint", "rollback");
                assertThat(jdbc.preparedSql).singleElement().asString().contains("select count(");
            });
            assertThat(warnings).singleElement().satisfies(warning -> {
                assertThat(warning.getMessage()).contains("Key join catalog probe failed");
                assertThat(warning.getParameters()).contains(Sku.class.getName(), Set.of("code"));
            });
        } finally {
            logger.removeHandler(handler);
        }
    }

    @Test
    @org.junit.jupiter.api.condition.DisabledIfSystemProperty(named = "tck.h2-only", matches = "(?i)true")
    void ac_pag_12_primary_key_first_refuses_to_many_selection_before_the_first_catalog_probe() throws SQLException {
        var jdbc = new JdbcCalls();
        var target = TckTarget.postgresql("17");
        var refused = KeyJoinProofTest.queryBuilder("code", KeyJoinValidation.CHECK, true)
                .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        try (var scratch = DifferentialDatabases.open(target); var factory = factory(scratch, jdbc)) {
            KeyJoinProofTest.seed(factory);
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                jdbc.clear();
                assertThatThrownBy(() -> executor.page(refused, PageSpec.ofOffset(1, 1), CountMode.COUNT))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2204))
                        .hasMessageContaining("OrderLine.children");
                assertThat(jdbc.preparedSql).isEmpty();
                assertThat(jdbc.calls).doesNotContain("setSavepoint");

                assertThat(executor.list(CHECKED, Limit.of(2))).hasSize(2);
                assertThat(jdbc.preparedSql.stream().filter(sql -> sql.contains("pg_catalog.pg_index"))).hasSize(1);
                assertThat(jdbc.calls).containsOnlyOnce("setSavepoint");
            });
        }
    }

    @Test
    void ac_src_73_unknown_padding_bound_refuses_both_checks_before_jdbc() throws SQLException {
        var jdbc = new JdbcCalls();
        try (var scratch = DifferentialDatabases.open(TckTarget.h2()); var factory = factory(scratch, jdbc)) {
            KeyJoinProofTest.seed(factory);
            NoSourceProviderSupport.servingKeyStatementsWithoutPaddingBound(() -> factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                jdbc.clear();
                assertThatThrownBy(() -> executor.list(CHECKED, Limit.of(2)))
                        .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                                failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ4014))
                        .hasMessageContaining("cannot bound bind padding for this key guard");
                assertThat(jdbc.totalCalls).isZero();
                assertThatThrownBy(() -> executor.count(CHECKED))
                        .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                                failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ4014))
                        .hasMessageContaining("cannot bound bind padding for this statement key check");
                assertThat(jdbc.totalCalls).isZero();
            }));
        }
    }

    @Test
    void ac_src_73_portability_refuses_both_checks_without_a_padding_bound() {
        var target = Target.of(DatabaseVendor.H2);
        var check = PortabilityCheck.of(List.of(OrderLine.class, Sku.class), ModelQueryConfig.defaults())
                .targets(target)
                .call("bounded list", OrderLine.class, executor -> executor.list(CHECKED, Limit.of(2)))
                .call("count", OrderLine.class, executor -> executor.count(CHECKED));
        NoSourceProviderSupport.servingKeyStatementsWithoutPaddingBound(() -> assertThatThrownBy(check::assertPortable)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("bounded list on " + target + ": REFUSED " + MqCode.MQ4014)
                .hasMessageContaining("count on " + target + ": REFUSED " + MqCode.MQ4014));
    }

    @Test
    void ac_src_73_hibernate_reports_zero_and_runs_both_checks_with_padding_disabled() throws SQLException {
        var jdbc = new JdbcCalls();
        try (var scratch = DifferentialDatabases.open(TckTarget.h2()); var factory = factory(scratch, jdbc)) {
            KeyJoinProofTest.seed(factory);
            factory.inSession(session -> {
                var renderer = new HibernateProviderSupport().entityJoins().orElseThrow();
                assertThat(renderer.keyGuardPaddingBinds(session.getCriteriaBuilder().createTupleQuery())).hasValue(0);
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.list(CHECKED, Limit.of(2))).hasSize(2);
                assertThat(executor.count(CHECKED)).isEqualTo(2);
            });
        }
    }

    private static SessionFactory factory(DifferentialDatabases scratch, JdbcCalls jdbc) {
        var source = jdbc.track(JoinTestSupport.dataSource(scratch.database()));
        return KeyJoinFixture.factory(source, null, OrderLine.class, Sku.class);
    }

    static final class JdbcCalls implements MethodExecutionListener {
        final List<String> calls = new ArrayList<>();
        final List<String> preparedSql = new ArrayList<>();
        int totalCalls;
        boolean failProbe;

        DataSource track(DataSource source) {
            return ProxyDataSourceBuilder.create(source).methodListener(this).build();
        }

        void clear() {
            calls.clear();
            preparedSql.clear();
            totalCalls = 0;
        }

        @Override
        public void beforeMethod(MethodExecutionContext context) {
            totalCalls++;
            String name = context.getMethod().getName();
            if (context.getTarget() instanceof Connection && CONNECTION_CALLS.contains(name)) {
                calls.add(name);
                if (name.equals("prepareStatement")) {
                    String sql = (String) context.getMethodArgs()[0];
                    preparedSql.add(sql);
                    if (failProbe && sql.contains("pg_catalog.pg_attribute")) {
                        failProbe = false;
                        context.getMethodArgs()[0] = "select * from missing_catalog_relation where 1 = ? and 2 = ?";
                    }
                }
            } else if (context.getTarget() instanceof Statement && name.startsWith("execute")) {
                calls.add(name);
            }
        }

        @Override
        public void afterMethod(MethodExecutionContext context) {}
    }
}
