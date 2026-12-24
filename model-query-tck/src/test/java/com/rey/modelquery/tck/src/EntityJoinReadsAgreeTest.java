package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static jakarta.persistence.criteria.JoinType.RIGHT;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.src.AgreeEntities.Place;
import com.rey.modelquery.tck.src.AgreeEntities.Stop;
import com.rey.modelquery.tck.src.PathReads.Case;
import com.rey.modelquery.tck.src.PathReads.Defect;
import com.rey.modelquery.tck.src.PathReads.Kind;
import com.rey.modelquery.tck.src.PathReads.Read;
import com.rey.modelquery.tck.src.PathReads.Site;
import com.rey.modelquery.tck.src.PathReads.Step;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** Every read of a query over an entity join and the to-one paths below it agrees (R-QA-19, AC-QA-13). */
class EntityJoinReadsAgreeTest {

    @Test
    void ac_qa_13_every_read_of_a_path_through_an_entity_join_agrees() {
        try (var factory = AgreeEntities.stops(TckDatabases.get(TckTarget.h2()))) {
            var result = PathReads.run(factory, kind(1, 1, false), AgreeEntities.IDS)
                    .plus(PathReads.run(factory, kind(1, 1, true), AgreeEntities.IDS))
                    .plus(PathReads.run(factory, kind(1, 2, false), AgreeEntities.IDS))
                    .plus(PathReads.run(factory, kind(2, 2, false), AgreeEntities.IDS));
            result.assertAgreed(15943, Map.of(MqCode.MQ1302, 270, MqCode.MQ1304, 3030, MqCode.MQ1311, 2220,
                    MqCode.MQ1911, 569),
                    Map.of(Defect.JOINED_TWICE, 4, Defect.LIFTED_NULL, 4, Defect.ADDED_DROPPED, 366));
        }
    }

    /** The paths whose steps {@code from} to {@code to} are entity joins, and the others to-one joins. */
    static Kind<Stop> kind(int from, int to, boolean conditioned) {
        String name = (from == to ? "entity join at " + to : "entity joins to " + to) + (conditioned ? " on" : "");
        return new Kind<>(name, AgreeEntities.STOP, PathReads.types(true).stream().filter(types -> types.size() >= to
                        && !types.subList(from - 1, to).contains(RIGHT)).toList(),
                types -> path(types, from, to, conditioned), c -> refusal(c, from, to), c -> Optional.empty());
    }

    /**
     * No sub-query correlates an entity join portably, so a lift of its own column is {@code MQ1311} (R-FLT-17, D-406).
     * An {@code exists} takes a join path, which an entity join starts and isn't: {@code MQ1304} (R-FLT-11), and its
     * column is off an {@code exists} of the to-one before it, {@code MQ1302}. An {@code INNER} entity join anchored
     * on a {@code LEFT} one is {@code MQ1911} (D-215). The select is built first, then each term of the where in turn.
     */
    private static Optional<MqCode> refusal(Case c, int from, int to) {
        for (Read read : c.reads()) {
            if (read.site() == Site.LIFT && from <= read.depth() && read.depth() <= to) {
                return Optional.of(MqCode.MQ1311);
            }
        }
        for (Read read : c.reads()) {
            if (from > read.depth() || read.depth() > to) {
                continue;
            }
            if (read.site() == Site.LIFT_EXISTS) {
                return Optional.of(MqCode.MQ1311);
            }
            if (Set.of(Site.EXISTS, Site.NESTED, Site.NESTED_OR).contains(read.site())) {
                return Optional.of(read.site() == Site.NESTED_OR && read.depth() == from && from > 1 ? MqCode.MQ1302
                        : MqCode.MQ1304);
            }
        }
        return from < to && c.types().get(from - 1) == LEFT && c.types().get(from) == INNER
                ? Optional.of(MqCode.MQ1911) : Optional.empty();
    }

    /** The next stop at each step, by an entity join on its id; {@code conditioned} from an open stop only. */
    private static List<Step> path(List<JoinType> types, int from, int to, boolean conditioned) {
        var steps = new ArrayList<Step>();
        TableField<?, Stop> at = AgreeEntities.ROOT;
        for (int step = 1; step <= types.size(); step++) {
            JoinType type = types.get(step - 1);
            EntityJoin<Object, Stop> bound = null;
            UnaryOperator<Place> target = place -> AgreeEntities.target(AgreeEntities.STOP, place.next(), conditioned);
            if (from <= step && step <= to) {
                bound = EntityJoin.of("stop" + step, Stop.class, type == INNER ? JoinKind.INNER : JoinKind.LEFT,
                        List.of(EntityJoin.on(ColumnField.of(Object.class, at, "nextId", Long.class), "id")));
                bound = conditioned ? bound.when(ColumnField.of(Object.class, at, "opened", Boolean.class), true)
                        : bound;
                at = bound.root();
                target = place -> conditioned && !place.opened() ? null
                        : AgreeEntities.target(AgreeEntities.STOP, place.next(), false);
            } else {
                at = AgreeEntities.opened(TableField.<Stop, Stop>join(at, "next", type), conditioned);
            }
            steps.add(new Step(type, at, ColumnField.of(Object.class, at, "code", Integer.class), false,
                    target, Place::code, bound));
        }
        return steps;
    }
}
