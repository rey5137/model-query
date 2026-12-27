package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.src.AgreeEntities.Place;
import com.rey.modelquery.tck.src.AgreeEntities.Stop;
import com.rey.modelquery.tck.src.PathReads.Kind;
import com.rey.modelquery.tck.src.PathReads.Rule;
import com.rey.modelquery.tck.src.PathReads.Step;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Every read of a query over a path of to-one joins agrees, whichever sites read the path (R-QA-19, AC-QA-13). */
class ToOneReadsAgreeTest {

    @Test
    void ac_qa_15_every_read_of_a_to_one_path_agrees() {
        try (var factory = AgreeEntities.stops(TckDatabases.get(TckTarget.h2()))) {
            var result = PathReads.run(factory, kind(false), AgreeEntities.IDS)
                    .plus(PathReads.run(factory, kind(true), AgreeEntities.IDS));
            result.assertAgreed(10846, Map.of(MqCode.MQ1326, 386),
                    Map.of(Rule.SECOND_READ, 18, Rule.COLLECTION, 368));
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
                types -> path(types, conditioned), c -> Optional.empty());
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
