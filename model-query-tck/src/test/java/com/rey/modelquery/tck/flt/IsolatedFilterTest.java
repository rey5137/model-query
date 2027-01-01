package com.rey.modelquery.tck.flt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.ForeignKeyLookup;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.JoinContext;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.WriteStatement;
import com.rey.modelquery.jpa.vendor.VendorResolver;
import com.rey.modelquery.tck.col.CompositeKeyItemEntity;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.EmbeddedKeyEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderArchiveEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.col.TreatTestSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import com.rey.modelquery.tck.src.OrderSource;
import com.rey.modelquery.tck.src.QOrderSource;
import jakarta.persistence.DiscriminatorColumn;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import org.hibernate.Version;

/** The core isolated term on each Tier-1 target (R-SPR-19, R-SPR-20, R-FLT-32). */
class IsolatedFilterTest {

    record Key(Long id) {}

    static final TableField<OrderEntity, OrderEntity> ORDERS = TableField.root(OrderEntity.class);
    private static final TableField<OrderEntity, OrderItemEntity> ITEMS =
            TableField.join(ORDERS, "items", JoinType.INNER);
    private static final ColumnField<Key, OrderEntity, Long> ID = ColumnField.of(Key.class, ORDERS, "id", Long.class);
    private static final ColumnField<Key, OrderEntity, String> STATUS =
            ColumnField.of(Key.class, ORDERS, "status", String.class);
    private static final ColumnField<Key, OrderItemEntity, Long> ITEM_ID =
            ColumnField.of(Key.class, ITEMS, "id", Long.class);
    private static final ColumnField<Key, OrderItemEntity, Integer> QUANTITY =
            ColumnField.of(Key.class, ITEMS, "quantity", Integer.class);
    private static final ModelQuery.Builder<OrderEntity, Long, Key> QUERY =
            ModelQuery.builder(ORDERS, row -> new Key(row.get(ID))).select(SelectSet.of(ID))
                    .primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc());
    static final String LABEL = "matching items";
    private static final String SOME = "exists (select 1 from OrderEntity p join p.items i "
            + "where p = o and i.quantity > 7)";
    private static final UnaryOperator<Filters<Key>> PLURAL = isolated((root, cb) ->
            cb.gt(root.join("items").get("quantity"), 7));
    private static final int SIZE = 11;

    private static UnaryOperator<Filters<Key>> isolated(
            BiFunction<Root<OrderEntity>, CriteriaBuilder, Predicate> test) {
        return f -> f.isolated(LABEL, ORDERS, test);
    }

    static void transaction(DataSource ds, Consumer<EntityManager> work) {
        try (var factory = JoinTestSupport.sessionFactory(ds, Purchase.class, Paid.class);
                var session = factory.openSession()) {
            var tx = session.beginTransaction();
            try {
                work.accept(session);
            } finally {
                tx.rollback();
            }
        }
    }

    static <E> ModelQueryExecutor<E> executor(EntityManager em, Class<E> entity) {
        return ModelQueryExecutor.create(em, entity, ModelQueryConfig.defaults());
    }

    private static List<Key> reference(EntityManager em, String where) {
        var expected = em.createQuery("select o.id from OrderEntity o where o.id <= 80 and " + where
                + " order by o.id", Long.class).getResultStream().map(Key::new).toList();
        assertThat(expected).isNotEmpty().hasSizeLessThan(80);
        return expected;
    }

    static ModelQuery.Builder<OrderEntity, Long, Key> filtered(UnaryOperator<Filters<Key>> term) {
        return QUERY.where(f -> term.apply(f.lte(ID, 80L)));
    }

    interface Adapter {
        <E> UnaryOperator<Filters<Key>> term(TableField<E, E> table,
                BiFunction<Root<E>, CriteriaBuilder, Predicate> test);
    }

    private static <E> UnaryOperator<Filters<Key>> core(TableField<E, E> table,
            BiFunction<Root<E>, CriteriaBuilder, Predicate> test) {
        return f -> f.isolated(LABEL, table, test);
    }

    @TckTest
    void ac_spr_23_plural_join_matches_exists_on_every_read_route(TckDatabase db) {
        readRoutes(db, PLURAL, LABEL);
    }

    static void readRoutes(TckDatabase db, UnaryOperator<Filters<Key>> plural, String label) {
        transaction(JoinTestSupport.dataSource(db), em -> {
            var expected = reference(em, SOME);
            assertThat(expected).hasSizeGreaterThan(2 * SIZE);
            var executor = executor(em, OrderEntity.class);
            var builder = filtered(plural);
            var query = builder.build();
            assertThat(query.conditions().where().get(1).label()).contains(label);
            assertThat(executor.list(query, Limit.unlimited())).isEqualTo(expected);
            assertThat(executor.count(query)).isEqualTo(expected.size());
            pages(executor, query, expected);
            pages(executor, builder.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build(), expected);
            var keyset = builder.keyset().build();
            var page = executor.page(keyset, KeysetSpec.first(SIZE));
            var forward = new ArrayList<>(page.content());
            while (page.hasNext()) {
                page = executor.page(keyset, KeysetSpec.after(page.nextCursor().orElseThrow(), SIZE));
                assertThat(page.content()).isNotEmpty();
                forward.addAll(page.content());
                assertThat(forward.size()).isLessThanOrEqualTo(expected.size());
            }
            assertThat(forward).isEqualTo(expected);
            var backward = new ArrayList<>(page.content());
            while (page.hasPrevious()) {
                page = executor.page(keyset, KeysetSpec.before(page.previousCursor().orElseThrow(), SIZE));
                assertThat(page.content()).isNotEmpty();
                backward.addAll(0, page.content());
                assertThat(backward.size()).isLessThanOrEqualTo(expected.size());
            }
            assertThat(backward).isEqualTo(expected);
            var exported = new ArrayList<Key>();
            executor.export(query, ExportOptions.of(SIZE), rows -> rows, exported::add);
            assertThat(exported).isEqualTo(expected);
            List<Key> streamed = executor.stream(query, Limit.unlimited(), rows -> rows.toList());
            assertThat(streamed).isEqualTo(expected);
        });
    }

    @TckTest
    void ac_spr_23_having_counts_each_item_once(TckDatabase db) {
        groupedRoutes(db, PLURAL);
    }

    static void groupedRoutes(TckDatabase db, UnaryOperator<Filters<Key>> plural) {
        transaction(JoinTestSupport.dataSource(db), em -> {
            var expected = em.createQuery("select o.id from OrderEntity o join o.items i where o.id <= 80 and "
                    + SOME + " group by o.id having count(i.id) = 4 order by o.id", Long.class)
                    .getResultStream().map(Key::new).toList();
            assertThat(expected).isNotEmpty();
            var grouped = filtered(plural).groupBy(ID).having(h -> h.eq(Agg.count(ITEM_ID), 4L)).build();
            var executor = executor(em, OrderEntity.class);
            assertThat(executor.list(grouped, Limit.unlimited())).isEqualTo(expected);
            assertThat(executor.count(grouped)).isEqualTo(expected.size());
        });
    }

    private static void projectedItems(EntityManager em, UnaryOperator<Filters<Key>> term, String where) {
        var expected = em.createQuery("select i.id from OrderEntity o join o.items i where o.id <= 80 and " + where,
                Long.class).getResultStream().map(Key::new).toList();
        assertThat(expected).isNotEmpty();
        var query = ModelQuery.builder(ORDERS, row -> new Key(row.get(ITEM_ID))).select(SelectSet.of(ITEM_ID))
                .where(f -> term.apply(f.lte(ID, 80L))).build();
        assertThat(executor(em, OrderEntity.class).list(query, Limit.unlimited()))
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    @TckTest
    void ac_spr_23_plural_projection_preserves_the_item_multiset(TckDatabase db) {
        transaction(JoinTestSupport.dataSource(db), em -> {
            projectedItems(em, PLURAL, SOME);
        });
    }

    private static void pages(ModelQueryExecutor<OrderEntity> executor, ModelQuery<OrderEntity, Long, Key> query,
            List<Key> expected) {
        var visited = new ArrayList<Key>();
        for (int offset = 0; offset < expected.size(); offset += SIZE) {
            var page = executor.page(query, PageSpec.ofOffset(offset, SIZE), CountMode.COUNT);
            assertThat(page.total().orElseThrow()).isEqualTo(expected.size());
            visited.addAll(page.content());
        }
        assertThat(visited).isEqualTo(expected);
    }

    @TckTest
    void ac_spr_23_a_plural_sibling_moves_the_term_into_the_same_semi_join(TckDatabase db) {
        var sql = SqlSnapshots.capture(db, ds -> transaction(ds, em -> {
            var expected = reference(em, SOME + " and exists (select 1 from OrderItemEntity x "
                    + "where x.order = o and x.quantity <= 3)");
            var query = filtered(f -> PLURAL.apply(f).lte(QUANTITY, 3)).build();
            assertThat(executor(em, OrderEntity.class).list(query, Limit.unlimited())).isEqualTo(expected);
        }));
        String statement = sql.get(sql.size() - 1).toLowerCase(Locale.ROOT);
        assertThat(statement).contains("exists");
        int start = statement.indexOf('(', statement.indexOf("exists"));
        assertThat(start).isPositive();
        int depth = 1;
        int end = start + 1;
        while (end < statement.length() && depth > 0) {
            char token = statement.charAt(end++);
            if (token == '(') {
                depth++;
            } else if (token == ')') {
                depth--;
            }
        }
        assertThat(depth).isZero();
        assertThat(statement.substring(start + 1, end - 1)).containsPattern("join order_items.*exists");
    }

    @Entity(name = "IsolatedPurchase")
    @Table(name = "orders")
    @Inheritance
    @DiscriminatorColumn(name = "status")
    static class Purchase {
        @Id Long id;
        Integer version;
    }

    @Entity(name = "IsolatedPaid")
    @DiscriminatorValue("PAID")
    static class Paid extends Purchase {
        @OneToMany
        @JoinColumn(name = "order_id")
        List<OrderItemEntity> lines;
    }

    private static final TableField<Purchase, Purchase> PURCHASE = TableField.root(Purchase.class);
    private static final ColumnField<Key, Purchase, Long> PURCHASE_ID =
            ColumnField.of(Key.class, PURCHASE, "id", Long.class);
    private static final ColumnField<Key, Purchase, Integer> PURCHASE_VERSION =
            ColumnField.of(Key.class, PURCHASE, "version", Integer.class);
    private static final UnaryOperator<Filters<Key>> PAID_LINES = f -> f.isolated(LABEL, PURCHASE,
            (root, cb) -> cb.gt(cb.treat(root, Paid.class).join("lines").get("quantity"), 7));
    private static final ModelQuery.Builder<Purchase, Long, Key> PURCHASES =
            ModelQuery.builder(PURCHASE, row -> new Key(row.get(PURCHASE_ID))).select(SelectSet.of(PURCHASE_ID))
                    .primaryKey(PrimaryKey.of(PURCHASE_ID)).orderBy(PURCHASE_ID.asc());

    private static <E> List<Key> matches(ModelQueryExecutor<E> executor, ModelQuery<E, Long, Key> query,
            List<Key> expected) {
        var rows = executor.list(query, Limit.unlimited());
        assertThat(rows).isEqualTo(expected);
        var page = executor.page(query, PageSpec.of(0, 100), CountMode.COUNT);
        assertThat(page.content()).isEqualTo(expected);
        assertThat(page.total().orElseThrow()).isEqualTo(expected.size());
        return rows;
    }

    @TckTest
    void ac_spr_24_implicit_treated_replayed_and_entity_joins(TckDatabase db) {
        joinShapes(db, IsolatedFilterTest::core);
    }

    static void joinShapes(TckDatabase db, Adapter adapter) {
        transaction(JoinTestSupport.dataSource(db), em -> {
            var executor = executor(em, OrderEntity.class);
            var expected = reference(em, SOME);
            var implicit = adapter.term(ORDERS, (root, cb) -> cb.gt(root.get("items").get("quantity"), 7));
            matches(executor, filtered(implicit).build(), expected);
            var treated = PURCHASES.where(f -> adapter.term(PURCHASE,
                    (root, cb) -> cb.gt(cb.treat(root, Paid.class).join("lines").get("quantity"), 7))
                    .apply(f.lte(PURCHASE_ID, 80L))).build();
            matches(executor(em, Purchase.class), treated, reference(em, SOME + " and o.status = 'PAID'"));
            var replay = adapter.term(ORDERS, (root, cb) -> root.getJoins().isEmpty()
                    ? cb.and(cb.isNotEmpty(root.get("items")), cb.equal(root.get("status"), "PAID"))
                    : cb.isNotNull(root.join("items").get("id")));
            matches(executor, filtered(f -> replay.apply(f).gt(QUANTITY, 0)).build(),
                    reference(em, "exists (select 1 from OrderEntity p join p.items i "
                            + "where p = o and p.status = 'PAID')"));
            assertThat(reference(em, "o.status <> 'PAID' and o.items is not empty")).isNotEmpty();
            projectedItems(em, replay, "o.status = 'PAID'");
            if (Version.getVersionString().startsWith("7.4.")) {
                var entity = adapter.term(ORDERS, (root, cb) -> {
                    Join<?, ?> line = entityJoin(root);
                    line.on(cb.equal(line.get("order"), root));
                    return cb.gt(line.get("quantity"), 7);
                });
                matches(executor, filtered(entity).build(), expected);
                var delete = ModelDelete.builder(ORDERS).primaryKey(PrimaryKey.of(ID)).where(entity).build();
                var renderer = new HibernateProviderSupport().treats(em.getEntityManagerFactory()).orElseThrow();
                var options = RenderOptions.portable().withTreatRenderer(renderer);
                assertThat(delete.entitiesReadInSubquery(em.getCriteriaBuilder(), options))
                        .containsExactlyInAnyOrder(OrderEntity.class, OrderItemEntity.class);
                var update = ModelUpdate.builder(ORDERS).primaryKey(PrimaryKey.of(ID)).set(STATUS, "UPDATED")
                        .where(f -> entity.apply(f.lte(ID, 80L))).build();
                assertThat(executor.update(update)).isEqualTo(expected.size());
                assertThat(reference(em, "o.status = 'UPDATED'")).isEqualTo(expected);
                var fetch = filtered(adapter.term(ORDERS, (root, cb) -> {
                    entityJoin(root).fetch("order");
                    return cb.conjunction();
                })).build();
                rejected(MqCode.MQ1317, () -> executor.list(fetch, Limit.unlimited()));
            }
        });
    }

    /** The 6.6 build compiles against JPA 3.1, before From.join(Class). */
    private static Join<?, ?> entityJoin(Root<OrderEntity> root) {
        try {
            return (Join<?, ?>) Root.class.getMethod("join", Class.class).invoke(root, OrderItemEntity.class);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    @TckTest
    void ac_spr_25_nullable_path_and_explicit_join_do_not_remove_the_other_or_operand(TckDatabase db) {
        orOperands(db, IsolatedFilterTest::core);
    }

    static void orOperands(TckDatabase db, Adapter adapter) {
        transaction(JoinTestSupport.dataSource(db), em -> {
            var expected = reference(em, "(o.id = 1 or exists (select 1 from OrderEntity p "
                    + "join p.referrer r where p = o and r.name is not null))");
            assertThat(expected).contains(new Key(1L)).hasSizeGreaterThan(1);
            var path = adapter.term(ORDERS, (root, cb) -> cb.isNotNull(root.get("referrer").get("name")));
            var join = adapter.term(ORDERS, (root, cb) -> cb.isNotNull(root.join("referrer").get("name")));
            for (var term : List.of(path, join)) {
                matches(executor(em, OrderEntity.class),
                        filtered(f -> f.or(term, g -> g.eq(ID, 1L))).build(), expected);
            }
        });
    }

    @TckTest
    void ac_spr_26_outer_not_keeps_unknown_and_inner_not_drops_it(TckDatabase db) {
        transaction(JoinTestSupport.dataSource(db), em -> {
            var executor = executor(em, OrderEntity.class);
            var equals = isolated((root, cb) -> cb.equal(root.get("referrerId"), 34L));
            var inner = isolated((root, cb) -> cb.not(cb.equal(root.get("referrerId"), 34L)));
            var outerRows = reference(em, "not exists (select 1 from OrderEntity p where p = o and p.referrerId = 34)");
            var innerRows = reference(em, "exists (select 1 from OrderEntity p where p = o and p.referrerId <> 34)");
            assertThat(outerRows).contains(new Key(1L));
            assertThat(innerRows).doesNotContain(new Key(1L));
            matches(executor, filtered(f -> f.not(equals)).build(), outerRows);
            matches(executor, filtered(inner).build(), innerRows);
        });
    }

    @TckTest
    void ac_spr_27_both_parts_of_id_class_and_embedded_keys_exclude_decoys(TckDatabase db) {
        transaction(JoinTestSupport.dataSource(db), em -> {
            composite(em, CompositeKeyItemEntity.class, "tenantId", Integer.class, 1, "itemNo");
            composite(em, EmbeddedKeyEntity.class, "key.regionCode", String.class, "R-01", "key.seqNo");
        });
    }

    record Pair(Object owner, Integer number) {}

    private static <E, C> void composite(EntityManager em, Class<E> type, String first, Class<C> keyType,
            C owner, String second) {
        var root = TableField.root(type);
        var a = ColumnField.of(Pair.class, root, first, keyType);
        var b = ColumnField.of(Pair.class, root, second, Integer.class);
        var query = ModelQuery.builder(root, row -> new Pair(row.get(a), row.get(b))).select(SelectSet.of(a, b))
                .primaryKey(PrimaryKey.composite(a, b));
        var executor = executor(em, type);
        var all = executor.list(query.build(), Limit.unlimited());
        assertThat(all).contains(new Pair(owner, 2)).anyMatch(p -> !p.owner().equals(owner) && p.number() == 1);
        var one = query.where(f -> f.isolated(LABEL, root, (r, cb) -> {
            var key = first.contains(".") ? r.get("key") : r;
            return cb.and(cb.equal(key.get(first.substring(first.lastIndexOf('.') + 1)), owner),
                    cb.equal(key.get(second.substring(second.lastIndexOf('.') + 1)), 1));
        })).build();
        assertThat(executor.list(one, Limit.unlimited())).containsExactly(new Pair(owner, 1));
    }

    static void rejected(MqCode code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class, failure -> {
            assertThat(failure.code()).isEqualTo(code);
            if (code == MqCode.MQ1316 || code == MqCode.MQ1317) {
                assertThat(failure).hasMessageContaining(LABEL);
            }
        });
    }

    @TckTest
    void ac_spr_28_definition_and_render_refusals(TckDatabase db) {
        TableField<OrderEntity, OrderEntity> join = TableField.join(ORDERS, "other", JoinType.INNER);
        rejected(MqCode.MQ1316, () -> QUERY.where(f -> f.isolated(LABEL, join, (root, cb) -> cb.conjunction())));
        rejected(MqCode.MQ1301, () -> QUERY.where(f -> f.isolated(" ", ORDERS, (root, cb) -> cb.conjunction())));
        transaction(JoinTestSupport.dataSource(db), em -> {
            var executor = executor(em, OrderEntity.class);
            var source = QOrderSource.query(QOrderSource.source().build()).select(QOrderSource.Rows.DEFAULT)
                    .where(f -> f.isolated(LABEL, QOrderSource.Rows.ROOT, (r, cb) -> cb.conjunction())).build();
            rejected(MqCode.MQ1316, () -> executor(em, OrderSource.class).list(source, Limit.unlimited()));
            var exists = QUERY.where(f -> f.exists(ITEMS, PLURAL)).build();
            rejected(MqCode.MQ1316, () -> executor.list(exists, Limit.unlimited()));
            var when = Expr.cases(Key.class, Long.class).when(PLURAL, ID).orNull();
            var cases = ModelQuery.builder(ORDERS, row -> new Key(row.get(when))).select(SelectSet.of(when)).build();
            rejected(MqCode.MQ1316, () -> executor.list(cases, Limit.unlimited()));
            var count = Agg.count(ID).filter(PLURAL);
            var aggregate = ModelQuery.builder(ORDERS, row -> new Key(row.get(count))).select(SelectSet.of(count))
                    .build();
            rejected(MqCode.MQ1316, () -> executor.list(aggregate, Limit.unlimited()));
            var cb = em.getCriteriaBuilder();
            var noStatement = JoinContext.of(cb.createQuery().from(OrderEntity.class), cb);
            rejected(MqCode.MQ1316, () -> when.expression(noStatement));
            conflict(em);
            var fetch = QUERY.where(isolated((r, builder) -> {
                r.fetch("items");
                return builder.conjunction();
            })).build();
            rejected(MqCode.MQ1317, () -> executor.list(fetch, Limit.unlimited()));
            var treated = PURCHASES.where(f -> f.isolated(LABEL, PURCHASE, (r, builder) -> {
                builder.treat(r, Paid.class).fetch("lines");
                return builder.conjunction();
            })).build();
            rejected(MqCode.MQ1317, () -> executor(em, Purchase.class).list(treated, Limit.unlimited()));
            var empty = QUERY.where(isolated((r, builder) -> null)).build();
            rejected(MqCode.MQ1305, () -> executor.list(empty, Limit.unlimited()));
        });
    }

    record Item(Long id, Integer quantity) {}

    private static final TableField<OrderItemEntity, OrderItemEntity> LINES = TableField.root(OrderItemEntity.class);
    private static final ColumnField<Item, OrderItemEntity, Long> LINE_ID =
            ColumnField.of(Item.class, LINES, "id", Long.class);
    private static final ColumnField<Item, OrderItemEntity, Integer> QTY =
            ColumnField.of(Item.class, LINES, "quantity", Integer.class);

    private static void conflict(EntityManager em) {
        var columns = InsertColumns.<Item, OrderItemEntity>of(LINES).addKey(LINE_ID, Item::id).add(QTY, Item::quantity);
        var insert = ValuesInsert.builder(columns, Long.class, List.of(new Item(1L, 5))).onConflict(LINE_ID)
                .doUpdate(u -> u.setFromRow(QTY).where(f -> f.isolated(LABEL, LINES, (r, b) -> b.conjunction())))
                .anyUniqueKey().build();
        rejected(MqCode.MQ1316, () -> insert.checkForeignKeys(em.getCriteriaBuilder(),
                RenderOptions.portable(), em.getMetamodel(), (entity, name) -> ForeignKeyLookup.Answer.UNKNOWN));
    }

    @TckTest
    void ac_spr_28_sub_select_correlation_refuses_isolation_but_its_where_allows_it(TckDatabase db) {
        transaction(JoinTestSupport.dataSource(db), em -> {
            var executor = executor(em, OrderEntity.class);
            var sub = SubSelect.of(ID);
            var exists = QUERY.where(f -> f.exists(sub,
                    (s, o) -> PLURAL.apply(s.compare(ID, Op.EQ, o.column(ID))))).build();
            var absent = QUERY.where(f -> f.notExists(sub,
                    (s, o) -> PLURAL.apply(s.compare(ID, Op.EQ, o.column(ID))))).build();
            rejected(MqCode.MQ1316, () -> executor.list(exists, Limit.unlimited()));
            rejected(MqCode.MQ1316, () -> executor.list(absent, Limit.unlimited()));
            var allowed = filtered(f -> f.exists(sub.where(PLURAL),
                    (s, o) -> s.compare(ID, Op.EQ, o.column(ID)))).build();
            matches(executor, allowed, reference(em, SOME));
        });
    }

    @TckTest
    void ac_spr_28_same_label_cannot_hide_an_isolated_aggregate_filter(TckDatabase db) {
        transaction(JoinTestSupport.dataSource(db), em -> {
            var plain = Agg.count(ID).filter(f -> f.add(LABEL, (ctx, cb) -> cb.conjunction()));
            assertThat(plain).isEqualTo(Agg.count(ID).filter(f -> f.add(LABEL, (ctx, cb) -> cb.disjunction())));
            var isolated = Agg.count(ID).filter(PLURAL);
            assertThat(Agg.count(ID).filter(f -> f.not(PLURAL))).isNotEqualTo(
                    Agg.count(ID).filter(f -> f.not(g -> g.add(LABEL, (ctx, cb) -> cb.conjunction()))));
            var query = ModelQuery.builder(ORDERS, row -> new Key(row.get(plain)))
                    .select(SelectSet.of(plain, isolated)).build();
            rejected(MqCode.MQ1316, () -> executor(em, OrderEntity.class).list(query, Limit.unlimited()));
            var custom = QUERY.where(f -> f.add(LABEL, (ctx, cb) -> cb.conjunction())).build();
            assertThat(custom.conditions().where()).isEqualTo(QUERY.where(PLURAL).build().conditions().where());
        });
    }

    @TckTest
    void ac_vnd_20_wrapped_treat_refuses_update_and_delete_before_any_statement(TckDatabase db) {
        assertThat(SqlSnapshots.capture(db, ds -> transaction(ds, em ->
                refusedWrites(em, Purchase.class, PURCHASE, PURCHASE_ID, PURCHASE_VERSION, 42, PAID_LINES,
                        IsolatedFilterTest::refusedTreat)))).isEmpty();
    }

    @TckTest
    void ac_vnd_20_wrapped_implicit_path_treat(TckDatabase db) {
        refusedHolderWrites(db, (root, cb) -> cb.isNotNull(cb.treat(
                root.<TreatTestSupport.Payment>get("payment"), TreatTestSupport.Card.class).get("number")));
    }

    @TckTest
    void ac_vnd_20_wrapped_criteria_subquery_treat(TckDatabase db) {
        refusedHolderWrites(db, (root, cb) -> {
            var sub = cb.createQuery().subquery(Integer.class);
            var payment = sub.from(TreatTestSupport.Payment.class);
            sub.select(cb.literal(1)).where(cb.isNotNull(cb.treat(payment, TreatTestSupport.Card.class).get("number")));
            return cb.exists(sub);
        });
    }

    private static void refusedHolderWrites(TckDatabase db,
            BiFunction<Root<TreatTestSupport.Holder>, CriteriaBuilder, Predicate> predicate) {
        var holders = TreatTestSupport.HOLDERS;
        var id = ColumnField.of(Key.class, holders, "id", Long.class);
        var label = ColumnField.of(Key.class, holders, "label", String.class);
        UnaryOperator<Filters<Key>> where = f -> f.isolated(LABEL, holders, predicate);
        assertThat(SqlSnapshots.capture(db, ds -> {
            try (var factory = TreatTestSupport.factory(ds)) {
                factory.inTransaction(em -> {
                    refusedWrites(em, TreatTestSupport.Holder.class, holders, id, label, "changed", where,
                            IsolatedFilterTest::refusedCollectionTable);
                    var keys = List.of(1L);
                    var update = ModelUpdate.builder(holders).primaryKey(PrimaryKey.of(id))
                            .set(label, "changed").whereKeys(keys).where(where).build();
                    var delete = ModelDelete.builder(holders).primaryKey(PrimaryKey.of(id))
                            .whereKeys(keys).where(where).build();
                    refusedRenders(em, update, delete, keys);
                });
            }
        })).isEmpty();
    }

    /** Every write is the treat's refusal, except {@code deleteReturning}, whose refusal depends on the root. */
    private static <E, C> void refusedWrites(EntityManager em, Class<E> type, TableField<E, E> root,
            ColumnField<Key, E, Long> id, ColumnField<Key, E, C> column, C value, UnaryOperator<Filters<Key>> term,
            Consumer<Runnable> refusedDeleteReturning) {
        var sub = SubSelect.of(id).where(term);
        UnaryOperator<Filters<Key>> nested = f -> f.in(id, sub);
        var executor = executor(em, type);
        var config = ModelQueryConfig.defaults();
        var profile = VendorResolver.resolve(em.getEntityManagerFactory(), config.vendor(),
                config.mysqlStreamingMode()).profile();
        var returning = ModelQuery.builder(root, row -> new Key(row.get(id)))
                .select(SelectSet.of(id)).build();
        for (var where : List.of(term, nested)) {
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .set(column, value).where(where);
            var delete = ModelDelete.builder(root).primaryKey(PrimaryKey.of(id)).where(where);
            refusedTreat(() -> executor.update(update.build()));
            refusedTreat(() -> executor.delete(delete.build()));
            if (profile.returning(WriteStatement.UPDATE).isPresent()) {
                refusedTreat(() -> executor.updateReturning(update.build(), returning));
            }
            if (profile.returning(WriteStatement.DELETE).isPresent()) {
                refusedDeleteReturning.accept(() -> executor.deleteReturning(delete.build(), returning));
            }
            refusedTreat(() -> executor.update(update.chunked(ChunkOptions.size(2)).build()));
            refusedTreat(() -> executor.delete(delete.chunked(ChunkOptions.size(2)).build()));
            refusedTreat(() -> executor.update(update.throughEntities().build()));
            refusedTreat(() -> executor.delete(delete.throughEntities().build()));
        }
    }

    @TckTest
    void ac_vnd_20_wrapped_treat_is_refused_by_each_write_render(TckDatabase db) {
        var keys = List.of(1L);
        var update = ModelUpdate.builder(PURCHASE).primaryKey(PrimaryKey.of(PURCHASE_ID))
                .set(PURCHASE_VERSION, 42).whereKeys(keys).where(PAID_LINES).build();
        var delete = ModelDelete.builder(PURCHASE).primaryKey(PrimaryKey.of(PURCHASE_ID))
                .whereKeys(keys).where(PAID_LINES).build();
        assertThat(SqlSnapshots.capture(db, ds -> transaction(ds, em -> refusedRenders(em, update, delete, keys))))
                .isEmpty();
    }

    private static <E> void refusedRenders(EntityManager em, ModelUpdate<E, Key> update, ModelDelete<E, Key> delete,
            List<Long> keys) {
        var cb = em.getCriteriaBuilder();
        var renderer = new HibernateProviderSupport().treats(em.getEntityManagerFactory()).orElseThrow();
        var options = RenderOptions.portable().withTreatRenderer(renderer);
        ForeignKeyLookup lookup = (entity, name) -> ForeignKeyLookup.Answer.UNKNOWN;
        refusedTreat(() -> update.checkForeignKeys(cb, options, em::getReference, lookup));
        refusedTreat(() -> delete.checkForeignKeys(cb, options, lookup));
        refusedTreat(() -> update.entitiesReadInSubquery(cb, options));
        refusedTreat(() -> delete.entitiesReadInSubquery(cb, options));
        refusedTreat(() -> update.repeatedExpressionBinds(cb, options, em::getReference));
        refusedTreat(() -> delete.repeatedExpressionBinds(cb, options));
        refusedTreat(() -> update.buildWrite(cb, options, em::getReference));
        refusedTreat(() -> delete.buildWrite(cb, options));
        refusedTreat(() -> update.buildWrite(cb, options, em::getReference, keys));
        refusedTreat(() -> delete.buildWrite(cb, options, keys));
        refusedTreat(() -> update.buildWrite(cb, options, em::getReference, keys, true));
        refusedTreat(() -> delete.buildWrite(cb, options, keys, true));
        refusedTreat(() -> update.buildKeySelect(cb, options));
        refusedTreat(() -> delete.buildKeySelect(cb, options));
        refusedTreat(() -> update.buildKeySelect(cb, options, keys));
        refusedTreat(() -> delete.buildKeySelect(cb, options, keys));
        refusedTreat(() -> update.buildEntityLoad(cb, options, keys));
        refusedTreat(() -> delete.buildEntityLoad(cb, options, keys));
        assertThat(delete.entitiesReadInSubquery(cb, RenderOptions.portable())).contains(delete.rootEntity());
    }

    private static void refusedTreat(Runnable render) {
        assertThatThrownBy(render::run).isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ4016)).hasMessageContaining(LABEL);
    }

    /** {@code Holder.payments} is a join table, so {@code deleteReturning} stops before the treat check (D-371). */
    private static void refusedCollectionTable(Runnable write) {
        assertThatThrownBy(write::run).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011)).hasMessageContaining("collection table");
    }

    @TckTest
    void ac_spr_24_managed_treat_and_isolated_predicate_share_a_read(TckDatabase db) {
        var number = TreatTestSupport.NUMBER;
        var query = ModelQuery.builder(TreatTestSupport.ROOT, row -> row.get(number)).select(SelectSet.of(number))
                .where(f -> f.isNotNull(number).isolated(LABEL, TreatTestSupport.ROOT,
                        (root, cb) -> cb.gt(root.get("id"), 1L))).build();
        try (var schema = TreatTestSupport.schema(db)) {
            schema.inTransaction(em -> {
                var first = new TreatTestSupport.Card();
                first.id = 1L;
                first.number = "1111";
                em.persist(first);
                var second = new TreatTestSupport.Card();
                second.id = 2L;
                second.number = "2222";
                em.persist(second);
                var bank = new TreatTestSupport.Bank();
                bank.id = 3L;
                em.persist(bank);
            });
            schema.inTransaction(em -> assertThat(executor(em, TreatTestSupport.Payment.class)
                    .list(query, Limit.unlimited())).containsExactly("2222"));
        }
    }

    @TckTest
    void ac_wrt_21_chunked_insert_select_accepts_a_wrapped_source_treat(TckDatabase db) {
        var archive = TableField.root(OrderArchiveEntity.class);
        var id = ColumnField.of(Key.class, archive, "id", Long.class);
        var orderId = ColumnField.of(Key.class, archive, "orderId", Long.class);
        var status = ColumnField.of(Key.class, archive, "status", String.class);
        var columns = InsertColumns.<Key, OrderArchiveEntity>of(archive).addKey(id, Key::id).add(orderId, Key::id);
        var insert = ModelInsert.select(columns, PURCHASE).map(id, PURCHASE_ID).map(orderId, PURCHASE_ID)
                .set(status, "PAID").where(f -> PAID_LINES.apply(f.lte(PURCHASE_ID, 80L)))
                .chunked(ChunkOptions.size(5)).build();
        transaction(JoinTestSupport.dataSource(db), em -> {
            var expected = reference(em, SOME + " and o.status = 'PAID'");
            assertThat(executor(em, OrderArchiveEntity.class).insert(insert)).isEqualTo(expected.size());
            assertThat(em.createQuery("select a.id from OrderArchiveEntity a order by a.id", Long.class)
                    .getResultStream().map(Key::new).toList()).isEqualTo(expected);
        });
    }

    @TckTest
    void ac_spr_30_implicit_target_read_in_an_item_sub_select_requires_keys_first(TckDatabase db) {
        var sub = SubSelect.of(LINE_ID).where(f -> f.isolated(LABEL, LINES,
                (r, cb) -> cb.equal(r.get("order").get("status"), "PAID")));
        var update = ModelUpdate.builder(ORDERS).primaryKey(PrimaryKey.of(ID)).set(STATUS, "UPDATED")
                .where(f -> f.lte(ID, 80L).in(ID, sub)).build();
        var sql = SqlSnapshots.capture(db, ds -> transaction(ds, em -> {
            var expected = reference(em, "o.id in (select i.id from OrderItemEntity i where i.order.status = 'PAID')");
            assertThat(update.entitiesReadInSubquery(em.getCriteriaBuilder(), RenderOptions.portable()))
                    .contains(OrderEntity.class, OrderItemEntity.class);
            assertThat(executor(em, OrderEntity.class).update(update)).isEqualTo(expected.size());
            assertThat(reference(em, "o.status = 'UPDATED'")).isEqualTo(expected);
        }));
        assertWritePath(db, sql, "update");
    }

    @TckTest
    void ac_vnd_20_plain_and_criteria_subquery_writes_without_treats(TckDatabase db) {
        UnaryOperator<Filters<Item>> plain = f -> f.isolated(LABEL, LINES, (r, cb) -> cb.equal(r.get("id"), 1L));
        UnaryOperator<Filters<Item>> nested = f -> f.isolated(LABEL, LINES, (r, cb) -> {
            var sub = cb.createQuery().subquery(Integer.class);
            var order = sub.from(OrderEntity.class);
            sub.select(cb.literal(1)).where(cb.equal(order.get("id"), 2L));
            return cb.and(cb.equal(r.get("id"), 2L), cb.exists(sub));
        });
        transaction(JoinTestSupport.dataSource(db), em -> {
            var executor = executor(em, OrderItemEntity.class);
            for (var where : List.of(plain, nested)) {
                var update = ModelUpdate.builder(LINES).primaryKey(PrimaryKey.of(LINE_ID))
                        .set(QTY, 42).where(where).build();
                var delete = ModelDelete.builder(LINES).primaryKey(PrimaryKey.of(LINE_ID)).where(where).build();
                assertThat(executor.update(update)).isOne();
                assertThat(executor.delete(delete)).isOne();
            }
            assertThat(em.createQuery("select i.id from OrderItemEntity i where i.id <= 3", Long.class)
                    .getResultList()).containsExactly(3L);
        });
    }

    @TckTest
    void ac_spr_30_update_and_delete_match_list_and_select_keys_first_where_needed(TckDatabase db) {
        UnaryOperator<Filters<Item>> where = f -> f.lte(LINE_ID, 80L).isolated(LABEL, LINES,
                (r, cb) -> cb.isNotNull(r.join("order").join("referrer").get("name")));
        var read = ModelQuery.builder(LINES, row -> new Item(row.get(LINE_ID), row.get(QTY)))
                .select(SelectSet.of(LINE_ID, QTY)).primaryKey(PrimaryKey.of(LINE_ID)).where(where).build();
        var update = ModelUpdate.builder(LINES).primaryKey(PrimaryKey.of(LINE_ID)).set(QTY, 42).where(where).build();
        var delete = ModelDelete.builder(LINES).primaryKey(PrimaryKey.of(LINE_ID)).where(where).build();
        var sql = SqlSnapshots.capture(db, ds -> transaction(ds, em -> {
            var executor = executor(em, OrderItemEntity.class);
            var expected = executor.list(read, Limit.unlimited()).stream().map(Item::id).toList();
            assertThat(expected).isNotEmpty().hasSizeLessThan(80);
            assertThat(update.entitiesReadInSubquery(em.getCriteriaBuilder(), RenderOptions.portable()))
                    .containsExactlyInAnyOrder(OrderItemEntity.class, OrderEntity.class, CustomerEntity.class);
            assertThat(executor.update(update)).isEqualTo(expected.size());
            assertThat(em.createQuery("select i.id from OrderItemEntity i where i.quantity = 42", Long.class)
                    .getResultList()).containsExactlyInAnyOrderElementsOf(expected);
            assertThat(executor.delete(delete)).isEqualTo(expected.size());
            assertThat(em.createQuery("select i.id from OrderItemEntity i where i.id <= 80", Long.class)
                    .getResultList()).hasSize(80 - expected.size()).doesNotContainAnyElementsOf(expected);
        }));
        assertWritePath(db, sql, "update", "delete");
    }

    private static void assertWritePath(TckDatabase db, List<String> sql, String... operations) {
        var config = ModelQueryConfig.defaults();
        boolean direct;
        try (var factory = JoinTestSupport.sessionFactory(db)) {
            direct = VendorResolver.resolve(factory, config.vendor(), config.mysqlStreamingMode()).profile()
                    .targetTableInSubquery();
        }
        // Both tests read the expected ids first and check the affected ids after each write.
        assertThat(sql).hasSize(1 + operations.length * (direct ? 2 : 3));
        var statements = sql.iterator();
        assertThat(statements.next()).startsWith("select");
        for (String operation : operations) {
            if (direct) {
                assertThat(statements.next()).startsWith(operation).contains("exists");
            } else {
                assertThat(statements.next()).startsWith("select").contains("exists");
                assertThat(statements.next()).startsWith(operation).doesNotContain("select");
            }
            assertThat(statements.next()).startsWith("select");
        }
    }

    @TckTest
    void ac_spr_31_sub_select_and_source_filter_their_own_root(TckDatabase db) {
        transaction(JoinTestSupport.dataSource(db), em -> {
            var expected = reference(em, SOME);
            // Order 1 is PAID and has a qualifying item. Order 22 is SHIPPED and has none.
            assertThat(expected).contains(new Key(1L)).doesNotContain(new Key(22L));
            var sub = SubSelect.of(STATUS).where(f -> PLURAL.apply(f.in(ID, List.of(1L, 22L))));
            var sameStatus = reference(em, "o.status = 'PAID'");
            assertThat(sameStatus).contains(new Key(1L)).anyMatch(key -> !expected.contains(key));
            var shipped = reference(em, "o.status = 'SHIPPED'");
            assertThat(shipped).contains(new Key(22L));
            var rows = matches(executor(em, OrderEntity.class), filtered(f -> f.in(STATUS, sub)).build(), sameStatus);
            assertThat(rows).doesNotContainAnyElementsOf(shipped);
            var source = QOrderSource.source().where(f -> f.isolated(LABEL, ORDERS,
                    (r, cb) -> cb.gt(r.join("items").get("quantity"), 7))).build();
            var query = QOrderSource.query(source).select(QOrderSource.Rows.DEFAULT)
                    .where(f -> f.lte(QOrderSource.Rows.ID, 80L)).orderBy(QOrderSource.Rows.ID.asc()).build();
            assertThat(executor(em, OrderSource.class).list(query, Limit.unlimited()))
                    .extracting(row -> new Key(row.id())).isEqualTo(expected);
        });
    }
}
