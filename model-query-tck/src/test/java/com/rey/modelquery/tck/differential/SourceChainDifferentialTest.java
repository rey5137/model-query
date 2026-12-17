package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.differential.SourceChainCatalogue.Definition;
import com.rey.modelquery.tck.differential.SourceChainCatalogue.Shape;
import com.rey.modelquery.tck.harness.TckTarget;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@ExtendWith(DifferentialTimeout.class)
class SourceChainDifferentialTest {
    @Test
    void ac_qa_07_reports_predicate_bindings() {
        for (var shape : List.of(Shape.RECURSIVE, Shape.TREE)) {
            assertThat(new Definition(shape, 1, 18, false, 2).bindings()).containsExactly(2L);
        }
        for (var shape : List.of(Shape.UNION, Shape.EXCEPT, Shape.INTERSECT)) {
            assertThat(new Definition(shape, 1, 18, false, 2).bindings()).containsExactly(18L, 9L);
        }
    }

    private static SessionFactory recordingFactory(GeneratedFixture fixture, List<String> sql) {
        var source = ProxyDataSourceBuilder.create(JoinTestSupport.dataSource(fixture.database()))
                .afterQuery((info, queries) -> queries.forEach(query -> sql.add(query.getQuery()))).build();
        return fixture.sessionFactory(source, Map.of());
    }

    @Test
    void ac_qa_07_repeated_offset_row_fault_is_detected() throws Exception {
        var definition = Definition.draw(Shape.PLAIN, 29);
        var sql = new ArrayList<String>();
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var factory = recordingFactory(fixture, sql);
                var session = factory.openSession()) {
            assertThatThrownBy(() -> check(fixture, session, sql, definition, true))
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("seed=29 scale=S")
                    .hasMessageContaining(definition.toString())
                    .hasMessageContaining("bindings=" + definition.bindings())
                    .cause().isInstanceOf(AssertionError.class).hasMessageContaining("offset pages");
        }
    }

    private static void check(GeneratedFixture fixture, Session session, List<String> sql,
            Definition definition, boolean repeatRowFault) {
        try {
            new SourceChainCatalogue(session, definition, sql, repeatRowFault).check();
        } catch (RuntimeException | AssertionError failure) {
            throw new AssertionError(fixture.context() + " " + definition
                    + " bindings=" + definition.bindings(), failure);
        }
    }

    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void ac_qa_11_source_chains_agree_within_one_run(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        var sql = new ArrayList<String>();
        try (var fixture = GeneratedFixture.of(target, seed, scale);
                var factory = recordingFactory(fixture, sql);
                var session = factory.openSession()) {
            int skipped = 0;
            for (var shape : Shape.values()) {
                var definition = Definition.draw(shape, seed);
                if (!definition.supported(fixture)) {
                    skipped++;
                    continue;
                }
                check(fixture, session, sql, definition, false);
            }
            System.out.printf("SOURCES %s Hibernate=%s cases=%d skipped=%d%n", fixture.context(), hibernate,
                    Shape.values().length - skipped, skipped);
        }
    }
}
