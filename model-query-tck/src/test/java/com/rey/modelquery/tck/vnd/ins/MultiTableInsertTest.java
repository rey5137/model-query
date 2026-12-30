package com.rey.modelquery.tck.vnd.ins;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.portability.PortabilityCheck;
import com.rey.modelquery.portability.Target;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.harness.TckVendor;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.Table;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Check the stored columns independently of the reported count and the polymorphic read (D-435). */
class MultiTableInsertTest {

    record Row(Long id, String code, String description) {}

    @TckTest
    void ac_vnd_33_the_provider_can_report_success_and_store_only_the_parent_id(TckDatabase db) {
        // Exercise the provider directly so the write gate cannot mask the behaviour behind D-435.
        var inserts = new HibernateProviderSupport().inserts().orElseThrow();
        try (var p = InsertProbes.withRoots(db, GateParent.class, GateMiddle.class, GateLeaf.class)) {
            var count = p.factory().fromTransaction(em -> inserts.insertValues(em, GateParent.class,
                    List.of("id", "code", "description"), List.of(List.of(1L, "A", "first")),
                    Optional.empty()).executeUpdate());
            assertThat(count).isEqualTo(1);
            boolean losesValues = InsertProbes.hibernateMajor() == 7
                    && (db.vendor() == TckVendor.H2 || db.vendor() == TckVendor.MYSQL);
            assertThat(p.rows("select id, code, description from mq_gate_parent"))
                    .containsExactly(losesValues ? "1|null|null" : "1|A|first");
        }
    }

    @TckTest
    void ac_wrt_65_persist_the_parent_or_insert_the_leaf_to_store_every_named_value(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, GateParent.class, GateMiddle.class, GateLeaf.class)) {
            var row = new Row(1L, "A", "first");
            var persist = ModelPersist.of(columns(GateParent.class), Long.class, row);
            var key = p.factory().fromTransaction(em -> ModelQueryExecutor
                    .create(em, GateParent.class, ModelQueryConfig.defaults()).persist(persist));
            assertThat(key).isEqualTo(row.id());
            assertThat(p.rows("select id, code, description from mq_gate_parent")).containsExactly("1|A|first");

            var leaf = new Row(2L, "B", "second");
            var insert = ValuesInsert.builder(columns(GateLeaf.class), Long.class, List.of(leaf)).build();
            var count = p.factory().fromTransaction(em -> ModelQueryExecutor
                    .create(em, GateLeaf.class, ModelQueryConfig.defaults()).insert(insert));
            assertThat(count).isEqualTo(1);
            assertThat(p.rows("select id, code, description from mq_gate_leaf")).containsExactly("2|B|second");
        }
    }

    @TckTest
    void ac_wrt_65_one_table_accepts_values_selects_and_conflicts(TckDatabase db) {
        try (var p = open(db)) {
            inserts(p, GateLeaf.class, "mq_gate_leaf");
            inserts(p, SingleParent.class, "mq_gate_single");
            assertThat(p.rows("select distinct dtype from mq_gate_single")).containsExactly("parent");
            write(p, SingleLeaf.class, x -> x.insert(ValuesInsert.builder(columns(SingleLeaf.class),
                    Long.class, List.of(new Row(6L, "L", "leaf"))).build()));
            assertThat(p.rows("select dtype, code, description from mq_gate_single where id=6"))
                    .containsExactly("leaf|L|leaf");
        }
    }

    private static <E> void inserts(InsertProbes p, Class<E> entity, String table) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Row.class, root, "id", Long.class);
        var code = ColumnField.of(Row.class, root, "code", String.class);
        var description = ColumnField.of(Row.class, root, "description", String.class);
        var source = TableField.root(InsSourceEntity.class);
        var select = ModelInsert.select(columns(entity), source)
                .map(id, ColumnField.of(Row.class, source, "id", Long.class))
                .map(code, ColumnField.of(Row.class, source, "code", String.class))
                .map(description, ColumnField.of(Row.class, source, "name", String.class)).all();
        String rows = "select id, code, description from " + table + " order by id";
        for (var copy : List.of(select.build(), select.chunked(ChunkOptions.size(1)).build())) {
            write(p, entity, x -> assertThat(x.insert(copy)).isEqualTo(3));
            assertThat(p.rows(rows)).containsExactly("1|s1|S1", "2|s2|S2", "3|s3|S3");
            p.jdbc("delete from " + table);
        }

        var initial = new Row(4L, "old", "before");
        write(p, entity, x -> x.insert(ValuesInsert.builder(columns(entity), Long.class, List.of(initial)).build()));
        assertThat(p.rows(rows)).containsExactly("4|old|before");
        for (long key : List.of(4L, 5L)) {
            var row = new Row(key, "new", "after");
            var builder = ValuesInsert.builder(columns(entity), Long.class, List.of(row)).onConflict(id);
            var skip = builder.doNothing().anyUniqueKey().build();
            boolean rendered = new HibernateProviderSupport().inserts().orElseThrow().doNothingRendered(p.factory());
            if (rendered) {
                write(p, entity, x -> x.insert(skip));
            } else {
                // Hibernate 6.6 on a MERGE dialect would execute a plain insert (R-WRT-34).
                assertThatThrownBy(() -> write(p, entity, x -> x.insert(skip)))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1804))
                        .hasMessageContaining("does not render doNothing()");
            }
            String stored = "select code, description from " + table + " where id=" + key;
            assertThat(p.rows(stored)).containsExactlyElementsOf(key == 4 ? List.of("old|before")
                    : rendered ? List.of("new|after") : List.of());
            if (key == 5) {
                p.jdbc("delete from " + table + " where id=5");
            }
            var update = builder.doUpdate(u -> u.setFromRow(code, description)).anyUniqueKey().build();
            write(p, entity, x -> x.insert(update));
            assertThat(p.rows(stored)).containsExactly("new|after");
        }
        assertThat(p.rows(rows)).containsExactly("4|new|after", "5|new|after");
    }

    @TckTest
    void ac_wrt_65_returned_keys_identify_the_leaf_rows(TckDatabase db) {
        // The assigned id of GateLeaf cannot be returned (MQ1807). Use a generated-id leaf here.
        try (var p = InsertProbes.withRoots(db, GeneratedParent.class, GeneratedLeaf.class)) {
            var root = TableField.root(GeneratedLeaf.class);
            var target = InsertColumns.<Row, GeneratedLeaf>of(root)
                    .add(ColumnField.of(Row.class, root, "code", String.class), Row::code)
                    .add(ColumnField.of(Row.class, root, "description", String.class), Row::description);
            var insert = ValuesInsert.builder(target, Long.class,
                    List.of(new Row(null, "A", "first"), new Row(null, "B", "second"))).build();
            var keys = p.factory().fromTransaction(em -> ModelQueryExecutor
                    .create(em, GeneratedLeaf.class, ModelQueryConfig.defaults()).insertReturningKeys(insert));
            assertThat(keys).hasSize(2).doesNotContainNull().doesNotHaveDuplicates();
            assertThat(p.rows("select id, code, description from mq_gate_generated order by code"))
                    .containsExactly(keys.get(0) + "|A|first", keys.get(1) + "|B|second");
        }
    }

    @TckTest
    void ac_wrt_65_parent_writes_reach_subclass_rows_by_both_routes(TckDatabase db) {
        try (var p = open(db)) {
            parentWrites(p, GateParent.class, GateMiddle.class, GateLeaf.class, () -> hierarchy(p));
            parentWrites(p, SingleParent.class, SingleLeaf.class, SingleLeaf.class,
                    () -> p.rows("select id, code, description from mq_gate_single order by id"));
        }
    }

    private static <E, M extends E, L extends E> void parentWrites(InsertProbes p, Class<E> parent,
            Class<M> middle, Class<L> leaf, Supplier<List<String>> rows) {
        var root = TableField.root(parent);
        var key = PrimaryKey.of(ColumnField.of(Row.class, root, "id", Long.class));
        var code = ColumnField.of(Row.class, root, "code", String.class);
        var update = ModelUpdate.builder(root).primaryKey(key).set(code, "changed").all();
        var delete = ModelDelete.builder(root).primaryKey(key).all();
        for (boolean entities : List.of(false, true)) {
            write(p, parent, x -> x.persist(ModelPersist.of(columns(parent),
                    Long.class, new Row(1L, "A", "first"))));
            write(p, middle, x -> x.persist(ModelPersist.of(columns(middle),
                    Long.class, new Row(2L, "B", "second"))));
            write(p, leaf, x -> x.persist(ModelPersist.of(columns(leaf),
                    Long.class, new Row(3L, "C", "third"))));
            assertThat(rows.get()).containsExactly("1|A|first", "2|B|second", "3|C|third");
            write(p, parent, x -> assertThat(x.update(
                    (entities ? update.throughEntities() : update).build())).isEqualTo(3));
            assertThat(rows.get()).containsExactly("1|changed|first", "2|changed|second", "3|changed|third");
            write(p, parent, x -> assertThat(x.delete(
                    (entities ? delete.throughEntities() : delete).build())).isEqualTo(3));
            assertThat(rows.get()).isEmpty();
        }
    }

    private static List<String> hierarchy(InsertProbes p) {
        return p.rows("select id, code, description from mq_gate_parent union all "
                + "select id, code, description from mq_gate_middle union all "
                + "select id, code, description from mq_gate_leaf order by id");
    }

    @TckTest
    void ac_err_06_ac_wrt_65_multi_table_inserts_stop_before_the_flush(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, GateParent.class, GateMiddle.class, GateLeaf.class,
                InsJoinedEntity.class, InsJoinedChildEntity.class, InsSecondaryEntity.class)) {
            p.jdbc("insert into mq_gate_parent(id, code) values(4, 'before')");
            p.jdbc("insert into mq_gate_middle(id, code) values(5, 'before')");
            p.jdbc("insert into ins_joined(id, name) values(6, 'before'), (7, 'before')");
            p.jdbc("insert into ins_joined_child(id, detail) values(7, 'child')");
            p.jdbc("insert into ins_secondary(id, name) values(8, 'before')");
            p.jdbc("insert into ins_secondary_extra(id, extra) values(8, 'extra')");
            refused(p, GateParent.class, "code", 4L, "TABLE_PER_CLASS inheritance");
            refused(p, GateMiddle.class, "code", 5L, "TABLE_PER_CLASS inheritance");
            refused(p, InsJoinedEntity.class, "name", 6L, "JOINED inheritance");
            refused(p, InsJoinedChildEntity.class, "name", 7L, "JOINED inheritance");
            refused(p, InsSecondaryEntity.class, "name", 8L, "a @SecondaryTable or a to-one's @JoinTable");
            assertThat(hierarchy(p)).containsExactly("4|before|null", "5|before|null");
            assertThat(p.rows("select id, name from ins_joined order by id")).containsExactly("6|before", "7|before");
            assertThat(p.rows("select id, detail from ins_joined_child")).containsExactly("7|child");
            assertThat(p.rows("select id, name from ins_secondary")).containsExactly("8|before");
            assertThat(p.rows("select id, extra from ins_secondary_extra")).containsExactly("8|extra");
            var root = TableField.root(InsSecondaryEntity.class);
            var columns = InsertColumns.<Row, InsSecondaryEntity>of(root)
                    .addKey(ColumnField.of(Row.class, root, "id", Long.class), Row::id)
                    .add(ColumnField.of(Row.class, root, "name", String.class), Row::code)
                    .add(ColumnField.of(Row.class, root, "extra", String.class), Row::description);
            write(p, InsSecondaryEntity.class, x -> assertThat(x.persist(ModelPersist.of(columns, Long.class,
                    new Row(9L, "new", "detail")))).isEqualTo(9L));
            assertThat(p.rows("select id, name from ins_secondary order by id")).containsExactly("8|before", "9|new");
            assertThat(p.rows("select id, extra from ins_secondary_extra order by id"))
                    .containsExactly("8|extra", "9|detail");
        }
    }

    @TckTest
    void ac_err_06_update_the_concrete_subclass_then_insert_if_missing(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, AbstractSingle.class, ConcreteSingle.class)) {
            var root = TableField.root(ConcreteSingle.class);
            var id = ColumnField.of(Row.class, root, "id", Long.class);
            var code = ColumnField.of(Row.class, root, "code", String.class);
            for (var row : List.of(new Row(4L, "new", "first"), new Row(4L, "changed", "second"))) {
                write(p, ConcreteSingle.class, x -> {
                    var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id)).set(code, row.code())
                            .where(f -> f.eq(id, row.id())).build();
                    if (x.update(update) == 0) {
                        x.insert(ValuesInsert.builder(columns(ConcreteSingle.class), Long.class, List.of(row)).build());
                    }
                });
                assertThat(p.rows("select id, code, description from mq_gate_abs_single"))
                        .containsExactly("4|" + row.code() + "|first");
            }
        }
    }

    @TckTest
    void ac_wrt_65_ac_err_06_create_the_concrete_subclass_and_modify_it_through_the_abstract_root(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, AbstractSingle.class, ConcreteSingle.class, AbstractJoined.class,
                ConcreteJoined.class, AbstractUnion.class, ConcreteUnion.class)) {
            abstractWrites(p, AbstractSingle.class, ConcreteSingle.class, "mq_gate_abs_single", false);
            abstractWrites(p, AbstractJoined.class, ConcreteJoined.class, "mq_gate_abs_joined", true);
            abstractWrites(p, AbstractUnion.class, ConcreteUnion.class, "mq_gate_concrete_union", false);
        }
    }

    private static <E, L extends E> void abstractWrites(InsertProbes p, Class<E> parent, Class<L> leaf,
            String table, boolean joined) {
        var root = TableField.root(parent);
        var key = PrimaryKey.of(ColumnField.of(Row.class, root, "id", Long.class));
        var code = ColumnField.of(Row.class, root, "code", String.class);
        var update = ModelUpdate.builder(root).primaryKey(key).set(code, "changed").all();
        var delete = ModelDelete.builder(root).primaryKey(key).all();
        var row = new Row(4L, "A", "first");
        String sql = "select id, code, description from " + table;
        for (boolean entities : List.of(false, true)) {
            if (joined) {
                write(p, leaf, x -> x.persist(ModelPersist.of(columns(leaf), Long.class, row)));
                assertThat(p.rows("select id from mq_gate_concrete_joined")).containsExactly("4");
            } else {
                write(p, leaf, x -> x.insert(ValuesInsert.builder(columns(leaf), Long.class, List.of(row)).build()));
            }
            assertThat(p.rows(sql)).containsExactly("4|A|first");
            if (!entities) {
                refused(p, parent, "code", 4L, "MQ1805: " + parent.getSimpleName()
                        + ": the target is abstract. The mapping cannot create an instance of it. "
                        + "Insert a concrete subclass written through one table, or use persist(...) "
                        + "on the concrete subclass", true);
                assertThat(p.rows(sql)).containsExactly("4|A|first");
            }
            write(p, parent, x -> assertThat(x.update(
                    (entities ? update.throughEntities() : update).build())).isOne());
            assertThat(p.rows(sql)).containsExactly("4|changed|first");
            write(p, parent, x -> assertThat(x.delete(
                    (entities ? delete.throughEntities() : delete).build())).isOne());
            assertThat(p.rows(sql)).isEmpty();
            if (joined) {
                assertThat(p.rows("select id from mq_gate_concrete_joined")).isEmpty();
            }
        }
    }

    private static <E> void refused(InsertProbes p, Class<E> entity, String attribute, long existing, String mapping) {
        String fix = mapping.startsWith("TABLE_PER_CLASS")
                ? "insert the concrete leaf entity if that is the intended type, or use persist(...)"
                : "use persist(...)";
        String message = "MQ1805: " + entity.getSimpleName() + ": the root is mapped with " + mapping
                + " and written through several tables. A bulk insert can report success while losing named values. "
                + "To store the row, " + fix;
        refused(p, entity, attribute, existing, message, false);
    }

    private static <E> void refused(InsertProbes p, Class<E> entity, String attribute, long existing,
            String message, boolean abstractTarget) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Row.class, root, "id", Long.class);
        var value = ColumnField.of(Row.class, root, attribute, String.class);
        var target = InsertColumns.<Row, E>of(root).addKey(id, Row::id).add(value, Row::code);
        var source = TableField.root(InsSourceEntity.class);
        var select = ModelInsert.select(target, source)
                .map(id, ColumnField.of(Row.class, source, "id", Long.class))
                .map(value, ColumnField.of(Row.class, source, "code", String.class)).all();
        var insert = ValuesInsert.builder(target, Long.class, List.of(new Row(9L, "new", null))).build();
        p.factory().inTransaction(em -> {
            var x = ModelQueryExecutor.create(em, entity, ModelQueryConfig.defaults());
            var pending = em.find(InsSourceEntity.class, 1L);
            pending.code = "pending";
            p.forget();
            BiConsumer<Runnable, String> expect = (action, expected) -> {
                assertThatThrownBy(action::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1805)).hasMessage(expected);
                assertThat(p.statements()).isEmpty();
                assertThat(em.contains(pending)).isTrue();
                assertThat(em.isDirty()).isTrue();
            };
            Consumer<Runnable> check = action -> expect.accept(action, message);
            if (abstractTarget) {
                check.accept(() -> x.persist(ModelPersist.of(target, Long.class, new Row(9L, "new", null))));
            }
            check.accept(() -> x.insert(insert));
            check.accept(() -> x.insertReturningKeys(insert));
            check.accept(() -> x.insert(select.build()));
            check.accept(() -> x.insert(select.chunked(ChunkOptions.size(1)).build()));
            // The root refusal precedes advice about overlap, uniqueness and vendor support.
            check.accept(() -> x.insert(ModelInsert.select(target, root).map(id, id).map(value, value)
                    .all().chunked(ChunkOptions.size(1)).build()));
            var builder = ValuesInsert.builder(target, Long.class, List.of(new Row(9L, "new", null)));
            check.accept(() -> x.insert(builder.onConflict(value).doNothing().anyUniqueKey().build()));
            check.accept(() -> x.insert(builder.onConflict(id).doNothing().build()));
            for (long key : List.of(9L, existing)) {
                var row = new Row(key, "new", null);
                var conflict = ValuesInsert.builder(target, Long.class, List.of(row)).onConflict(id);
                expect.accept(() -> x.insert(conflict.doUpdate(u -> u.setFromRow(value)).anyUniqueKey().build()),
                        abstractTarget ? "MQ1805: " + entity.getSimpleName()
                                + ": the target is abstract. The mapping cannot create an instance of it. "
                                + "Update the concrete subclass. If no row changed, insert it or use persist(...)"
                                : message);
                check.accept(() -> x.insert(conflict.doNothing().anyUniqueKey().build()));
            }
            // Discard only the pending change. Any accidental writes would commit and show up in the JDBC reads.
            em.detach(pending);
        });
        assertThat(p.rows("select code from ins_source where id=1")).containsExactly("s1");
    }

    @Test
    void ac_ins_43_portability_refuses_a_multi_table_target_before_sql() {
        var insert = ValuesInsert.builder(columns(GateParent.class), Long.class,
                List.of(new Row(1L, "A", "first"))).build();
        var h2 = Target.of(DatabaseVendor.H2, "2.3.232");
        var postgres = Target.of(DatabaseVendor.POSTGRESQL, "15.4");
        var mysql = Target.of(DatabaseVendor.MYSQL, "8.0.36");
        var check = PortabilityCheck.of(List.of(GateParent.class, GateMiddle.class, GateLeaf.class),
                        ModelQueryConfig.defaults()).targets(h2, postgres, mysql)
                .call("parent", GateParent.class, x -> x.insert(insert));
        assertThatThrownBy(check::assertPortable).isInstanceOf(AssertionError.class)
                .hasMessageContaining("parent on " + h2 + ": REFUSED MQ1805: GateParent")
                .hasMessageContaining("parent on " + postgres + ": REFUSED MQ1805: GateParent")
                .hasMessageContaining("parent on " + mysql + ": REFUSED MQ1805: GateParent");
    }

    private static InsertProbes open(TckDatabase db) {
        return InsertProbes.withRoots(db, GateParent.class, GateMiddle.class, GateLeaf.class,
                SingleParent.class, SingleLeaf.class);
    }

    private static <E> void write(InsertProbes p, Class<E> entity, Consumer<ModelQueryExecutor<E>> work) {
        p.factory().inTransaction(em ->
                work.accept(ModelQueryExecutor.create(em, entity, ModelQueryConfig.defaults())));
    }

    @MappedSuperclass
    abstract static class GateRow {
        @Id Long id;
        String code;
        String description;
    }

    @Entity
    @Table(name = "mq_gate_abs_single")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    abstract static class AbstractSingle extends GateRow {}

    @Entity
    @DiscriminatorValue("concrete")
    static class ConcreteSingle extends AbstractSingle {}

    @Entity
    @Table(name = "mq_gate_abs_joined")
    @Inheritance(strategy = InheritanceType.JOINED)
    abstract static class AbstractJoined extends GateRow {}

    @Entity
    @Table(name = "mq_gate_concrete_joined")
    static class ConcreteJoined extends AbstractJoined {}

    @Entity
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    abstract static class AbstractUnion extends GateRow {}

    @Entity
    @Table(name = "mq_gate_concrete_union")
    static class ConcreteUnion extends AbstractUnion {}

    @Entity
    @Table(name = "mq_gate_single")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    @DiscriminatorValue("parent")
    static class SingleParent {
        @Id Long id;
        String code;
        String description;
    }

    @Entity
    @DiscriminatorValue("leaf")
    static class SingleLeaf extends SingleParent {}

    @Entity
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    abstract static class GeneratedParent {
        @Id @GeneratedValue(strategy = GenerationType.SEQUENCE) Long id;
        String code;
        String description;
    }

    @Entity
    @Table(name = "mq_gate_generated")
    static class GeneratedLeaf extends GeneratedParent {}

    private static <E> InsertColumns<Row, E> columns(Class<E> entity) {
        var root = TableField.root(entity);
        return InsertColumns.<Row, E>of(root)
                .addKey(ColumnField.of(Row.class, root, "id", Long.class), Row::id)
                .add(ColumnField.of(Row.class, root, "code", String.class), Row::code)
                .add(ColumnField.of(Row.class, root, "description", String.class), Row::description);
    }

    @Entity
    @Table(name = "mq_gate_parent")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    static class GateParent {
        @Id Long id;
        String code;
        String description;
    }

    @Entity
    @Table(name = "mq_gate_middle")
    static class GateMiddle extends GateParent {}

    @Entity
    @Table(name = "mq_gate_leaf")
    static class GateLeaf extends GateMiddle {}
}
