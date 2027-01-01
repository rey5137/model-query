package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ConflictUpdate;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.ForeignKeyLookup;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.hibernate.annotations.SoftDelete;

/**
 * A {@code doUpdate} below an embeddable, or to a to-one, that a type variable of a mapped superclass declares: the
 * metamodel reports the variable's bound, and the provider writes the root's own column of the name that a path across
 * an association ends with (spec api/14 R-WRT-14, R-WRT-34, D-423).
 */
class TypeVariableWriteTest {

    record Row(Long id) {}

    /** The to-ones typed by a variable: at the root, in an embeddable, and in one that a variable declares. */
    private static final List<Class<?>> LINKED = List.of(FreeLinked.class, BoundLinked.class, FreePlaced.class,
            BoundPlaced.class, FreeLinkedShelf.class, BoundLinkedShelf.class);

    /** What each test starts from: no column of a refused write may change, the primary key included. */
    private static final String STORED = "1|NEW|KEEP|null";

    @TckTest
    void ac_wrt_58_a_do_update_across_an_association_below_a_type_variable_is_refused(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            var soft = p.factory().fromSession(s -> s.find(Hidden.class, 9L));
            for (Class<?> entity : List.of(FreeShelf.class, BoundShelf.class, NestedShelf.class)) {
                String spot = entity == NestedShelf.class ? "outer.spot." : "spot.";
                for (String owner : List.of(spot, spot + "inner.")) {
                    refused(p, entity, owner + "own.status", String.class, "BAD", MqCode.MQ1002,
                            "no foreign key column");
                    refused(p, entity, owner + "items.sku", String.class, "BAD", MqCode.MQ1002,
                            "through the collection " + entity.getSimpleName() + "." + owner + "items");
                    refused(p, entity, owner + "hidden", Hidden.class, soft, MqCode.MQ1804, "holds its target's id");
                    refused(p, entity, owner + "hidden.id", Long.class, 9L, MqCode.MQ1002,
                            "no foreign key column");
                    refused(p, entity, owner + "coded.id", Long.class, 7L, MqCode.MQ1002, "no foreign key column");
                    refused(p, entity, owner + "coded.status", String.class, "BAD", MqCode.MQ1002, "coded");
                    refused(p, entity, owner + "noSuch", String.class, "BAD", MqCode.MQ1002, "no attribute");
                    refused(p, entity, owner + "x.noSuch", Long.class, 7L, MqCode.MQ1002, "no attribute");
                }
            }
        }
    }

    @TckTest
    void ac_wrt_58_a_do_update_of_an_inverse_side_below_a_type_variable_is_refused(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, BadgedShelf.class, Badge.class)) {
            p.jdbc("delete from mq_tvw_badge");
            p.jdbc("insert into mq_tvw_badge (id) values (9)");
            Badge badge = p.factory().fromSession(s -> s.find(Badge.class, 9L));
            refused(p, BadgedShelf.class, "spot.badge", Badge.class, badge, MqCode.MQ1804,
                    "the inverse side BadgedShelf.spot.badge");
            p.jdbc("delete from mq_tvw_badge");
        }
    }

    /** The provider takes only the entity there, or the attribute of its id, which render the foreign key's column. */
    @TckTest
    void ac_wrt_58_a_to_one_below_a_type_variable_is_written_by_its_entity_or_refused(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            Target target = p.factory().fromSession(s -> s.find(Target.class, 7L));
            for (Class<?> entity : List.of(FreeShelf.class, BoundShelf.class, NestedShelf.class)) {
                String spot = entity == NestedShelf.class ? "outer.spot." : "spot.";
                for (String owner : List.of(spot, spot + "inner.")) {
                    String key = owner.endsWith("inner.") ? "in_" : "";
                    written(p, entity, owner + "x", Long.class, 5L, key + "x", "5");
                    written(p, entity, owner + "own", Target.class, target, key + "own_id", "7");
                    written(p, entity, owner + "own.id", Long.class, 7L, key + "own_id", "7");
                    written(p, entity, owner + "coded", Target.class, target, key + "coded_code", "70");
                    for (String toOne : List.of("own", "coded")) {
                        refusedValue(p, entity, owner + toOne, Long.class, 7L, MqCode.MQ1804,
                                "declare the column as Target");
                        assertNull(p, entity, owner + toOne, Long.class, key + (toOne.equals("own") ? "own_id"
                                : "coded_code"));
                    }
                }
            }
        }
    }

    /** What the root's to-ones are assigned by their target's id for, no path below the variable can be. */
    @TckTest
    void ac_wrt_58_a_to_one_below_a_type_variable_is_not_read_from_the_row_where_its_id_is_needed(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            fromRow(p, FreeShelf.class, "spot.");
            fromRow(p, BoundShelf.class, "spot.");
            fromRow(p, NestedShelf.class, "outer.spot.");
        }
    }

    private static <E> void fromRow(InsertProbes p, Class<E> entity, String spot) {
        Target target = p.factory().fromSession(s -> s.find(Target.class, 7L));
        Pair pair = p.factory().fromSession(s -> s.find(Pair.class, new PairKey(1L, 2L)));
        var status = col(entity, "status", String.class);
        // Under a where, on every vendor
        var own = col(entity, spot + "own", Target.class);
        refused(p, entity, ids(entity).add(own, r -> target), u -> u.setFromRow(own).where(f -> f.eq(status, "NEW")),
                MqCode.MQ1804, "where(...)");
        var ownId = col(entity, spot + "own.id", Long.class);
        run(p, entity, ids(entity).add(ownId, r -> 7L), u -> u.setFromRow(ownId).where(f -> f.eq(status, "NEW")));
        assertThat(stored(p, entity, "own_id")).containsExactly(STORED + "|7");

        // Several columns: a value is written whole, an expression of the row's is not
        var several = col(entity, spot + "pair", Pair.class);
        run(p, entity, ids(entity), u -> u.set(several, pair));
        assertThat(stored(p, entity, "pair_a, pair_b")).containsExactly(STORED + "|1|2");
        refused(p, entity, ids(entity).add(several, r -> pair), u -> u.setFromRow(several), MqCode.MQ1804,
                "several columns");
        refused(p, entity, ids(entity), u -> u.setExpression(several, (stored, incoming, cb) -> stored),
                MqCode.MQ1804, "several columns");
    }

    /** A variable that only the attribute's own type argument names is refused; an insert still writes below it. */
    @TckTest
    void ac_wrt_58_a_do_update_below_a_type_variable_that_no_superclass_settles_is_refused(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            for (String path : List.of("box.item.x", "box.item.own.id")) {
                refused(p, BoxedShelf.class, path, Long.class, 7L, MqCode.MQ1002, "the type variable T");
            }
            refused(p, BoxedShelf.class, "box.item.own.status", String.class, "BAD", MqCode.MQ1002,
                    "the type variable T");
            written(p, BoxedShelf.class, "box.size", Long.class, 5L, "size_of", "5");
            reset(p, BoxedShelf.class);
            p.forget();
            var x = col(BoxedShelf.class, "box.item.x", Long.class);
            p.factory().inTransaction(s -> ModelQueryExecutor.create(s, BoxedShelf.class, ModelQueryConfig.defaults())
                    .insert(ValuesInsert.builder(ids(BoxedShelf.class).add(x, r -> 5L), Long.class,
                            List.of(new Row(2L))).build()));
            assertThat(p.rows("select id, x from mq_tvw_boxed order by id")).containsExactly("1|null", "2|5");
        }
    }

    /** The metamodel reports no id for such a to-one, so what the provider says of the to-one itself decides. */
    @TckTest
    void ac_wrt_58_a_do_update_of_an_always_joined_to_one_whose_type_is_a_type_variable_is_refused(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            Hidden soft = p.factory().fromSession(s -> s.find(Hidden.class, 9L));
            refused(p, HiddenChild.class, "parent", Hidden.class, soft, MqCode.MQ1804, "holds its target's id");
            Target target = p.factory().fromSession(s -> s.find(Target.class, 7L));
            written(p, TargetChild.class, "parent", Target.class, target, "parent_id", "7");
        }
    }

    /** The declarations give the target its id, which the metamodel, reporting the variable's bound, does not. */
    @TckTest
    void ac_wrt_58_a_do_update_of_the_target_id_of_a_to_one_whose_type_is_a_type_variable_is_written(TckDatabase db) {
        try (InsertProbes p = openLinks(db)) {
            for (Class<?> entity : LINKED) {
                idWritten(p, entity, path(entity) + "link.id", Long.class, 7L, "link_id", "7");
                idWritten(p, entity, path(entity) + "coded.code", Long.class, 70L, "link_code", "70");
                idWritten(p, entity, path(entity) + "pair.id.a", Long.class, 1L, "pair_a, pair_b", "1|null");
                idWritten(p, entity, path(entity) + "pair.id", PairKey.class, new PairKey(1L, 2L), "pair_a, pair_b",
                        "1|2");
            }
        }
    }

    /** Each of these ends with the name of a column of the root, which the provider would write, the id's included. */
    @TckTest
    void ac_wrt_58_a_do_update_across_a_to_one_whose_type_is_a_type_variable_is_refused(TckDatabase db) {
        try (InsertProbes p = openLinks(db)) {
            for (Class<?> entity : LINKED) {
                String owner = path(entity);
                for (String path : List.of("link.status", "coded.status")) {
                    refused(p, entity, owner + path, String.class, "BAD", MqCode.MQ1002, "no foreign key column");
                }
                refused(p, entity, owner + "link.code", Long.class, 70L, MqCode.MQ1002, "no foreign key column");
                refused(p, entity, owner + "coded.id", Long.class, 7L, MqCode.MQ1002, "no foreign key column");
                refused(p, entity, owner + "hidden.id", Long.class, 9L, MqCode.MQ1002,
                        "no foreign key column");
            }
        }
    }

    /** No superclass gives a generic embeddable's own variable, so what the provider says of the path decides. */
    @TckTest
    void ac_wrt_58_a_do_update_across_a_to_one_of_an_unsettled_type_variable_goes_by_the_provider(TckDatabase db) {
        try (InsertProbes p = openLinks(db)) {
            idWritten(p, GenericPlaced.class, "place.link.id", Long.class, 7L, "link_id", "7");
            refused(p, GenericPlaced.class, "place.link.status", String.class, "BAD", MqCode.MQ1002,
                    "no foreign key column");
            refused(p, GenericPlaced.class, "place.coded.id", Long.class, 7L, MqCode.MQ1002, "no foreign key column");
        }
    }

    @TckTest
    void ac_wrt_58_a_to_one_whose_type_is_a_type_variable_below_another_names_its_entity(TckDatabase db) {
        try (InsertProbes p = openLinks(db)) {
            Target target = p.factory().fromSession(s -> s.find(Target.class, 7L));
            for (Class<?> entity : List.of(FreeLinkedShelf.class, BoundLinkedShelf.class)) {
                refusedValue(p, entity, "spot.link", Long.class, 7L, MqCode.MQ1804, "declare the column as Target");
                refusedValue(p, entity, "spot.pair", PairKey.class, new PairKey(1L, 2L), MqCode.MQ1804,
                        "declare the column as Pair");
                written(p, entity, "spot.link", Target.class, target, "link_id", "7");
            }
        }
    }

    // ---- helpers

    @TckTest
    void ac_wrt_63_a_copy_needs_each_part_of_the_parent_key(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Target.class, Hidden.class, Pair.class, PairChild.class,
                PairHolder.class, PlacedChild.class, NestedChild.class)) {
            seed(p, List.of(PairChild.class, PairHolder.class, PlacedChild.class, NestedChild.class));
            var parent = p.factory().fromSession(s -> s.find(Pair.class, new PairKey(1L, 2L)));
            var column = col(PairChild.class, "parent", Pair.class);
            var status = col(PairChild.class, "status", String.class);
            refused(p, PairChild.class, ids(PairChild.class).add(column, r -> parent),
                    u -> u.setFromRow(column).setExpression(status, Expr.constant(status, "BAD")),
                    MqCode.MQ1508, "Expr.constant");
            copyPair(p, PairChild.class, "parent", parent, false);
            copyPair(p, PairHolder.class, "spot.parent", parent, false);
            copyPair(p, PlacedChild.class, "spot.parent", parent, true);
            copyPair(p, NestedChild.class, "outer.spot.parent", parent, true);
        }
    }

    private static <E> void copyPair(InsertProbes p, Class<E> entity, String path, Pair parent, boolean split) {
        var column = col(entity, path, Pair.class);
        var row = ids(entity).add(column, r -> parent);
        String keys = "parent_a, parent_b";
        var status = col(entity, "status", String.class);
        if (split) {
            run(p, entity, row, u -> u.setFromRow(column));
            assertThat(stored(p, entity, keys)).containsExactly(STORED + "|1|2");
            run(p, entity, row, u -> u.setFromRow(column).where(f -> f.eq(status, "NEW")));
            assertThat(stored(p, entity, keys)).containsExactly(STORED + "|1|2");
        } else {
            refused(p, entity, row, u -> u.setFromRow(column), MqCode.MQ1804, "setFromRow");
            assertThat(stored(p, entity, keys)).containsExactly(STORED + "|null|null");
            refused(p, entity, row, u -> u.setFromRow(column).where(f -> f.eq(status, "NEW")),
                    MqCode.MQ1804, path);
            assertThat(stored(p, entity, keys)).containsExactly(STORED + "|null|null");
        }
        refused(p, entity, row, u -> u.setExpression(column, (current, incoming, cb) -> current),
                MqCode.MQ1804, path);
        assertThat(stored(p, entity, keys)).containsExactly(STORED + "|null|null");
        refused(p, entity, row, u -> u.setExpression(column, (current, incoming, cb) -> incoming)
                .where(f -> f.eq(status, "NEW")), MqCode.MQ1804, path);
        assertThat(stored(p, entity, keys)).containsExactly(STORED + "|null|null");
        run(p, entity, row, u -> u.set(column, parent));
        assertThat(stored(p, entity, keys)).containsExactly(STORED + "|1|2");
        execute(p, entity, upsert(entity, ids(entity), u -> u.setNull(column)));
        assertThat(stored(p, entity, keys)).containsExactly(STORED + "|null|null");
    }

    @TckTest
    void ac_wrt_63_bind_both_columns_for_an_explicit_pair_of_join_columns(TckDatabase db) {
        try (var p = openLinks(db)) {
            var entity = FreeLinked.class;
            reset(p, entity);
            var column = col(entity, "pair", Pair.class);
            var key = PrimaryKey.of(col(entity, "id", Long.class));
            var update = ModelUpdate.builder(TableField.root(entity)).primaryKey(key)
                    .setExpression(column, (current, cb) -> current).whereKey(1L).build();
            p.forget();
            Runnable copy = () -> p.factory().inTransaction(s ->
                    ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults()).update(update));
            assertThatThrownBy(copy::run).hasMessageContainingAll("MQ1001", "declared Pair");
            assertThat(p.statements()).isEmpty();
            assertThat(stored(p, entity, "pair_a, pair_b")).containsExactly(STORED + "|null|null");
            p.factory().inTransaction(s -> s.createNativeMutationQuery("update " + table(entity)
                    + " set pair_a = :a, pair_b = :b where id = :id")
                    .setParameter("a", 1L).setParameter("b", 2L).setParameter("id", 1L).executeUpdate());
            assertThat(stored(p, entity, "pair_a, pair_b")).containsExactly(STORED + "|1|2");
        }
    }

    @TckTest
    void ac_wrt_63_a_bulk_expression_cannot_repeat_one_part_of_the_key(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Target.class, Hidden.class, Pair.class, PairHolder.class)) {
            seed(p, List.of(PairHolder.class));
            p.factory().inTransaction(s -> s.persist(new Pair(new PairKey(3L, 4L))));
            var entity = PairHolder.class;
            var id = col(entity, "id", Long.class);
            var column = col(entity, "spot.parent", Pair.class);
            var parent = p.factory().fromSession(s -> s.find(Pair.class, new PairKey(3L, 4L)));
            var columns = ids(entity).add(column, r -> parent);
            execute(p, entity, ValuesInsert.builder(columns, Long.class, List.of(new Row(1L))).build());
            String keys = "parent_a, parent_b";
            assertThat(p.rows("select " + keys + " from " + table(entity))).containsExactly("3|4");
            var update = ModelUpdate.builder(TableField.root(entity)).primaryKey(PrimaryKey.of(id))
                    .setExpression(column, (current, cb) -> current).whereKey(1L).build();
            p.forget();
            if (InsertProbes.hibernateMajor() == 6) {
                assertThatThrownBy(() -> p.factory().inTransaction(s ->
                        ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults()).update(update)))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                            assertThat(e.code()).isEqualTo(MqCode.MQ1609);
                            assertThat(e.getMessage()).contains("spot.parent", "parameterized native update");
                        });
                assertThat(p.statements()).isEmpty();
            } else {
                p.factory().inTransaction(s ->
                        ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults()).update(update));
            }
            assertThat(p.rows("select " + keys + " from " + table(entity))).containsExactly("3|4");
            p.factory().inTransaction(s -> s.createNativeMutationQuery("update " + table(entity)
                    + " set parent_a = :a, parent_b = :b where id = :id")
                    .setParameter("a", 1L).setParameter("b", 2L).setParameter("id", 1L).executeUpdate());
            assertThat(p.rows("select " + keys + " from " + table(entity))).containsExactly("1|2");
            p.jdbc("update " + table(entity) + " set nextId = 2");
            execute(p, entity, ModelInsert.select(columns, TableField.root(entity))
                    .map(id, col(entity, "nextId", Long.class)).map(column, column).all().build());
            assertThat(p.rows("select id, " + keys + " from " + table(entity) + " order by id"))
                    .containsExactly("1|1|2", "2|1|2");
        }
    }

    @TckTest
    void ac_wrt_63_one_column_given_by_a_superclass_or_an_embedding_field_still_copies(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Target.class, Hidden.class, Pair.class,
                SingleChild.class, SingleHolder.class, ChainChild.class)) {
            seed(p, List.of(SingleChild.class, SingleHolder.class, ChainChild.class));
            var parent = p.factory().fromSession(s -> s.find(Target.class, 7L));
            copySingle(p, SingleChild.class, "parent", parent);
            copySingle(p, SingleHolder.class, "spot.parent", parent);
            copySingle(p, ChainChild.class, "outer.spot.parent", parent);
            var entity = SingleHolder.class;
            var id = col(entity, "id", Long.class);
            var column = col(entity, "spot.parent", Target.class);
            var columns = ids(entity).add(column, r -> parent);
            ForeignKeyLookup noCount = (type, path) -> ForeignKeyLookup.Answer.LOCAL_COLUMN;
            ForeignKeyLookup unknown = (type, path) -> ForeignKeyLookup.Answer.UNKNOWN;
            var criteria = p.factory().getCriteriaBuilder();
            var metamodel = p.factory().getMetamodel();
            var options = RenderOptions.portable();
            p.forget();
            for (var copy : List.of(upsert(entity, columns, u -> u.setFromRow(column)),
                    upsert(entity, columns, u -> u.setExpression(column, (current, incoming, builder) -> incoming)))) {
                copy.checkForeignKeys(criteria, options, metamodel, noCount);
            }
            var value = upsert(entity, columns, u -> u.set(column, parent));
            for (var write : List.of(value, upsert(entity, columns, u -> u.setNull(column)))) {
                write.checkForeignKeys(criteria, options, metamodel, noCount);
                write.checkForeignKeys(criteria, options, metamodel, unknown);
            }
            assertThat(p.statements()).isEmpty();
            reset(p, entity);
            execute(p, entity, value);
            assertThat(stored(p, entity, "parent_id")).containsExactly(STORED + "|7");
            var update = ModelUpdate.builder(TableField.root(entity)).primaryKey(PrimaryKey.of(id))
                    .setExpression(column, (current, cb) -> current).whereKey(1L).build();
            p.forget();
            p.factory().inTransaction(s -> ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults())
                    .update(update));
            assertThat(p.statements()).anyMatch(sql -> sql.replace(" ", "").contains("parent_id="));
            assertThat(stored(p, entity, "parent_id")).containsExactly(STORED + "|7");
        }
    }

    private static <E> void copySingle(InsertProbes p, Class<E> entity, String path, Target parent) {
        written(p, entity, path, Target.class, parent, "parent_id", "7");
        var column = col(entity, path, Target.class);
        run(p, entity, ids(entity).add(column, r -> parent), u ->
                u.setExpression(column, (current, incoming, cb) -> incoming));
        assertThat(stored(p, entity, "parent_id")).containsExactly(STORED + "|7");
    }

    private static InsertProbes open(TckDatabase db) {
        InsertProbes p = InsertProbes.withRoots(db, Target.class, Hidden.class, Pair.class, FreeShelf.class,
                BoundShelf.class, NestedShelf.class, BoxedShelf.class, HiddenChild.class, TargetChild.class);
        seed(p, List.of(FreeShelf.class, BoundShelf.class, NestedShelf.class, BoxedShelf.class, HiddenChild.class,
                TargetChild.class));
        return p;
    }

    private static InsertProbes openLinks(TckDatabase db) {
        InsertProbes p = InsertProbes.withRoots(db, Target.class, Hidden.class, Pair.class, FreeLinked.class,
                BoundLinked.class, FreePlaced.class, BoundPlaced.class, FreeLinkedShelf.class, BoundLinkedShelf.class,
                GenericPlaced.class);
        seed(p, LINKED);
        p.jdbc("delete from " + table(GenericPlaced.class));
        return p;
    }

    /** The path of the embeddable that has {@code entity}'s to-ones. */
    private static String path(Class<?> entity) {
        return entity == FreeLinked.class || entity == BoundLinked.class ? ""
                : entity == FreePlaced.class || entity == BoundPlaced.class ? "place." : "spot.";
    }

    private static void seed(InsertProbes p, List<Class<?>> entities) {
        entities.forEach(entity -> p.jdbc("delete from " + table(entity)));
        for (String target : List.of("target", "hidden", "pair")) {
            p.jdbc("delete from mq_tvw_" + target);
        }
        p.factory().inTransaction(s -> {
            s.persist(new Target(7L, 70L));
            s.persist(new Hidden(9L));
            s.persist(new Pair(new PairKey(1L, 2L)));
        });
    }

    private static <E, T> ColumnField<Row, E, T> col(Class<E> entity, String name, Class<T> type) {
        return ColumnField.of(Row.class, TableField.root(entity), name, type);
    }

    private static <E> InsertColumns<Row, E> ids(Class<E> entity) {
        return InsertColumns.<Row, E>of(TableField.root(entity)).addKey(col(entity, "id", Long.class), Row::id);
    }

    private static String table(Class<?> entity) {
        return entity.getAnnotation(Table.class).name();
    }

    /** Row 1 alone, with none of the columns below the variable. */
    private static void reset(InsertProbes p, Class<?> entity) {
        p.jdbc("delete from " + table(entity));
        p.jdbc("insert into " + table(entity) + " (id, status, sku) values (1, 'NEW', 'KEEP')");
    }

    private static List<String> stored(InsertProbes p, Class<?> entity, String columns) {
        return p.rows("select id, status, sku, code, " + columns + " from " + table(entity));
    }

    private static <E> ModelInsert<E, Row> upsert(Class<E> entity, InsertColumns<Row, E> columns,
            Function<ConflictUpdate<E, Row>, ConflictUpdate.Action<E, Row>> update) {
        return ValuesInsert.builder(columns, Long.class, List.of(new Row(1L)))
                .onConflict(col(entity, "id", Long.class)).doUpdate(update::apply).anyUniqueKey().build();
    }

    private static <E> void run(InsertProbes p, Class<E> entity, InsertColumns<Row, E> columns,
            Function<ConflictUpdate<E, Row>, ConflictUpdate.Action<E, Row>> update) {
        reset(p, entity);
        execute(p, entity, upsert(entity, columns, update));
    }

    private static <E> void execute(InsertProbes p, Class<E> entity, ModelInsert<E, Row> insert) {
        p.forget();
        p.factory().inTransaction(s ->
                ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults()).insert(insert));
    }

    private static <E> void refused(InsertProbes p, Class<E> entity, InsertColumns<Row, E> columns,
            Function<ConflictUpdate<E, Row>, ConflictUpdate.Action<E, Row>> update, MqCode code, String part) {
        assertThatThrownBy(() -> run(p, entity, columns, update))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.getMessage()).contains(part);
                });
        assertThat(p.statements()).isEmpty();
        assertThat(p.rows("select id, status, sku, code from " + table(entity))).containsExactly(STORED);
    }

    /** {@code set}, {@code setNull} and {@code setFromRow} of {@code path} are each refused before any statement. */
    private static <E, T> void refused(InsertProbes p, Class<E> entity, String path, Class<T> type, T value,
            MqCode code, String part) {
        refusedValue(p, entity, path, type, value, code, part);
        refused(p, entity, ids(entity), u -> u.setNull(col(entity, path, type)), code, part);
    }

    private static <E, T> void refusedValue(InsertProbes p, Class<E> entity, String path, Class<T> type, T value,
            MqCode code, String part) {
        var column = col(entity, path, type);
        refused(p, entity, ids(entity), u -> u.set(column, value), code, part);
        refused(p, entity, ids(entity).add(column, r -> value), u -> u.setFromRow(column), code, part);
    }

    /** {@code set}, {@code setFromRow} and {@code setNull} of {@code path} each write {@code stored} and no other. */
    private static <E, T> void written(InsertProbes p, Class<E> entity, String path, Class<T> type, T value,
            String stored, String expected) {
        var column = col(entity, path, type);
        run(p, entity, ids(entity), u -> u.set(column, value));
        assertThat(stored(p, entity, stored)).containsExactly(STORED + "|" + expected);
        run(p, entity, ids(entity).add(column, r -> value), u -> u.setFromRow(column));
        assertThat(stored(p, entity, stored)).containsExactly(STORED + "|" + expected);
        execute(p, entity, upsert(entity, ids(entity), u -> u.setNull(column)));
        assertThat(stored(p, entity, stored)).containsExactly(STORED + "|null");
    }

    /** As {@link #written}, and {@code setFromRow} under a {@code where} and {@code setExpression} do too. */
    private static <E, T> void idWritten(InsertProbes p, Class<E> entity, String path, Class<T> type, T value,
            String stored, String expected) {
        var column = col(entity, path, type);
        String nulls = expected.replaceAll("[0-9]+", "null");
        run(p, entity, ids(entity), u -> u.set(column, value));
        assertThat(stored(p, entity, stored)).containsExactly(STORED + "|" + expected);
        execute(p, entity, upsert(entity, ids(entity), u -> u.setNull(column)));
        assertThat(stored(p, entity, stored)).containsExactly(STORED + "|" + nulls);
        var row = ids(entity).add(column, r -> value);
        run(p, entity, row, u -> u.setFromRow(column));
        assertThat(stored(p, entity, stored)).containsExactly(STORED + "|" + expected);
        run(p, entity, row, u -> u.setExpression(column, (current, incoming, cb) -> incoming));
        assertThat(stored(p, entity, stored)).containsExactly(STORED + "|" + expected);
        var status = col(entity, "status", String.class);
        run(p, entity, row, u -> u.setFromRow(column).where(f -> f.eq(status, "NEW")));
        assertThat(stored(p, entity, stored)).containsExactly(STORED + "|" + expected);
        run(p, entity, row, u -> u.setFromRow(column).where(f -> f.eq(status, "OLD")));
        assertThat(stored(p, entity, stored)).containsExactly(STORED + "|" + nulls);
    }

    private static <E> void assertNull(InsertProbes p, Class<E> entity, String path, Class<?> type, String stored) {
        reset(p, entity);
        p.jdbc("update " + table(entity) + " set " + stored + " = " + (stored.endsWith("code") ? 70 : 7));
        execute(p, entity, upsert(entity, ids(entity), u -> u.setNull(col(entity, path, type))));
        assertThat(stored(p, entity, stored)).containsExactly(STORED + "|null");
    }

    // ---- fixtures

    @MappedSuperclass
    static class Keyed implements Serializable {
        @Id Long id;
    }

    @Entity
    @Table(name = "mq_tvw_target")
    static class Target extends Keyed {
        @Column(unique = true) Long code;
        String status;

        protected Target() {}

        Target(Long id, Long code) {
            this.id = id;
            this.code = code;
        }
    }

    @Entity
    @SoftDelete
    @Table(name = "mq_tvw_hidden")
    static class Hidden extends Keyed {
        protected Hidden() {}

        Hidden(Long id) {
            this.id = id;
        }
    }

    @Embeddable
    static class PairKey implements Serializable {
        Long a;
        Long b;

        protected PairKey() {}

        PairKey(Long a, Long b) {
            this.a = a;
            this.b = b;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof PairKey key && Objects.equals(a, key.a) && Objects.equals(b, key.b);
        }

        @Override
        public int hashCode() {
            return Objects.hash(a, b);
        }
    }

    @MappedSuperclass
    static class PairKeyed implements Serializable {
        @EmbeddedId PairKey id;
    }

    @Entity
    @Table(name = "mq_tvw_pair")
    static class Pair extends PairKeyed {
        protected Pair() {}

        Pair(PairKey id) {
            this.id = id;
        }
    }

    @Embeddable
    static class Item {
        String sku;
    }

    @Embeddable
    static class InnerSpot {
        @Column(name = "in_x") Long x;

        @ManyToOne
        @JoinColumn(name = "in_own_id")
        Target own;

        @ManyToOne
        @JoinColumn(name = "in_coded_code", referencedColumnName = "code")
        Target coded;

        @ManyToOne
        @JoinColumn(name = "in_hidden_id")
        Hidden hidden;

        @ElementCollection
        @CollectionTable(name = "mq_tvw_in_items")
        List<Item> items;
    }

    @MappedSuperclass
    static class BaseSpot {
        Long w;
    }

    @Embeddable
    static class Spot extends BaseSpot {
        Long x;

        @ManyToOne
        @JoinColumn(name = "own_id")
        Target own;

        @ManyToOne
        @JoinColumn(name = "coded_code", referencedColumnName = "code")
        Target coded;

        @ManyToOne
        @JoinColumn(name = "hidden_id")
        Hidden hidden;

        @ManyToOne
        @JoinColumn(name = "pair_a", referencedColumnName = "a")
        @JoinColumn(name = "pair_b", referencedColumnName = "b")
        Pair pair;

        @ElementCollection
        @CollectionTable(name = "mq_tvw_items")
        List<Item> items;

        @Embedded InnerSpot inner;
    }

    @MappedSuperclass
    static class Free<S> {
        @Embedded S spot;
    }

    @MappedSuperclass
    static class Bound<S extends BaseSpot> {
        @Embedded S spot;
    }

    /** Has a column of each name that a path across an association ends with. */
    @Entity
    @Table(name = "mq_tvw_free")
    static class FreeShelf extends Free<Spot> {
        @Id Long id;
        String status;
        String sku;
        Long code;
    }

    @Entity
    @Table(name = "mq_tvw_bound")
    static class BoundShelf extends Bound<Spot> {
        @Id Long id;
        String status;
        String sku;
        Long code;
    }

    @Embeddable
    static class BadgedSpot {
        Long x;

        @OneToOne(mappedBy = "shelf")
        Badge badge;
    }

    @Entity
    @Table(name = "mq_tvw_badged")
    static class BadgedShelf extends Free<BadgedSpot> {
        @Id Long id;
        String status;
        String sku;
        Long code;
    }

    @Entity
    @Table(name = "mq_tvw_badge")
    static class Badge {
        @Id Long id;

        @OneToOne
        @JoinColumn(name = "shelf_id")
        BadgedShelf shelf;
    }

    @Embeddable
    static class Outer extends Free<Spot> {
        Long y;
    }

    /** The variable is a superclass's of an embeddable. */
    @Entity
    @Table(name = "mq_tvw_nested")
    static class NestedShelf {
        @Id Long id;
        String status;
        String sku;
        Long code;
        @Embedded Outer outer;
    }

    @Embeddable
    static class BoxItem {
        Long x;

        @ManyToOne
        @JoinColumn(name = "own_id")
        Target own;
    }

    @Embeddable
    static class Box<T> {
        @Embedded T item;
        @Column(name = "size_of") Long size;
    }

    @Entity
    @Table(name = "mq_tvw_boxed")
    static class BoxedShelf {
        @Id Long id;
        String status;
        String sku;
        Long code;
        @Embedded Box<BoxItem> box;
    }

    @MappedSuperclass
    static class Child<T> {
        @ManyToOne
        @JoinColumn(name = "parent_id")
        T parent;
    }

    @Entity
    @Table(name = "mq_tvw_hidden_child")
    static class HiddenChild extends Child<Hidden> {
        @Id Long id;
        String status;
        String sku;
        Long code;
    }

    @Entity
    @Table(name = "mq_tvw_target_child")
    static class TargetChild extends Child<Target> {
        @Id Long id;
        String status;
        String sku;
        Long code;
    }

    @MappedSuperclass
    static class FreeLinks<T, H, P> {
        @ManyToOne
        @JoinColumn(name = "link_id")
        T link;

        @ManyToOne
        @JoinColumn(name = "link_code", referencedColumnName = "code")
        T coded;

        @ManyToOne
        @JoinColumn(name = "hidden_id")
        H hidden;

        @ManyToOne
        @JoinColumn(name = "pair_a", referencedColumnName = "a")
        @JoinColumn(name = "pair_b", referencedColumnName = "b")
        P pair;
    }

    @MappedSuperclass
    static class BoundLinks<T extends Keyed, H extends Keyed, P extends PairKeyed> {
        @ManyToOne
        @JoinColumn(name = "link_id")
        T link;

        @ManyToOne
        @JoinColumn(name = "link_code", referencedColumnName = "code")
        T coded;

        @ManyToOne
        @JoinColumn(name = "hidden_id")
        H hidden;

        @ManyToOne
        @JoinColumn(name = "pair_a", referencedColumnName = "a")
        @JoinColumn(name = "pair_b", referencedColumnName = "b")
        P pair;
    }

    @Entity
    @Table(name = "mq_tvw_free_linked")
    static class FreeLinked extends FreeLinks<Target, Hidden, Pair> {
        @Id Long id;
        String status;
        String sku;
        Long code;
    }

    @Entity
    @Table(name = "mq_tvw_bound_linked")
    static class BoundLinked extends BoundLinks<Target, Hidden, Pair> {
        @Id Long id;
        String status;
        String sku;
        Long code;
    }

    @Embeddable
    static class FreeLinkedSpot extends FreeLinks<Target, Hidden, Pair> {
        Long x;
    }

    @Entity
    @Table(name = "mq_tvw_free_placed")
    static class FreePlaced {
        @Id Long id;
        String status;
        String sku;
        Long code;
        @Embedded FreeLinkedSpot place;
    }

    @Entity
    @Table(name = "mq_tvw_free_linked_shelf")
    static class FreeLinkedShelf extends Free<FreeLinkedSpot> {
        @Id Long id;
        String status;
        String sku;
        Long code;
    }

    @Embeddable
    static class BoundLinkedSpot extends BoundLinks<Target, Hidden, Pair> {
        Long x;
    }

    @Entity
    @Table(name = "mq_tvw_bound_placed")
    static class BoundPlaced {
        @Id Long id;
        String status;
        String sku;
        Long code;
        @Embedded BoundLinkedSpot place;
    }

    @Entity
    @Table(name = "mq_tvw_bound_linked_shelf")
    static class BoundLinkedShelf extends Free<BoundLinkedSpot> {
        @Id Long id;
        String status;
        String sku;
        Long code;
    }

    @Embeddable
    static class GenericSpot<T> {
        Long x;

        @ManyToOne
        @JoinColumn(name = "link_id")
        T link;

        @ManyToOne
        @JoinColumn(name = "link_code", referencedColumnName = "code")
        T coded;
    }

    @Entity
    @Table(name = "mq_tvw_generic")
    static class GenericPlaced {
        @Id Long id;
        String status;
        String sku;
        Long code;
        @Embedded GenericSpot<Target> place;
    }

    @MappedSuperclass
    static class CopyRow {
        @Id Long id;
        String status;
        String sku;
        Long code;
        Long nextId;
    }

    @MappedSuperclass
    static class CopyLink<P> extends CopyRow {
        @ManyToOne P parent;
    }

    @MappedSuperclass
    static class Forward<Q> extends CopyLink<Q> {}

    @Entity
    @Table(name = "mq_tvw_copy_pair")
    static class PairChild extends Forward<Pair> {}

    @Entity
    @Table(name = "mq_tvw_copy_single")
    static class SingleChild extends Forward<Target> {}

    @Embeddable
    static class Place<P> {
        @ManyToOne P parent;
    }

    @Entity
    @Table(name = "mq_tvw_arg_pair")
    static class PairHolder extends CopyRow {
        @Embedded Place<Pair> spot;
    }

    @Entity
    @Table(name = "mq_tvw_arg_single")
    static class SingleHolder extends CopyRow {
        @Embedded Place<Target> spot;
    }

    @Embeddable
    static class Chain<Q> {
        @Embedded Place<Q> spot;
    }

    @Entity
    @Table(name = "mq_tvw_chain")
    static class ChainChild extends CopyRow {
        @Embedded Chain<Target> outer;
    }

    @MappedSuperclass
    static class PlacedLink<P> {
        @ManyToOne P parent;
    }

    @Embeddable
    static class PairPlace extends PlacedLink<Pair> {}

    @Entity
    @Table(name = "mq_tvw_split")
    static class PlacedChild extends CopyRow {
        @Embedded PairPlace spot;
    }

    @Embeddable
    static class Nest {
        @Embedded PairPlace spot;
    }

    @Entity
    @Table(name = "mq_tvw_split_nested")
    static class NestedChild extends CopyRow {
        @Embedded Nest outer;
    }
}
