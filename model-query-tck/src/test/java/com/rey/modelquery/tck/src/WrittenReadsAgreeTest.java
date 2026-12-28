package com.rey.modelquery.tck.src;

import static com.rey.modelquery.tck.src.PathReads.Site.CASE;
import static com.rey.modelquery.tck.src.PathReads.Site.EXISTS;
import static com.rey.modelquery.tck.src.PathReads.Site.FILTER;
import static com.rey.modelquery.tck.src.PathReads.Site.IN_TO_MANY;
import static com.rey.modelquery.tck.src.PathReads.Site.LIFT;
import static com.rey.modelquery.tck.src.PathReads.Site.NESTED_OR;
import static com.rey.modelquery.tck.src.PathReads.Site.NULL_IN_TO_MANY;
import static com.rey.modelquery.tck.src.PathReads.Site.OR;
import static com.rey.modelquery.tck.src.PathReads.Site.ORDER;
import static com.rey.modelquery.tck.src.PathReads.Site.OR_TO_MANY;
import static com.rey.modelquery.tck.src.PathReads.Site.SELECT;
import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.src.PathReads.Case;
import com.rey.modelquery.tck.src.PathReads.Kind;
import com.rey.modelquery.tck.src.PathReads.Read;
import com.rey.modelquery.tck.src.PathReads.Site;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.hibernate.SessionFactory;

/**
 * A few of the enumeration's queries of each kind list the rows of SQL written by hand, and every read of them agrees,
 * on every vendor (R-QA-19, AC-QA-13).
 */
class WrittenReadsAgreeTest {

    /** A case of {@code kind} and the SQL that lists its rows: the root's id, then what the sites select. */
    private record Written<E>(Kind<E> kind, Case of, String sql) {}

    @TckTest
    void ac_qa_13_reads_of_a_stop_s_paths_return_the_rows_of_written_sql(TckDatabase db) throws SQLException {
        var toOne = ToOneReadsAgreeTest.kind(false);
        var opened = ToOneReadsAgreeTest.kind(true);
        var embedded = EmbeddableReadsAgreeTest.kind(false);
        var first = EntityJoinReadsAgreeTest.kind(1, 1, false);
        var both = EntityJoinReadsAgreeTest.kind(1, 2, false);
        String next = " join agree_stops a on a.id = r.next_id";
        String after = " join agree_stops b on b.id = a.next_id";
        String visited = "exists (select 1 from agree_visits v where v.stop_id = r.id and v.quantity >= 5";
        try (var factory = AgreeEntities.stops(db)) {
            assertAsWritten(db, factory, List.of(
                    new Written<>(opened, of(List.of(LEFT, INNER), SELECT, 2, LIFT, 1), "select r.id, b.code,"
                            + " (select count(*) from agree_stops s where s.code = a.code) from agree_stops r left"
                            + next + " and a.opened = true" + after + " and b.opened = true"),
                    new Written<>(toOne, of(List.of(RIGHT), SELECT, 1, OR, 1),
                            "select r.id, a.code from agree_stops r right" + next + " where a.code = 2 or r.id <= 7"),
                    new Written<>(toOne, of(List.of(RIGHT), LIFT, 1, EXISTS, 1), "select r.id, (select count(*)"
                            + " from agree_stops s where s.code = a.code) from agree_stops r left" + next
                            + " where exists (select 1 from agree_stops x where x.id = r.next_id"
                            + " and x.code in (1, 2))"),
                    new Written<>(toOne, of(List.of(INNER, LEFT), OR_TO_MANY, 2, EXISTS, 1), "select r.id"
                            + " from agree_stops r left" + next + " left" + after + " where (b.code = 2 or " + visited
                            + ")) and a.code in (1, 2)"),
                    new Written<>(toOne, of(List.of(RIGHT, INNER), NESTED_OR, 2, FILTER, 1), "select r.id"
                            + " from agree_stops r" + next + " left" + after
                            + " where (a.code = 3 or b.code = 1) and a.code in (1, 2)"),
                    new Written<>(embedded, of(List.of(LEFT, INNER), ORDER, 2, FILTER, 1), "select r.id"
                            + " from agree_stops r join agree_stops n on n.id = r.near_id where r.link_mark in (1, 2)"
                            + " order by n.code, r.id"),
                    new Written<>(opened, of(List.of(LEFT), SELECT, 1, NULL_IN_TO_MANY, 1),
                            "select r.id, a.code from agree_stops r left" + next + " and a.opened = true"
                                    + " where " + visited + ") and a.code is null"),
                    new Written<>(first, of(List.of(LEFT, INNER), CASE, 2, IN_TO_MANY, 1), "select r.id,"
                            + " case when b.code = 2 then 'yes' else 'no' end from agree_stops r left" + next + after
                            + " where " + visited + " and a.code is not null)"),
                    new Written<>(first, of(List.of(LEFT, RIGHT), EXISTS, 2, SELECT, 1), "select r.id, a.code"
                            + " from agree_stops r left" + next + " where exists (select 1 from agree_stops b"
                            + " where b.id = a.next_id and b.code in (1, 2))"),
                    new Written<>(first, of(List.of(INNER, LEFT), LIFT, 2, OR, 2), "select r.id, (select count(*)"
                            + " from agree_stops s where s.code = b.code) from agree_stops r" + next + " left" + after
                            + " where b.code = 2 or r.id <= 7"),
                    new Written<>(both, of(List.of(LEFT, LEFT), ORDER, 2, OR_TO_MANY, 1), "select r.id"
                            + " from agree_stops r left" + next + " left" + after + " where a.code = 2 or " + visited
                            + ") order by case when b.code is null then 1 else 0 end, b.code, r.id"),
                    new Written<>(toOne, of(List.of(LEFT, RIGHT), SELECT, 2), "select r.id, b.code"
                            + " from agree_stops r left" + next + " right" + after),
                    new Written<>(opened, of(List.of(INNER, RIGHT), SELECT, 2, CASE, 1), "select r.id, b.code,"
                            + " case when a.code = 2 then 'yes' else 'no' end from agree_stops r" + next
                            + " and a.opened = true right" + after + " and b.opened = true"),
                    new Written<>(first, of(List.of(LEFT, RIGHT), FILTER, 2, LIFT, 2), "select r.id, (select count(*)"
                            + " from agree_stops s where s.code = b.code) from agree_stops r left" + next + " right"
                            + after + " where b.code in (1, 2)")));
        }
    }

    @TckTest
    void ac_qa_13_reads_of_a_treat_return_the_rows_of_written_sql(TckDatabase db) throws SQLException {
        for (var strategy : List.of(InheritanceType.SINGLE_TABLE, InheritanceType.JOINED)) {
            var root = TreatedRootReadsAgreeTest.kind(strategy, false);
            String depots = strategy == InheritanceType.JOINED
                    ? "(select p.*, d.grade, d.onward_id from agree_posts p join AgreeDepot d on d.id = p.id)"
                    : "(select p.* from agree_posts p where p.dtype = 'AgreeDepot')";
            String asDepot = " from agree_posts r left join " + depots + " d on d.id = r.id";
            try (var factory = AgreeEntities.posts(db, strategy)) {
                if (strategy == InheritanceType.SINGLE_TABLE) {
                    PathReads.refused(factory, TreatedPathReadsAgreeTest.kind(strategy, 1, false), AgreeEntities.IDS,
                            of(List.of(LEFT, INNER), SELECT, 1, FILTER, 2), MqCode.MQ4016);
                }
                assertAsWritten(db, factory, List.of(
                        new Written<>(root, of(List.of(LEFT, INNER), SELECT, 1, EXISTS, 2), "select r.id, d.grade"
                                + asDepot + " where exists (select 1 from agree_posts o where o.id = d.onward_id"
                                + " and o.code in (1, 2))"),
                        new Written<>(root, of(List.of(LEFT, RIGHT), CASE, 1, OR, 2), "select r.id,"
                                + " case when r.id <= 7 then d.grade else 0 end" + asDepot
                                + " right join agree_posts o on o.id = d.onward_id where o.code = 2 or r.id <= 7"),
                        new Written<>(TreatedPathReadsAgreeTest.kind(strategy, 1, false), of(List.of(
                                strategy == InheritanceType.SINGLE_TABLE ? INNER : LEFT, INNER), SELECT, 1, FILTER, 2),
                                "select r.id, a.grade from agree_posts r left join " + depots
                                + " a on a.id = r.next_id join agree_posts o on o.id = a.onward_id"
                                + " where o.code in (1, 2)"),
                        new Written<>(TreatedPathReadsAgreeTest.kind(strategy, 2, false), of(List.of(RIGHT, LEFT),
                                SELECT, 2, ORDER, 1), "select r.id, b.grade from agree_posts r right join agree_posts a"
                                + " on a.id = r.next_id left join " + depots + " b on b.id = a.next_id"
                                + " order by a.code, r.id")));
            }
        }
    }

    /** {@code RIGHT} is the caller's choice of join, so an {@code or} turns only {@code INNER} into {@code LEFT}. */
    @TckTest
    void ac_qa_13_an_or_over_a_right_path_lists_no_row_without_a_target(TckDatabase db) throws SQLException {
        String sql = "select r.id from agree_stops r %s join agree_stops a on a.id = r.next_id"
                + " where a.code = 2 or r.id <= 7";
        try (var factory = AgreeEntities.stops(db)) {
            var kind = ToOneReadsAgreeTest.kind(false);
            assertAsWritten(db, factory, List.of(
                    new Written<>(kind, of(List.of(RIGHT), OR, 1), sql.formatted("right")),
                    new Written<>(kind, of(List.of(INNER), OR, 1), sql.formatted("left")),
                    new Written<>(kind, of(List.of(LEFT), OR, 1), sql.formatted("left"))));
            // The first stop has no next one, and its id satisfies the other branch.
            assertThat(SourceJoinExecutionTest.rows(db, sql.formatted("left"))).contains("1");
            assertThat(SourceJoinExecutionTest.rows(db, sql.formatted("right"))).doesNotContain("1");
        }
    }

    private static Case of(List<JoinType> types, Site site, int depth) {
        return new Case(types, new Read(site, depth), null);
    }

    private static Case of(List<JoinType> types, Site first, int depth, Site second, int other) {
        return new Case(types, new Read(first, depth), new Read(second, other));
    }

    private static <E> void assertAsWritten(TckDatabase db, SessionFactory factory, List<Written<E>> shapes)
            throws SQLException {
        for (var shape : shapes) {
            PathReads.run(factory, shape.kind(), AgreeEntities.IDS, shape.of(),
                    SourceJoinExecutionTest.rows(db, shape.sql())).assertAgreed(1, Map.of(), Map.of());
        }
    }
}
