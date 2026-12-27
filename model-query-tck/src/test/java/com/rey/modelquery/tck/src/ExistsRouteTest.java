package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.src.IndexedExistsTest.Board;
import com.rey.modelquery.tck.src.IndexedExistsTest.Card;
import com.rey.modelquery.tck.src.IndexedExistsTest.Placement;
import com.rey.modelquery.tck.src.IndexedExistsTest.SpecialCard;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.ListJoin;
import jakarta.persistence.criteria.MapJoin;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.hibernate.Session;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** AC-FLT-61. The same card can be reached twice, even below a link with a unique child. */
class ExistsRouteTest {
    private static final TableField<?, Board> BOARD = TableField.root(Board.class);
    private static final TableField<?, Card> CARD = TableField.root(Card.class);

    private enum Read { LINK, MISSING, PRESENT, CONDITION }
    private enum Custom { INSIDE, OUTSIDE, BOTH }

    private record Route(String attribute, boolean below, boolean through) {
        TableField<?, ? extends Card> path() {
            if (attribute.equals("placement") || attribute.equals("marks")) {
                var component = TableField.<Board, Placement>join(BOARD, attribute, INNER);
                return TableField.join(component, "next", INNER);
            }
            if (attribute.equals("treated")) {
                return TableField.<Board, Card>join(BOARD, "featured", INNER).treat(SpecialCard.class);
            }
            var card = TableField.<Board, Card>join(BOARD, attribute, INNER);
            return below ? TableField.join(card, "next", INNER) : card;
        }

        MqCode refusal(Read read) {
            return switch (attribute) {
                case "treated" -> MqCode.MQ4016;
                case "slots", "cards", "marks" -> read == Read.CONDITION ? MqCode.MQ1325 : null;
                default -> null;
            };
        }

        boolean indexed() {
            return attribute.equals("cards") || attribute.equals("slots") || attribute.equals("owned");
        }

        Expression<?> link(Object row) {
            var join = (Join<?, ?>) row;
            if (attribute.equals("marks") || attribute.equals("placement")) {
                return join.getParent().get("positionNo");
            }
            if (below) {
                return join.getParent().get("id");
            }
            if (indexed()) {
                return join instanceof MapJoin<?, ?, ?> map ? map.key() : ((ListJoin<?, ?>) join).index();
            }
            return join.get("id");
        }

        String from() {
            String source = switch (attribute) {
                case "featured", "treated" -> "mq_link_board l join mq_link_card c on c.id = l.featured_id";
                case "placement" -> "mq_link_board l join mq_link_card c on c.id = l.next_id";
                case "marks" -> "mq_board_marks l join mq_link_card c on c.id = l.next_id";
                default -> "mq_board_" + attribute + " l " + (below
                        ? "join mq_link_card p on p.id = l.card_id join mq_link_card c on c.id = p.next_id"
                        : "join mq_link_card c on c.id = l.card_id");
            };
            return source + " left join mq_link_card n on n.id = c.next_id where "
                    + (source.startsWith("mq_link_board") ? "l.id" : "l.board_id") + " = s.id"
                    + (attribute.equals("treated") ? " and c.dtype = 'IndexedSpecialCard'" : "");
        }

        String key() {
            if (attribute.equals("marks") || attribute.equals("placement")) {
                return "l.positionNo";
            }
            return below ? "p.id" : indexed() ? "l.slot_no" : "c.id";
        }

        int first() {
            return key().startsWith("l.") ? 0 : 1;
        }

        String condition(Read read, Custom custom, boolean negative) {
            String test = switch (read) {
                case LINK -> "c.next_id is not null" + (custom == Custom.OUTSIDE ? "" : " and " + key() + " = "
                        + (first() + 1));
                case MISSING -> "n.next_id is null";
                case PRESENT -> "n.next_id is not null";
                case CONDITION -> "n.next_id is not null and " + key() + " = " + (first() + 1);
            };
            String outer = custom == Custom.INSIDE ? "" : " and " + key() + " = " + first();
            if (through && read != Read.LINK) {
                outer += " and c.next_id is not null";
            }
            return outer + (negative ? " and not (" : " and (") + test + ")";
        }

        UnaryOperator<Filters<Object>> filter(Read read, Custom custom, boolean negative) {
            var card = through ? CARD : path();
            var next = TableField.join(card, "next", INNER);
            var lookup = through ? next : card;
            var parent = through ? lookup : TableField.join(card, "next", LEFT);
            var side = TableField.join(parent, "next", LEFT).as("side");
            if (read == Read.CONDITION) {
                side = side.on((target, cb) -> {
                    Object firstJoin = ((Join<?, ?>) target).getParent();
                    return cb.equal(link(((Join<?, ?>) firstJoin).getParent()), first() + 1);
                });
            }
            var id = ColumnField.of(Object.class, side, "id", Long.class);
            UnaryOperator<Filters<Object>> inner = switch (read) {
                case LINK -> custom == Custom.OUTSIDE
                        ? f -> f.isNotNull(ColumnField.of(Object.class, next, "id", Long.class))
                        : f -> f.add((ctx, cb) -> cb.equal(link(card.resolve(ctx)), first() + 1));
                case MISSING -> custom == Custom.OUTSIDE ? f -> f.isNull(id)
                        : f -> f.add((ctx, cb) -> cb.isNull(id.path(ctx)));
                default -> custom == Custom.OUTSIDE ? f -> f.isNotNull(id)
                        : f -> f.add((ctx, cb) -> cb.isNotNull(id.path(ctx)));
            };
            var path = read == Read.LINK ? next : lookup;
            UnaryOperator<Filters<Object>> outer = f -> {
                if (custom != Custom.INSIDE) {
                    f = f.add((ctx, cb) -> cb.equal(link(card.resolve(ctx)), first()));
                }
                return negative ? f.notExists(path, inner) : f.exists(path, inner);
            };
            if (through && read == Read.LINK) {
                return outer;
            }
            return f -> f.exists(lookup, outer);
        }
    }

    private static Stream<Route> routes() {
        return Stream.of(false, true).flatMap(through -> Stream.of("featured", "placement", "owned", "tags",
                "bag", "plain", "cards", "slots", "marks", "treated").flatMap(name -> {
                    var route = new Route(name, false, through);
                    return switch (name) {
                        case "owned", "tags", "bag", "plain", "cards", "slots" ->
                                Stream.of(route, new Route(name, true, through));
                        default -> Stream.of(route);
                    };
                }));
    }

    private record Cards(TableField<?, ?> path) implements ChildField<Object, Object> {
        public String name() { return "cards"; }
        public ColumnField<Object, ?, ?> key() { return ColumnField.of(Object.class, BOARD, "id", Long.class); }
        public Optional<ColumnField<Object, ?, ?>> foreignKey() { return Optional.empty(); }
        public Optional<TableField<?, ?>> through() { return Optional.of(path); }
        public boolean isToMany() { return true; }
        public ModelQuery.Builder<?, ?, Object> query() { return ExistsReads.query(Card.class, f -> f); }
        public Object with(Object board, List<Object> cards) { return board.toString() + cards; }
    }

    private static void check(TckDatabase db, Session session, Route route, MqCode refusal, String condition,
            UnaryOperator<Filters<Object>> filter) throws SQLException {
        var executor = ModelQueryExecutor.create(session, Board.class, ModelQueryConfig.defaults());
        String scan = route.from() + condition;
        if (!route.through) {
            var expected = SourceJoinExecutionTest.rows(db,
                    "select s.id from mq_link_board s where exists (select 1 from " + scan + ") order by s.id");
            if (refusal != null) {
                ExistsReads.refused(session.getSessionFactory(), Board.class, refusal,
                        () -> ExistsReads.query(Board.class, filter));
                return;
            }
            var query = ExistsReads.query(Board.class, filter).build();
            assertThat(executor.list(query, Limit.unlimited())).as(scan).isEqualTo(expected);
            assertThat(executor.count(query)).as(scan).isEqualTo(expected.size());
            return;
        }
        var expected = new ArrayList<String>();
        for (String id : SourceJoinExecutionTest.rows(db, "select id from mq_link_board order by id")) {
            var children = SourceJoinExecutionTest.rows(db, "select distinct c.id from "
                    + scan.replace("s.id", id) + " order by c.id");
            expected.add(children.isEmpty() ? id : id + children);
        }
        var parent = SelectSet.of(ColumnField.of(Object.class, BOARD, "id", Long.class));
        var child = SelectSet.of(ColumnField.of(Object.class, CARD, "id", Long.class));
        var query = ExistsReads.query(Board.class, f -> f).fetch(FetchPlan.of(parent)
                .child(new Cards(route.path()), FetchPlan.of(child), q -> q.where(filter))).build();
        if (refusal != null) {
            assertThatThrownBy(() -> executor.list(query, Limit.unlimited()))
                    .isInstanceOfSatisfying(ModelQueryException.class, e -> assertThat(e.code()).isEqualTo(refusal));
        } else {
            assertThat(executor.list(query, Limit.unlimited())).as(scan).isEqualTo(expected);
        }
    }

    @ParameterizedTest
    @MethodSource("routes")
    void ac_flt_61_each_step_preserves_the_link(Route route) throws SQLException {
        var db = TckDatabases.get(TckTarget.h2());
        try (var factory = IndexedExistsTest.boards(db); var session = factory.openSession()) {
            factory.inTransaction(em -> em.find(Card.class, 2L).next = em.find(Card.class, 1L));
            int matches = 0;
            for (var read : Read.values()) {
                for (var custom : Custom.values()) {
                    for (boolean negative : List.of(false, true)) {
                        MqCode refusal = route.refusal(read);
                        check(db, session, route, refusal, route.condition(read, custom, negative),
                                route.filter(read, custom, negative));
                        if (refusal == null) {
                            matches++;
                        }
                    }
                }
            }
            int expected = switch (route.attribute) {
                case "treated" -> 0;
                case "cards", "slots", "marks" -> 18;
                default -> 24;
            };
            assertThat(matches).as(route.toString()).isEqualTo(expected);
        }
    }
}
