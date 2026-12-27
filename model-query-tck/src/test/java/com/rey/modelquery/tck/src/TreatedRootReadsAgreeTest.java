package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.LEFT;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.src.AgreeEntities.Depot;
import com.rey.modelquery.tck.src.AgreeEntities.Place;
import com.rey.modelquery.tck.src.AgreeEntities.Post;
import com.rey.modelquery.tck.src.PathReads.Case;
import com.rey.modelquery.tck.src.PathReads.Defect;
import com.rey.modelquery.tck.src.PathReads.Kind;
import com.rey.modelquery.tck.src.PathReads.Site;
import com.rey.modelquery.tck.src.PathReads.Step;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** Every read of a query over a treat of its root, and the to-one paths below it, agrees (R-QA-19, AC-QA-13). */
class TreatedRootReadsAgreeTest {

    private static final Set<Site> REFUSED = EnumSet.of(Site.LIFT, Site.LIFT_EXISTS, Site.NESTED,
            Site.NESTED_OR, Site.IN_TO_MANY, Site.NULL_IN_TO_MANY);

    @Test
    void ac_qa_13_every_read_of_a_path_from_a_single_table_treat_of_the_root_agrees() {
        agree(InheritanceType.SINGLE_TABLE, 1890, 5000, Map.of());
    }

    @Test
    void ac_qa_13_every_read_of_a_path_from_a_joined_treat_of_the_root_agrees() {
        agree(InheritanceType.JOINED, 1890, 5000, Map.of(Defect.BRANCH_REFUSED, 390));
    }

    private static void agree(InheritanceType strategy, int floor, int refused,
            Map<Defect, Integer> defects) {
        try (var factory = AgreeEntities.posts(TckDatabases.get(TckTarget.h2()), strategy)) {
            PathReads.run(factory, kind(strategy, false), AgreeEntities.IDS)
                    .plus(PathReads.run(factory, kind(strategy, true), AgreeEntities.IDS))
                    .assertAgreed(floor, Map.of(MqCode.MQ4016, refused), defects);
        }
    }

    /**
     * The treat is the first step, which joins nothing, so it has one type. On {@code JOINED}, the preflight refuses an
     * {@code exists} of a path below the treat as a branch of an {@code or}: it finds no root narrowed to the depots,
     * which the engine declares one is.
     */
    // Open (D-419): no rule names this refusal, and SINGLE_TABLE runs the same query.
    static Kind<Post> kind(InheritanceType strategy, boolean conditioned) {
        return new Kind<>(strategy + " treat of the root" + (conditioned ? " on" : ""), AgreeEntities.POST,
                PathReads.types(true).stream().filter(types -> types.get(0) == LEFT).toList(),
                types -> path(types, conditioned), TreatedRootReadsAgreeTest::refusal, c -> true, c -> false,
                c -> strategy == InheritanceType.JOINED, c -> Optional.empty());
    }

    /**
     * Hibernate's table admits no lift of a column below a treat, no {@code exists} of the treat itself and none
     * nested in one whose path holds it (R-VND-26, D-164), and the engine none in a custom predicate (D-156).
     */
    private static Optional<MqCode> refusal(Case c) {
        return c.reads().stream().anyMatch(read -> REFUSED.contains(read.site())
                || read.site() == Site.EXISTS && read.depth() == 1) ? Optional.of(MqCode.MQ4016) : Optional.empty();
    }

    /** The root as a depot, the post onward from it, and the next one. */
    private static List<Step> path(List<JoinType> types, boolean conditioned) {
        var steps = new ArrayList<Step>();
        TableField<Post, Depot> depot = AgreeEntities.POSTS.treat(Depot.class);
        steps.add(new Step(LEFT, depot, ColumnField.of(Object.class, depot, "grade", Integer.class), true,
                TreatedPathReadsAgreeTest::depot, Place::grade));
        TableField<?, Post> post = null;
        for (JoinType type : types.subList(1, types.size())) {
            TableField<?, Post> join = post == null ? TableField.join(depot, "onward", type)
                    : TableField.join(post, "next", type);
            Function<Place, Long> next = post == null ? Place::onward : Place::next;
            post = AgreeEntities.opened(join, conditioned);
            steps.add(new Step(type, post, ColumnField.of(Object.class, post, "code", Integer.class), false,
                    place -> AgreeEntities.target(AgreeEntities.POST, next.apply(place), conditioned), Place::code));
        }
        return steps;
    }
}
