package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderArchiveEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.TaggedCardEntity;
import com.rey.modelquery.tck.fch.QCardMaps;
import com.rey.modelquery.tck.fch.QCardSpots;
import com.rey.modelquery.tck.fch.QCardValues;
import com.rey.modelquery.tck.fch.QSpotRow;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.src.FolderNode;
import com.rey.modelquery.tck.src.QFolderNode;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import org.hibernate.SessionFactory;

/** Every statement the engine builds is closed to new joins, not only a model query's own (R-EXE-05, D-407). */
class BuiltContextsTest {

    private static final RenderOptions OPTIONS = RenderOptions.portable();
    private static final TableField<OrderEntity, OrderEntity> ORDERS = TableField.root(OrderEntity.class);
    private static final ColumnField<Object, OrderEntity, Long> ID =
            ColumnField.of(Object.class, ORDERS, "id", Long.class).named("id");
    private static final ColumnField<Object, OrderEntity, String> STATUS =
            ColumnField.of(Object.class, ORDERS, "status", String.class).named("status");
    private static final ColumnField<Object, CustomerEntity, String> REFERRER = ColumnField.of(Object.class,
            TableField.<OrderEntity, CustomerEntity>join(ORDERS, "referrer", JoinType.INNER), "name", String.class);

    @TckTest
    void ac_exe_37_a_write_s_statements_gain_no_join(TckDatabase db) {
        withBuilder(db, (factory, cb) -> {
            var update = ModelUpdate.builder(ORDERS).primaryKey(PrimaryKey.of(ID)).set(STATUS, "PAID")
                    .where(f -> f.gt(ID, 1L)).build();
            var delete = ModelDelete.builder(ORDERS).primaryKey(PrimaryKey.of(ID)).where(f -> f.gt(ID, 1L)).build();
            assertClosed(update.buildWrite(cb, OPTIONS, (type, id) -> id).joins(), REFERRER);
            assertClosed(update.buildKeySelect(cb, OPTIONS).joins(), REFERRER);
            assertClosed(update.buildEntityLoad(cb, OPTIONS, List.of(1L)).joins(), REFERRER);
            assertClosed(delete.buildWrite(cb, OPTIONS).joins(), REFERRER);
            assertClosed(delete.buildKeySelect(cb, OPTIONS).joins(), REFERRER);
            assertClosed(delete.buildEntityLoad(cb, OPTIONS, List.of(1L)).joins(), REFERRER);

            var archive = TableField.root(OrderArchiveEntity.class);
            var id = ColumnField.of(OrderArchiveEntity.class, archive, "id", Long.class);
            var orderId = ColumnField.of(OrderArchiveEntity.class, archive, "orderId", Long.class);
            var insert = ModelInsert.select(InsertColumns.<OrderArchiveEntity, OrderArchiveEntity>of(archive)
                    .addKey(id, row -> 0L).add(orderId, row -> 0L), ORDERS).map(id, ID).map(orderId, ID)
                    .where(f -> f.gt(ID, 1L)).build();
            assertClosed(insert.buildSelect(cb, OPTIONS, factory.getMetamodel()).joins(), REFERRER);
        });
    }

    @TckTest
    void ac_exe_37_a_child_load_s_statement_gains_no_join(TckDatabase db) {
        withBuilder(db, (factory, cb) -> {
            var values = FetchPlan.of(QCardValues.ALL).values(QCardValues.TAGS).valueLoads().get(0);
            var holder = ColumnField.of(Object.class, TableField.join(TableField.root(TaggedCardEntity.class),
                    "holder", JoinType.INNER), "name", String.class);
            assertClosed(values.build(cb, OPTIONS).joins(), holder);

            var elements = new ArrayList<JoinContext>();
            var map = FetchPlan.of(QCardMaps.ALL).map(QCardMaps.SPOTS, q -> q.where(f -> f.add((ctx, builder) -> {
                elements.add(ctx);
                return builder.isNotNull(QSpotRow.CITY.path(ctx));
            }))).mapLoads().get(0);
            assertClosed(map.build(cb, OPTIONS).joins(), holder);
            var below = ColumnField.of(Object.class, TableField.join(QSpotRow.CITY.table(), "any", JoinType.INNER),
                    "name", String.class);
            assertThat(elements).isNotEmpty();
            assertClosed(elements.get(elements.size() - 1), below);

            var through = FetchPlan.of(QCardSpots.ALL).child(QCardSpots.SPOTS, FetchPlan.of(QSpotRow.ALL)).childLoads()
                    .get(0).build(cb, OPTIONS).joins();
            assertClosed(through, below);
            assertClosed(rootedIn(through), holder);
        });
    }

    @TckTest
    void ac_exe_37_a_source_s_body_gains_no_join(TckDatabase db) {
        withBuilder(db, (factory, cb) -> {
            var renderer = new HibernateProviderSupport().sources().orElseThrow();
            var bodies = new ArrayList<JoinContext>();
            var plain = SourceQuery.builder(Object.class, ORDERS, SelectSet.of(ID, STATUS), PrimaryKey.of(ID))
                    .where(f -> f.gt(ID, 1L)).build();
            plain.body(cb, OPTIONS, renderer, bodies);
            assertThat(bodies).hasSize(1);
            assertClosed(bodies.get(0), REFERRER);

            bodies.clear();
            var recursive = SourceQuery.builder(FolderNode.class, QFolderNode.ROOT,
                    SelectSet.of(QFolderNode.ID, QFolderNode.PARENT_ID, QFolderNode.LEVEL), QFolderNode.KEY)
                    .depth(QFolderNode.LEVEL).where(f -> f.eq(QFolderNode.ID, 1L))
                    .recursive(step -> step.childKey(QFolderNode.PARENT_ID).parentKey(QFolderNode.ID), 3).build();
            renderer.recursive(cb.createTupleQuery(), recursive.recursiveSpec(cb, OPTIONS, renderer, bodies));
            assertThat(bodies).as("the seed and the term").hasSize(2);
            var above = ColumnField.of(Object.class, TableField.join(QFolderNode.ROOT, "parent", JoinType.INNER),
                    "name", String.class);
            bodies.forEach(body -> assertClosed(body, above));
        });
    }

    /** {@code joins}' statement is built, and refuses to join for {@code unread}, a column it never read. */
    private static void assertClosed(JoinContext joins, ColumnField<?, ?, ?> unread) {
        assertThatCode(() -> assertThat(joins.builtNode(unread)).isEmpty()).doesNotThrowAnyException();
        assertThatThrownBy(() -> unread.path(joins)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("is built and never read this path");
    }

    /** The parent's context {@code child}, a {@code through} child's, is rooted at a join of. */
    private static JoinContext rootedIn(JoinContext child) {
        try {
            var field = JoinContext.class.getDeclaredField("rootedIn");
            field.setAccessible(true);
            return (JoinContext) field.get(child);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void withBuilder(TckDatabase db, BiConsumer<SessionFactory, CriteriaBuilder> work) {
        try (var factory = JoinTestSupport.sessionFactory(db)) {
            work.accept(factory, factory.getCriteriaBuilder());
        }
    }
}
