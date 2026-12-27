package com.rey.modelquery.tck.src;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.src.AgreeEntities.Link;
import com.rey.modelquery.tck.src.AgreeEntities.Place;
import com.rey.modelquery.tck.src.AgreeEntities.Stop;
import com.rey.modelquery.tck.src.PathReads.Kind;
import com.rey.modelquery.tck.src.PathReads.Rule;
import com.rey.modelquery.tck.src.PathReads.Step;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Every read of a query over a path through an embeddable agrees (R-QA-19, AC-QA-13). */
class EmbeddableReadsAgreeTest {

    @Test
    void ac_qa_15_every_read_of_a_path_through_an_embeddable_agrees() {
        try (var factory = AgreeEntities.stops(TckDatabases.get(TckTarget.h2()))) {
            var result = PathReads.run(factory, kind(false), AgreeEntities.IDS)
                    .plus(PathReads.run(factory, kind(true), AgreeEntities.IDS));
            result.assertAgreed(10846, Map.of(MqCode.MQ1326, 386),
                    Map.of(Rule.SECOND_READ, 18, Rule.COLLECTION, 368));
        }
    }

    static Kind<Stop> kind(boolean conditioned) {
        return new Kind<>("embeddable" + (conditioned ? " on" : ""), AgreeEntities.STOP, PathReads.types(conditioned),
                types -> path(types, conditioned), c -> Optional.empty());
    }

    /** A stop's link and the stop near it, by turns: a path ends in an embeddable or in the to-one it holds. */
    private static List<Step> path(List<JoinType> types, boolean conditioned) {
        var steps = new ArrayList<Step>();
        TableField<?, Stop> stop = AgreeEntities.ROOT;
        for (int at = 0; at < types.size(); at += 2) {
            JoinType type = types.get(at);
            TableField<Stop, Link> link = TableField.join(stop, "link", type);
            steps.add(new Step(type, link, ColumnField.of(Object.class, link, "mark", Integer.class), true,
                    place -> place, Place::mark));
            if (at + 1 < types.size()) {
                JoinType next = types.get(at + 1);
                stop = AgreeEntities.opened(TableField.<Link, Stop>join(link, "near", next), conditioned);
                steps.add(new Step(next, stop, ColumnField.of(Object.class, stop, "code", Integer.class), false,
                        place -> AgreeEntities.target(AgreeEntities.STOP, place.near(), conditioned), Place::code));
            }
        }
        return steps;
    }
}
