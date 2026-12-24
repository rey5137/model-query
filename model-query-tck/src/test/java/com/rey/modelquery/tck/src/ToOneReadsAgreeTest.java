package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.src.AgreeEntities.Place;
import com.rey.modelquery.tck.src.AgreeEntities.Stop;
import com.rey.modelquery.tck.src.PathReads.Case;
import com.rey.modelquery.tck.src.PathReads.Defect;
import com.rey.modelquery.tck.src.PathReads.Kind;
import com.rey.modelquery.tck.src.PathReads.Site;
import com.rey.modelquery.tck.src.PathReads.Step;
import com.rey.modelquery.tck.src.PathReads.Stray;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Every read of a query over a path of to-one joins agrees, whichever sites read the path (R-QA-19, AC-QA-13). */
class ToOneReadsAgreeTest {

    @Test
    void ac_qa_13_every_read_of_a_to_one_path_agrees() {
        try (var factory = AgreeEntities.stops(TckDatabases.get(TckTarget.h2()))) {
            var result = PathReads.run(factory, kind(false), AgreeEntities.IDS)
                    .plus(PathReads.run(factory, kind(true), AgreeEntities.IDS));
            result.assertAgreed(9501, Map.of(), Map.of(Defect.CONDITION_LOST, 87, Defect.JOINED_TWICE, 12,
                    Defect.LIFTED_NULL, 12, Defect.ADDED_DROPPED, 334));
        }
    }

    /** Without which a wrong join could change no row. */
    @Test
    void ac_qa_13_each_step_has_a_target_none_a_refused_one_and_an_unreferenced_one() throws SQLException {
        var db = TckDatabases.get(TckTarget.h2());
        try (var factory = AgreeEntities.stops(db)) {
            assertThat(factory.isOpen()).isTrue();
            for (String by : List.of("next_id", "near_id")) {
                String from = " from agree_stops r1";
                for (int step = 1; step <= 3; step++) {
                    String link = "r" + step + "." + by;
                    from += " left join agree_stops r" + (step + 1) + " on r" + (step + 1) + ".id = " + link;
                    String select = "select count(*), count(" + link + "), count(case when r" + (step + 1)
                            + ".opened then 1 end), count(case when not r" + (step + 1) + ".opened then 1 end)";
                    String[] counts = SourceJoinExecutionTest.rows(db, select + from).get(0).split("\\|");
                    assertThat(Integer.parseInt(counts[1])).as("%s, step %s", by, step).isPositive()
                            .isLessThan(Integer.parseInt(counts[0]));
                    assertThat(counts[2]).as("open at %s, step %s", by, step).isNotEqualTo("0");
                    assertThat(counts[3]).as("closed at %s, step %s", by, step).isNotEqualTo("0");
                    from += " and r" + (step + 1) + ".opened";
                }
                assertThat(SourceJoinExecutionTest.rows(db, "select s.id from agree_stops s where s.opened and not "
                        + "exists (select 1 from agree_stops r where r." + by + " = s.id)")).as(by).isNotEmpty();
            }
        }
    }

    static Kind<Stop> kind(boolean conditioned) {
        return new Kind<>("to-one" + (conditioned ? " on" : ""), AgreeEntities.STOP, PathReads.types(conditioned),
                types -> path(types, conditioned), c -> Optional.empty(), c -> conditioned && losesCondition(c)
                        ? Optional.of(new Stray(Defect.CONDITION_LOST, 1,
                                place -> AgreeEntities.target(AgreeEntities.STOP, place.next(), false)))
                        : Optional.empty());
    }

    /**
     * A sub-query on a to-many path whose custom predicate reads an {@code INNER} to-one of the query's root
     * lists it in its {@code from}, where Hibernate leaves out the join's {@code on(...)} condition: the target it
     * refuses is found. A {@code LEFT} first step keeps the condition, and nothing shows where another site drops the
     * rows without that target from the query itself: any but an {@code or}, and an {@code or} through a {@code RIGHT}
     * step.
     */
    // Open, not fixed here (D-419); drop this rule with its fix.
    private static boolean losesCondition(Case c) {
        var ors = EnumSet.of(Site.OR, Site.OR_TO_MANY);
        return c.types().get(0) == INNER && c.depth(EnumSet.of(Site.IN_TO_MANY)) > 0
                && c.reads().stream().allMatch(read -> read.site() == Site.IN_TO_MANY || ors.contains(read.site()))
                && !c.types().subList(0, c.depth(ors)).contains(RIGHT);
    }

    /** The next stop at each step. */
    private static List<Step> path(List<JoinType> types, boolean conditioned) {
        var steps = new ArrayList<Step>();
        TableField<?, Stop> at = AgreeEntities.ROOT;
        for (JoinType type : types) {
            at = AgreeEntities.opened(TableField.<Stop, Stop>join(at, "next", type), conditioned);
            steps.add(new Step(type, at, ColumnField.of(Object.class, at, "code", Integer.class), false,
                    place -> AgreeEntities.target(AgreeEntities.STOP, place.next(), conditioned), Place::code));
        }
        return steps;
    }
}
