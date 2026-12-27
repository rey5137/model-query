package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.LEFT;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;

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
import com.rey.modelquery.tck.src.PathReads.Stray;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** Every read of a query over a to-one path that treats one of its steps agrees (R-QA-19, AC-QA-13). */
class TreatedPathReadsAgreeTest {

    private static final Set<Site> REFUSED =
            EnumSet.complementOf(EnumSet.of(Site.SELECT, Site.ORDER, Site.FILTER));

    @Test
    void ac_qa_13_every_read_of_a_path_with_a_single_table_treat_agrees() {
        agree(InheritanceType.SINGLE_TABLE, 2139, 23445, Map.of());
    }

    @Test
    void ac_qa_13_every_read_of_a_path_with_a_joined_treat_agrees() {
        agree(InheritanceType.JOINED, 1993, 23445, Map.of(Defect.OTHERS_KEPT, 146, Defect.OTHERS_COUNTED, 109));
    }

    /** Without which a wrong join could change no row. */
    @Test
    void ac_qa_13_a_treated_step_finds_a_depot_another_post_none_and_a_depot_no_post_references()
            throws SQLException {
        var db = TckDatabases.get(TckTarget.h2());
        try (var factory = AgreeEntities.posts(db, InheritanceType.SINGLE_TABLE)) {
            assertThat(factory.isOpen()).isTrue();
            for (String step : List.of("agree_posts r left join agree_posts t on t.id = r.next_id",
                    "agree_posts r join agree_posts a on a.id = r.next_id left join agree_posts t on t.id = a.next_id",
                    "agree_posts r left join agree_posts t on t.id = r.onward_id where r.dtype = 'AgreeDepot'")) {
                assertThat(SourceJoinExecutionTest.rows(db, "select distinct coalesce(t.dtype, 'none') from " + step))
                        .as(step).containsExactlyInAnyOrder("AgreeDepot", "AgreeHalt", "none");
            }
            assertThat(SourceJoinExecutionTest.rows(db, "select d.id from agree_posts d where d.dtype = 'AgreeDepot'"
                    + " and not exists (select 1 from agree_posts r where r.next_id = d.id)")).isNotEmpty();
        }
    }

    private static void agree(InheritanceType strategy, int floor, int refused,
            Map<Defect, Integer> defects) {
        try (var factory = AgreeEntities.posts(TckDatabases.get(TckTarget.h2()), strategy)) {
            PathReads.run(factory, kind(strategy, 1, false), AgreeEntities.IDS)
                    .plus(PathReads.run(factory, kind(strategy, 1, true), AgreeEntities.IDS))
                    .plus(PathReads.run(factory, kind(strategy, 2, false), AgreeEntities.IDS))
                    .assertAgreed(floor, Map.of(MqCode.MQ4016, refused), defects);
        }
    }

    /** The paths whose step {@code treated} is a treat. */
    static Kind<Post> kind(InheritanceType strategy, int treated, boolean conditioned) {
        return new Kind<>(strategy + " treat at " + treated + (conditioned ? " on" : ""), AgreeEntities.POST,
                PathReads.types(true).stream().filter(types -> types.size() >= treated).toList(),
                types -> path(types, treated, conditioned), c -> refusal(c, treated),
                c -> c.depth(EnumSet.allOf(Site.class)) >= treated, c -> c.depth(EnumSet.of(Site.ORDER)) >= treated,
                c -> false, c -> strategy == InheritanceType.JOINED && keepsOthers(c, treated)
                        ? Optional.of(new Stray(treated,
                                place -> AgreeEntities.target(AgreeEntities.POST, place.next(), conditioned)))
                        : Optional.empty());
    }

    /**
     * Hibernate's table admits a bare select, order and predicate through a treated join and nothing else these sites
     * write (R-VND-26), so a page after a cursor, whose condition is an {@code or}, is refused under an order by one.
     */
    private static Optional<MqCode> refusal(Case c, int treated) {
        return c.depth(REFUSED) >= treated ? Optional.of(MqCode.MQ4016) : Optional.empty();
    }

    /**
     * On {@code JOINED}, Hibernate joins the subtype's table {@code LEFT} after a treat's {@code RIGHT} join, which so
     * keeps a row whose target is no depot, unless a filter or a later {@code INNER} or {@code RIGHT} step drops it. A
     * count that runs keeps it too. No post with such a target has the code that {@code NESTED_OR} asks of it.
     */
    // Open, not fixed here (D-419); drop this rule with its fix.
    private static boolean keepsOthers(Case c, int treated) {
        int depth = c.depth(EnumSet.allOf(Site.class));
        return depth >= treated && c.types().get(treated - 1) == RIGHT
                && c.depth(EnumSet.of(Site.FILTER)) < treated && c.depth(EnumSet.of(Site.NESTED_OR)) == 0
                // A missing prefix has no target of any subtype at the treated step.
                && c.depth(EnumSet.of(Site.NULL_IN_TO_MANY)) == 0
                && c.types().subList(treated, depth).stream().allMatch(type -> type == LEFT);
    }

    /** {@code place} as a treat finds it, null for a post that is no depot. */
    static Place depot(Place place) {
        return place == null || place.grade() == null ? null : place;
    }

    /** The next post at each step, as a depot at {@code treated}, whose next step is the post onward from it. */
    private static List<Step> path(List<JoinType> types, int treated, boolean conditioned) {
        var steps = new ArrayList<Step>();
        TableField<?, Post> post = AgreeEntities.POSTS;
        TableField<Post, Depot> depot = null;
        for (int step = 1; step <= types.size(); step++) {
            JoinType type = types.get(step - 1);
            TableField<?, Post> join = step == treated + 1 ? TableField.join(depot, "onward", type)
                    : TableField.join(post, "next", type);
            Function<Place, Long> next = step == treated + 1 ? Place::onward : Place::next;
            post = AgreeEntities.opened(join, conditioned);
            if (step == treated) {
                depot = post.treat(Depot.class);
                steps.add(new Step(type, depot, ColumnField.of(Object.class, depot, "grade", Integer.class), false,
                        place -> depot(AgreeEntities.target(AgreeEntities.POST, next.apply(place), conditioned)),
                        Place::grade));
            } else {
                steps.add(new Step(type, post, ColumnField.of(Object.class, post, "code", Integer.class), false,
                        place -> AgreeEntities.target(AgreeEntities.POST, next.apply(place), conditioned),
                        Place::code));
            }
        }
        return steps;
    }
}
