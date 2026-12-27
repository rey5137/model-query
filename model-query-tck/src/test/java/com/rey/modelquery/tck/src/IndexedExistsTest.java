package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.ListJoin;
import jakarta.persistence.criteria.MapJoin;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.hibernate.SessionFactory;

/** A card can occur at two positions on a board. Only one position passed the enclosing filter. */
class IndexedExistsTest {
    @Entity(name = "IndexedBoard")
    @Table(name = "mq_link_board")
    static class Board {
        @Id Long id;

        @ManyToOne Card featured;
        @Embedded Placement placement;

        @ElementCollection
        @CollectionTable(name = "mq_board_marks", joinColumns = @JoinColumn(name = "board_id"))
        List<Placement> marks = new ArrayList<>();

        @ManyToMany
        @JoinTable(name = "mq_board_tags", joinColumns = @JoinColumn(name = "board_id"),
                inverseJoinColumns = @JoinColumn(name = "card_id"))
        Set<Card> tags = new HashSet<>();

        @ManyToMany
        @JoinTable(name = "mq_board_bag", joinColumns = @JoinColumn(name = "board_id"),
                inverseJoinColumns = @JoinColumn(name = "card_id"))
        Collection<Card> bag = new ArrayList<>();

        @ManyToMany
        @JoinTable(name = "mq_board_plain", joinColumns = @JoinColumn(name = "board_id"),
                inverseJoinColumns = @JoinColumn(name = "card_id"))
        List<Card> plain = new ArrayList<>();

        @ManyToMany
        @JoinTable(name = "mq_board_slots", joinColumns = @JoinColumn(name = "board_id"),
                inverseJoinColumns = @JoinColumn(name = "card_id"))
        @MapKeyColumn(name = "slot_no")
        Map<Integer, Card> slots = new HashMap<>();

        @ManyToMany
        @JoinTable(name = "mq_board_cards", joinColumns = @JoinColumn(name = "board_id"),
                inverseJoinColumns = @JoinColumn(name = "card_id"))
        @OrderColumn(name = "slot_no")
        List<Card> cards = new ArrayList<>();

        @OneToMany
        @JoinTable(name = "mq_board_owned", joinColumns = @JoinColumn(name = "board_id"),
                inverseJoinColumns = @JoinColumn(name = "card_id"))
        @OrderColumn(name = "slot_no")
        List<Card> owned = new ArrayList<>();

        @OneToMany
        @JoinTable(name = "mq_board_unsorted", joinColumns = @JoinColumn(name = "board_id"),
                inverseJoinColumns = @JoinColumn(name = "card_id"))
        List<Card> unsorted = new ArrayList<>();

        @OneToMany
        @JoinTable(name = "mq_board_named", joinColumns = @JoinColumn(name = "board_id"),
                inverseJoinColumns = @JoinColumn(name = "card_id"))
        @MapKeyColumn(name = "slot_no")
        Map<Integer, Card> named = new HashMap<>();
    }

    @Entity(name = "IndexedCard")
    @Table(name = "mq_link_card")
    static class Card {
        @Id Long id;
        @ManyToOne Card next;
    }

    @Entity(name = "IndexedSpecialCard")
    static class SpecialCard extends Card {}

    @Embeddable
    static class Placement {
        Long positionNo;
        @ManyToOne Card next;
    }

    private static UnaryOperator<Filters<Object>> at(TableField<Board, Card> cards, int position) {
        return f -> f.add((ctx, cb) -> {
            Object row = cards.resolve(ctx);
            return cb.equal(row instanceof MapJoin<?, ?, ?> map ? map.key() : ((ListJoin<?, ?>) row).index(), position);
        });
    }

    static SessionFactory boards(TckDatabase db) {
        var factory = AgreeEntities.schema(db, null, Board.class, Card.class, SpecialCard.class);
        factory.inTransaction(em -> {
            var first = new SpecialCard();
            first.id = 1L;
            first.next = first;
            em.persist(first);
            var last = new Card();
            last.id = 2L;
            em.persist(last);
            var board = new Board();
            board.id = 1L;
            board.featured = first;
            for (long position : List.of(0L, 1L)) {
                var mark = new Placement();
                mark.positionNo = position;
                mark.next = first;
                board.marks.add(mark);
                board.placement = mark;
            }
            board.tags.addAll(List.of(first, last));
            board.bag.addAll(List.of(first, first, last));
            board.plain.addAll(List.of(first, first, last));
            board.slots.put(0, first);
            board.slots.put(1, first);
            board.cards.addAll(List.of(first, first));
            board.owned.addAll(List.of(first, last));
            board.unsorted.addAll(List.of(first, last));
            board.named.put(0, first);
            board.named.put(1, last);
            em.persist(board);
            // Only one of the two predicates can match each single-card board.
            for (long id : List.of(3L, 4L)) {
                var only = new Card();
                only.id = id;
                only.next = id == 3 ? first : null;
                em.persist(only);
                var single = new Board();
                single.id = id;
                single.featured = only;
                single.slots.put(0, only);
                single.cards.add(only);
                single.tags.add(only);
                single.bag.add(only);
                single.plain.add(only);
                single.owned.add(only);
                single.unsorted.add(only);
                single.named.put(0, only);
                em.persist(single);
            }
        });
        return factory;
    }

    @TckTest
    void ac_flt_61_one_to_many_finds_the_only_link_to_each_child(TckDatabase db) throws SQLException {
        try (var factory = boards(db); var session = factory.openSession()) {
            for (String name : List.of("owned", "named", "unsorted")) {
                var cards = TableField.<Board, Card>join(TableField.root(Board.class), name, INNER);
                var next = TableField.<Card, Card>join(cards, "next", LEFT);
                var id = ColumnField.of(Object.class, next, "id", Long.class);
                String sql = "exists (select 1 from mq_board_" + name + " l join mq_link_card c on c.id = l.card_id"
                        + " where l.board_id = s.id and c.next_id ";
                ExistsReads.check(db, session, Board.class, "mq_link_board", f -> f.exists(cards,
                        i -> i.exists(cards, k -> k.add((ctx, cb) -> cb.isNull(id.path(ctx))))), sql + "is null)");
                ExistsReads.check(db, session, Board.class, "mq_link_board", f -> f.exists(cards,
                        i -> i.exists(cards, k -> k.add((ctx, cb) -> cb.isNotNull(id.path(ctx))))),
                        sql + "is not null)");
            }
        }
    }

    @TckTest
    void ac_flt_61_a_condition_cannot_change_links_on_the_lazy_lookup(TckDatabase db) throws SQLException {
        try (var factory = boards(db); var session = factory.openSession()) {
            for (String name : List.of("slots", "cards", "owned", "named")) {
                var cards = TableField.<Board, Card>join(TableField.root(Board.class), name, INNER)
                        .as("selected").on((row, cb) -> cb.equal(row instanceof MapJoin<?, ?, ?> map
                                ? map.key() : ((ListJoin<?, ?>) row).index(), 0));
                var keyed = TableField.<Card, Card>join(cards, "next", LEFT).as("keyed").on((row, cb) -> {
                    Object parent = ((Join<?, ?>) row).getParent();
                    return cb.equal(parent instanceof MapJoin<?, ?, ?> map ? map.key()
                            : ((ListJoin<?, ?>) parent).index(), 1);
                });
                var id = ColumnField.of(Object.class, keyed, "id", Long.class);
                for (boolean typed : List.of(true, false)) {
                    UnaryOperator<Filters<Object>> read = f -> f.exists(cards,
                            i -> (typed ? i : at(cards, 0).apply(i)).exists(cards, k -> k.isNotNull(id)));
                    if (name.equals("slots") || name.equals("cards")) {
                        ExistsReads.refused(factory, Board.class, MqCode.MQ1325,
                                () -> ExistsReads.query(Board.class, read));
                    } else {
                        ExistsReads.check(db, session, Board.class, "mq_link_board", read,
                                "exists (select 1 from mq_board_" + name + " l join mq_link_card c on c.id = l.card_id"
                                        + " where l.board_id = s.id and l.slot_no = 0 and l.slot_no = 1"
                                        + " and c.next_id is not null)");
                    }
                }
            }
        }
    }

    @TckTest
    void ac_flt_61_the_nested_test_reads_the_same_link(TckDatabase db) throws SQLException {
        try (var factory = boards(db); var session = factory.openSession()) {
            for (String name : List.of("slots", "cards", "owned", "named")) {
                var cards = TableField.<Board, Card>join(TableField.root(Board.class), name, INNER);
                var next = TableField.<Card, Card>join(cards, "next", INNER);
                var alias = TableField.<Card, Card>join(cards, "next", LEFT).as("other");
                var id = ColumnField.of(Object.class, alias, "id", Long.class);
                if (name.equals("slots") || name.equals("cards")) {
                    ExistsReads.refused(factory, Board.class, MqCode.MQ1325, () -> ExistsReads.query(Board.class,
                            f -> f.exists(cards, i -> i.exists(next, k -> k.add((ctx, cb) ->
                                    cb.isNull(id.path(ctx)))))));
                }
                String sql = "exists (select 1 from mq_board_" + name + " l join mq_link_card c on c.id = l.card_id"
                        + " where l.board_id = s.id and ";
                String firstSlot = sql + "l.slot_no = 0 and ";
                ExistsReads.check(db, session, Board.class, "mq_link_board", f -> f.exists(cards,
                        i -> at(cards, 0).apply(i).exists(next, at(cards, 1))),
                        firstSlot + "c.next_id is not null and l.slot_no = 1)");
                ExistsReads.check(db, session, Board.class, "mq_link_board", f -> f.exists(cards,
                        i -> at(cards, 0).apply(i).notExists(next, at(cards, 1))),
                        firstSlot + "not (c.next_id is not null and l.slot_no = 1))");
                ExistsReads.check(db, session, Board.class, "mq_link_board", f -> f.exists(cards,
                        i -> at(cards, 0).apply(i).exists(cards, k -> k.isNotNull(id))),
                        firstSlot + "c.next_id is not null)");
                ExistsReads.check(db, session, Board.class, "mq_link_board", f -> f.exists(cards,
                        i -> i.exists(cards, k -> k.isNotNull(id))),
                        sql + "c.next_id is not null)");
            }
        }
    }
}
