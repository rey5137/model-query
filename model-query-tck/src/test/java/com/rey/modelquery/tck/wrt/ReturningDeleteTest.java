package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.MysqlStreamingMode;
import com.rey.modelquery.jpa.spi.WriteStatement;
import com.rey.modelquery.jpa.vendor.VendorResolver;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.SoftDelete;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Assumptions;

/** Hibernate's bulk delete plan can do more than its translated delete statement (D-371). */
class ReturningDeleteTest {

    @TckTest
    void ac_wrt_42_plain_delete_flags_the_rows_of_a_soft_delete_entity(TckDatabase db) {
        try (SessionFactory sf = factory(db)) {
            sf.inTransaction(em -> {
                deleteFirstOfTwoNotes(em);
                assertThat(count(em, "mq_note where deleted = true")).isOne();
                assertThat(count(em, "mq_note")).isEqualTo(2);
            });
        }
    }

    @TckTest
    void ac_wrt_42_update_returning_changes_and_returns_only_live_rows(TckDatabase db) {
        try (SessionFactory sf = factory(db)) {
            assumeReturns(sf, WriteStatement.UPDATE);
            sf.inTransaction(em -> {
                deleteFirstOfTwoNotes(em);
                var notes = new Writes<>(em, Note.class);
                var update = ModelUpdate.builder(notes.root).primaryKey(PrimaryKey.of(notes.id))
                        .set(notes.score, 9).all().build();
                assertThat(notes.executor.updateReturning(update, notes.query)).containsExactly(new Row(2L, 9));
                assertThat(count(em, "mq_note where deleted = true and score = 1")).isOne();
                assertThat(count(em, "mq_note where deleted = false and score = 9")).isOne();
            });
        }
    }

    private static void deleteFirstOfTwoNotes(EntityManager em) {
        em.persist(new Note(1L));
        em.persist(new Note(2L));
        em.flush();
        em.clear();
        var notes = new Writes<>(em, Note.class);
        assertThat(notes.executor.delete(ModelDelete.builder(notes.root).primaryKey(PrimaryKey.of(notes.id))
                .where(f -> f.eq(notes.id, 1L)).build())).isEqualTo(1);
    }

    @TckTest
    void ac_wrt_42_plain_delete_cleans_the_collection_table(TckDatabase db) {
        try (SessionFactory sf = factory(db)) {
            sf.inTransaction(em -> {
                var book = new Book();
                book.tags.add("history");
                em.persist(book);
                em.flush();
                em.clear();
                assertThat(count(em, "mq_tag")).isOne();
                var books = new Writes<>(em, Book.class);
                assertThat(books.executor.delete(books.delete)).isOne();
                assertThat(count(em, "mq_tag")).isZero();
            });
        }
    }

    @TckTest
    void ac_vnd_14_a_one_to_many_without_its_own_table_allows_delete_returning(TckDatabase db) {
        try (SessionFactory sf = factory(db)) {
            assumeReturns(sf, WriteStatement.DELETE);
            sf.inTransaction(em -> {
                em.persist(new Shelf());
                em.persist(new Room());
                em.flush();
                em.clear();
                var shelves = new Writes<>(em, Shelf.class);
                assertThat(shelves.executor.deleteReturning(shelves.delete, shelves.query))
                        .as("mappedBy").containsExactly(new Row(1L, 1));
                var rooms = new Writes<>(em, Room.class);
                assertThat(rooms.executor.deleteReturning(rooms.delete, rooms.query))
                        .as("@JoinColumn").containsExactly(new Row(1L, 1));
            });
        }
    }

    @TckTest
    void ac_wrt_43_insert_returning_still_works_with_a_collection_table(TckDatabase db) {
        try (SessionFactory sf = factory(db)) {
            assumeReturns(sf, WriteStatement.INSERT);
            sf.inTransaction(em -> {
                var books = new Writes<>(em, Book.class);
                var row = new Row(5L, 3);
                assertThat(books.executor.insertReturning(books.insert(row), books.query)).containsExactly(row);
            });
        }
    }

    @TckTest
    void ac_wrt_43_returning_and_plain_insert_both_need_a_default_for_the_soft_delete_indicator(TckDatabase db) {
        try (SessionFactory sf = factory(db)) {
            assumeReturns(sf, WriteStatement.INSERT);
            var insert = sf.fromTransaction(em -> new Writes<>(em, Note.class).insert(new Row(5L, 3)));
            assertAll(
                    () -> assertMissingIndicator(() -> sf.inTransaction(em ->
                            new Writes<>(em, Note.class).executor.insert(insert))),
                    () -> assertMissingIndicator(() -> sf.inTransaction(em -> {
                        var notes = new Writes<>(em, Note.class);
                        notes.executor.insertReturning(insert, notes.query);
                    })));
        }
    }

    private static void assertMissingIndicator(Runnable insert) {
        assertThatThrownBy(insert::run).isInstanceOfSatisfying(ConstraintViolationException.class, failure -> {
            assertThat(failure.getSQLState()).isEqualTo("23502");
            assertThat(failure.getMessage()).containsIgnoringCase("deleted");
        });
    }

    @TckTest
    void ac_wrt_42_soft_delete_refuses_returning_before_the_flush(TckDatabase db) {
        try (SessionFactory sf = factory(db)) {
            sf.inTransaction(em -> em.persist(new Note(1L)));
            refused(sf, Note.class, "soft delete");
        }
    }

    @TckTest
    void ac_vnd_14_collection_tables_anywhere_in_the_hierarchy_refuse_delete_returning(TckDatabase db) {
        try (SessionFactory sf = factory(db)) {
            assertAll(() -> refused(sf, Book.class, "collection table"),
                    () -> refused(sf, Edition.class, "collection table"),
                    () -> refused(sf, Author.class, "collection table"),
                    () -> refused(sf, Publication.class, "collection table"),
                    () -> refused(sf, Novel.class, "collection table"),
                    () -> refused(sf, Album.class, "collection table"),
                    () -> refused(sf, Box.class, "collection table"),
                    () -> refused(sf, Store.class, "collection table"));
        }
    }

    private static <E> void refused(SessionFactory sf, Class<E> entity, String reason) {
        boolean supported = returns(sf, WriteStatement.DELETE);
        sf.inTransaction(em -> {
            var pending = new Shelf();
            em.persist(pending);
            em.flush();
            pending.score = 7;
            var writes = new Writes<>(em, entity);
            var stats = sf.getStatistics();
            stats.clear();
            var failure = assertThatThrownBy(() -> writes.executor.deleteReturning(writes.delete, writes.query))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011))
                    .hasMessageContaining(entity.getSimpleName());
            if (supported) {
                failure.hasMessageContaining(reason).hasMessageContaining("read the rows, then delete");
            }
            assertThat(stats.getFlushCount()).isZero();
            assertThat(stats.getPrepareStatementCount()).isZero();
            assertThat(em.isDirty()).isTrue();
            em.remove(pending);
        });
    }

    private static long count(EntityManager em, String from) {
        return ((Number) em.createNativeQuery("select count(*) from " + from).getSingleResult()).longValue();
    }

    private static boolean returns(SessionFactory sf, WriteStatement kind) {
        return VendorResolver.resolve(sf, Optional.empty(), MysqlStreamingMode.ROW_BY_ROW).profile()
                .returning(kind).isPresent();
    }

    private static void assumeReturns(SessionFactory sf, WriteStatement kind) {
        Assumptions.assumeTrue(returns(sf, kind), "the vendor returns no rows of a " + kind + " (MQ4011)");
    }

    private static SessionFactory factory(TckDatabase db) {
        var cfg = new Configuration();
        List.of(Note.class, Book.class, Shelf.class, Edition.class, Author.class, Publication.class,
                Magazine.class, Novel.class, Album.class, Box.class, Store.class, Room.class)
                .forEach(cfg::addAnnotatedClass);
        return cfg.buildSessionFactory(new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, JoinTestSupport.dataSource(db))
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "create-drop")
                .applySetting(AvailableSettings.GENERATE_STATISTICS, true)
                .build());
    }

    record Row(Long id, Integer score) {}

    private static final class Writes<E> {
        final ModelQueryExecutor<E> executor;
        final TableField<E, E> root;
        final ColumnField<Row, E, Long> id;
        final ColumnField<Row, E, Integer> score;
        final ModelQuery<E, Long, Row> query;
        final ModelDelete<E, Row> delete;

        ModelInsert<E, Row> insert(Row row) {
            var columns = InsertColumns.<Row, E>of(root).addKey(id, Row::id).add(score, Row::score);
            return ValuesInsert.builder(columns, Long.class, List.of(row)).build();
        }

        Writes(EntityManager em, Class<E> entity) {
            executor = ModelQueryExecutor.create(em, entity, ModelQueryConfig.defaults());
            root = TableField.root(entity);
            id = ColumnField.of(Row.class, root, "id", Long.class);
            score = ColumnField.of(Row.class, root, "score", Integer.class);
            query = ModelQuery.builder(root, row -> new Row(row.get(id), row.get(score)))
                    .select(SelectSet.of(id, score)).primaryKey(PrimaryKey.of(id)).build();
            delete = ModelDelete.builder(root).primaryKey(PrimaryKey.of(id)).all().build();
        }
    }

    @MappedSuperclass
    static class Scored {
        @Id Long id = 1L;
        int score = 1;
    }

    @Entity @Table(name = "mq_note") @SoftDelete
    static class Note extends Scored {
        Note() {}
        Note(long id) {
            this.id = id;
        }
    }

    @Entity @Table(name = "mq_book")
    static class Book extends Scored {
        @ElementCollection @CollectionTable(name = "mq_tag")
        Set<String> tags = new HashSet<>();
        @ManyToOne Shelf shelf;
    }

    @Entity @Table(name = "mq_shelf")
    static class Shelf extends Scored {
        @OneToMany(mappedBy = "shelf") Set<Book> books;
    }

    @Entity @Table(name = "mq_edition")
    static class Edition extends Scored {
        @ManyToMany @JoinTable(name = "mq_credit") Set<Author> authors;
    }

    @Entity @Table(name = "mq_author")
    static class Author extends Scored {
        @ManyToMany(mappedBy = "authors") Set<Edition> editions;
    }

    @Entity @Table(name = "mq_publication") @Inheritance
    static class Publication extends Scored {}

    @Entity
    static class Magazine extends Publication {
        @ElementCollection @CollectionTable(name = "mq_issue") Set<String> issues;
    }

    @Entity
    static class Novel extends Magazine {}

    @Entity @Table(name = "mq_album")
    static class Album extends Scored {
        @Embedded Credits credits;
    }

    @Embeddable
    static class Credits {
        @ElementCollection @CollectionTable(name = "mq_artist", joinColumns = @JoinColumn(name = "album_id"))
        Set<String> artists;
    }

    @Entity @Table(name = "mq_box")
    static class Box extends Scored {
        @Embedded Sleeve sleeve;
    }

    @Embeddable
    static class Sleeve {
        @Embedded Liner liner;
    }

    @Embeddable
    static class Liner {
        @ElementCollection @CollectionTable(name = "mq_liner_line", joinColumns = @JoinColumn(name = "box_id"))
        @Column(name = "label") Set<String> lines;
    }

    @Entity @Table(name = "mq_store")
    static class Store extends Scored {
        @OneToMany @JoinTable(name = "mq_store_shelf", joinColumns = @JoinColumn(name = "store_id"),
                inverseJoinColumns = @JoinColumn(name = "shelf_id")) Set<Shelf> shelves;
    }

    @Entity @Table(name = "mq_room")
    static class Room extends Scored {
        @OneToMany @JoinColumn(name = "room_id") Set<Shelf> shelves;
    }
}
