package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ConflictUpdate;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrimaryKeyJoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.JoinType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.function.UnaryOperator;
import org.hibernate.annotations.JoinFormula;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.annotations.SoftDelete;

/**
 * Bulk writes of a to-one whose target the provider always joins ({@code @SoftDelete}, on Hibernate 7
 * {@code @SQLRestriction}) and whose foreign key references another column than the id or is in a {@code @JoinTable}:
 * refused as one that references the id is, since the provider writes and reads it no better (spec api/10 R-COL-29,
 * api/14 R-WRT-14, R-WRT-34, vendor/40 R-VND-13, D-423).
 */
class JoinedTargetWriteTest {

    /**
     * One root with a to-one {@code target} and another in {@code spot}, by the code or through a join table. Rows 1
     * to 3 reference the live target (id 10, code 20), none, and the hidden one (id 11, code 21).
     */
    private record Mapping<E, T>(Class<E> root, Class<T> target, String table, boolean tabled, T live) {

        TableField<E, E> rootField() {
            return TableField.root(root);
        }

        <C> ColumnField<Row, E, C> column(String name, Class<C> type) {
            return ColumnField.of(Row.class, rootField(), name, type);
        }

        ColumnField<Row, E, Long> id() {
            return column("id", Long.class);
        }

        ColumnField<Row, E, String> status() {
            return column("status", String.class);
        }

        PrimaryKey<Row, Long> key() {
            return PrimaryKey.of(id());
        }

        /** Whether the provider joins the target wherever it reads the to-one. */
        boolean joined() {
            return target == Soft.class || InsertProbes.hibernateMajor() >= 7;
        }

        long liveKey() {
            return tabled ? 10L : 20L;
        }

        /** Each row's id, status and foreign key of {@code target} or, with {@code embedded}, of {@code spot}. */
        List<String> rows(InsertProbes p, boolean embedded) {
            return p.rows(tabled
                    ? "select r.id, r.status, j." + (embedded ? "spot_id" : "target_id") + " from " + table
                            + " r left join " + table + (embedded ? "_s" : "_t")
                            + " j on j.root_id = r.id order by r.id"
                    : "select id, status, " + (embedded ? "spot_code" : "target_code") + " from " + table
                            + " order by id");
        }

        void seed(InsertProbes p) {
            if (tabled) {
                p.jdbc("delete from " + table + "_t");
                p.jdbc("delete from " + table + "_s");
            }
            p.jdbc("delete from " + table);
            for (int row = 1; row <= 3; row++) {
                String code = row == 2 ? "null" : row == 1 ? "20" : "21";
                p.jdbc(tabled ? "insert into " + table + " (id, status) values (" + row + ", 'NEW')"
                        : "insert into " + table + " (id, status, target_code, spot_code) values (" + row + ", 'NEW', "
                                + code + ", " + code + ")");
                if (tabled && row != 2) {
                    String target = row == 1 ? "10" : "11";
                    p.jdbc("insert into " + table + "_t (root_id, target_id) values (" + row + ", " + target + ")");
                    p.jdbc("insert into " + table + "_s (root_id, spot_id) values (" + row + ", " + target + ")");
                }
            }
        }

        List<String> seeded() {
            return List.of("1|NEW|" + liveKey(), "2|NEW|null", "3|NEW|" + (liveKey() + 1));
        }
    }

    private static final List<Mapping<?, ?>> MAPPINGS = List.of(
            new Mapping<>(SoftByCode.class, Soft.class, "mq_jt_soft_code", false, new Soft(10L, 20L)),
            new Mapping<>(SoftByTable.class, Soft.class, "mq_jt_soft_table", true, new Soft(10L, 20L)),
            new Mapping<>(FilteredByCode.class, Filtered.class, "mq_jt_flt_code", false, new Filtered(10L, 20L, true)),
            new Mapping<>(FilteredByTable.class, Filtered.class, "mq_jt_flt_table", true,
                    new Filtered(10L, 20L, true)));

    @TckTest
    void ac_err_06_a_to_one_join_table_is_named_in_the_refusal(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            var root = TableField.root(SoftByTable.class);
            var id = ColumnField.of(Row.class, root, "id", Long.class);
            var target = InsertColumns.<Row, SoftByTable>of(root).addKey(id, Row::id);
            var insert = ValuesInsert.builder(target, Long.class, List.of(new Row(3L))).build();
            refused(p, SoftByTable.class, x -> x.insert(insert), MqCode.MQ1805, "a to-one's @JoinTable",
                    "use persist(...)");
            p.factory().inTransaction(em -> {
                var soft = em.find(Soft.class, 10L);
                var columns = target.add(ColumnField.of(Row.class, root, "status", String.class), r -> "NEW")
                        .add(ColumnField.of(Row.class, root, "target", Soft.class), r -> soft)
                        .add(ColumnField.of(Row.class, root, "spot.target", Soft.class), r -> soft);
                var x = ModelQueryExecutor.create(em, SoftByTable.class, ModelQueryConfig.defaults());
                assertThat(x.persist(ModelPersist.of(columns, Long.class, new Row(3L)))).isEqualTo(3L);
            });
            assertThat(p.rows("select id, status from mq_jt_soft_table")).containsExactly("3|NEW");
            assertThat(p.rows("select root_id, target_id from mq_jt_soft_table_t")).containsExactly("3|10");
            assertThat(p.rows("select root_id, spot_id from mq_jt_soft_table_s")).containsExactly("3|10");
        }
    }

    // ---- AC-WRT-58: the key references another column, or is in a join table

    @TckTest
    void ac_wrt_58_the_provider_reports_a_joined_target_whatever_its_key_references(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            var support = new HibernateProviderSupport();
            for (Mapping<?, ?> mapping : MAPPINGS) {
                for (String toOne : List.of("target", "spot.target")) {
                    assertThat(support.foreignKeyColumn(p.factory(), mapping.root(), toOne))
                            .as("%s.%s", mapping.root().getSimpleName(), toOne)
                            .isEqualTo(mapping.joined() ? ForeignKeyColumn.TARGET_JOINED : ForeignKeyColumn.JOINS);
                    // Never a proof of what the key references
                    assertThat(support.foreignKeyColumn(p.factory(), mapping.root(), toOne + ".id"))
                            .as("%s.%s.id", mapping.root().getSimpleName(), toOne)
                            .isIn(ForeignKeyColumn.TARGET_JOINED, ForeignKeyColumn.JOINS);
                }
            }
            assertThat(support.foreignKeyColumn(p.factory(), Ghosts.class, "byFormula"))
                    .isEqualTo(ForeignKeyColumn.TARGET_JOINED);
            // An optional one-to-one on the primary key is joined too: its target may be missing
            assertThat(support.foreignKeyColumn(p.factory(), SharedKey.class, "plain"))
                    .isEqualTo(ForeignKeyColumn.TARGET_JOINED);
            // A not-found action joins too, but LEFT, and leaves the key written right
            assertThat(support.foreignKeyColumn(p.factory(), Ghosts.class, "plain")).isEqualTo(ForeignKeyColumn.JOINS);
            assertThat(support.foreignKeyColumn(p.factory(), Ghosts.class, "soft")).isEqualTo(ForeignKeyColumn.JOINS);
        }
    }

    @TckTest
    void ac_wrt_58_a_write_filter_on_a_joined_target_by_code_or_join_table_is_mq1004(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            MAPPINGS.forEach(mapping -> filters(p, mapping));
        }
    }

    private static <E, T> void filters(InsertProbes p, Mapping<E, T> m) {
        m.seed(p);
        var toOne = m.column("target", m.target());
        var embedded = m.column("spot.target", m.target());
        var byId = m.column("target", Long.class);
        var filters = new LinkedHashMap<UnaryOperator<Filters<Row>>, String>();
        for (var column : List.of(toOne, embedded)) {
            filters.put(f -> f.isNull(column), column.name());
            filters.put(f -> f.isNotNull(column), column.name());
            filters.put(f -> f.eq(column, m.live()), column.name());
        }
        filters.put(f -> f.isNull(byId), "target");
        filters.put(f -> f.eq(byId, 10L), "target");
        if (m.joined()) {
            filters.forEach((filter, column) -> {
                refused(p, m, x -> x.update(update(m, filter).build()), MqCode.MQ1004, column, "always joins");
                refused(p, m, x -> x.update(update(m, filter).throughEntities().build()), MqCode.MQ1004, column,
                        "always joins");
                refused(p, m, x -> x.delete(delete(m, filter).build()), MqCode.MQ1004, column, "always joins");
                refused(p, m, x -> x.delete(delete(m, filter).throughEntities().build()), MqCode.MQ1004, column,
                        "always joins");
                // A join table is a table of the root that no insert writes
                refused(p, m, x -> x.insert(upsert(m, u -> u.setFromRow(m.status()).where(filter))),
                        m.tabled() ? MqCode.MQ1805 : MqCode.MQ1004, m.tabled() ? "@SecondaryTable" : column);
            });
            assertThat(m.rows(p, false)).isEqualTo(m.seeded());
            assertThat(m.rows(p, true)).isEqualTo(m.seeded());
            waysOut(p, m, byId);
            return;
        }
        // Hibernate 6 does not join a restricted target
        for (var column : List.of(toOne, embedded)) {
            m.seed(p);
            assertThat(write(p, m, x -> x.update(update(m, f -> f.isNull(column)).build()))).isEqualTo(1);
            if (!m.tabled()) {
                write(p, m, x -> x.insert(upsert(m, u -> u.set(m.status(), "UPSERTED").where(f -> f.isNull(column)))));
            }
            assertThat(m.rows(p, false)).containsExactly("1|NEW|" + m.liveKey(),
                    m.tabled() ? "2|DONE|null" : "2|UPSERTED|null", "3|NEW|" + (m.liveKey() + 1));
            assertThat(write(p, m, x -> x.delete(delete(m, f -> f.isNull(column)).build()))).isEqualTo(1);
            assertThat(m.rows(p, false)).containsExactly("1|NEW|" + m.liveKey(), "3|NEW|" + (m.liveKey() + 1));
        }
        refused(p, m, x -> x.update(update(m, f -> f.isNull(byId)).build()), MqCode.MQ1004, "target",
                "the provider reports that it is not");
    }

    /** A basic attribute of the key's column, or for a join table, which has none, the keys that a query reads. */
    private static <E> void waysOut(InsertProbes p, Mapping<E, ?> m, ColumnField<Row, E, Long> toOne) {
        if (m.tabled()) {
            var without = ModelQuery.builder(m.rootField(), row -> new Row(row.get(m.id())))
                    .select(SelectSet.of(m.id())).primaryKey(m.key()).where(f -> f.isNull(toOne))
                    .orderBy(m.id().asc()).build();
            List<Long> keys = p.factory().fromTransaction(session -> ModelQueryExecutor.create(session, m.root(),
                    ModelQueryConfig.defaults()).list(without, Limit.unlimited()).stream().map(Row::id).toList());
            assertThat(keys).containsExactly(2L, 3L); // a LEFT join: no target, and a hidden one
            assertThat(write(p, m, x -> x.update(ModelUpdate.builder(m.rootField()).primaryKey(m.key())
                    .set(m.status(), "DONE").whereKeys(keys).build()))).isEqualTo(2);
            return;
        }
        for (String basic : List.of("targetKey", "spotKey")) {
            var key = m.column(basic, Long.class);
            m.seed(p);
            assertThat(write(p, m, x -> x.update(update(m, f -> f.isNull(key)).build()))).isEqualTo(1);
            assertThat(m.rows(p, false)).containsExactly("1|NEW|20", "2|DONE|null", "3|NEW|21");
            assertThat(write(p, m, x -> x.delete(delete(m, f -> f.eq(key, 21L)).build()))).isEqualTo(1);
            assertThat(m.rows(p, false)).containsExactly("1|NEW|20", "2|DONE|null");
        }
    }

    @TckTest
    void ac_wrt_58_an_assignment_of_a_joined_target_by_code_or_join_table_never_writes_the_roots_id(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            MAPPINGS.forEach(mapping -> assignments(p, mapping));
        }
    }

    private static <E, T> void assignments(InsertProbes p, Mapping<E, T> m) {
        // Bulk updates: a root to-one is assigned by its target's id, one in an embeddable by its entity
        bulkAssignment(p, m, m.column("target", Long.class), 10L);
        bulkAssignment(p, m, m.column("spot.target", m.target()), m.live());

        conflictAssignment(p, m, m.column("target", Long.class), 10L);
        conflictAssignment(p, m, m.column("spot.target", m.target()), m.live());
    }

    private static <E, C> void bulkAssignment(InsertProbes p, Mapping<E, ?> m, ColumnField<Row, E, C> column, C live) {
        boolean embedded = column.name().startsWith("spot");
        var root = ModelUpdate.builder(m.rootField()).primaryKey(m.key());
        m.seed(p);
        if (m.joined()) {
            String[] says = {column.name(), "always joins", "throughEntities()"};
            refused(p, m, x -> x.update(root.set(column, live).whereKey(2L).build()), MqCode.MQ1004, says);
            refused(p, m, x -> x.update(root.set(column, live).all().build()), MqCode.MQ1004, says);
            refused(p, m, x -> x.update(root.setNull(column).whereKey(1L).build()), MqCode.MQ1004, says);
            assertThat(m.rows(p, embedded)).isEqualTo(m.seeded());
        } else {
            assertThat(write(p, m, x -> x.update(root.set(column, live).whereKey(2L).build()))).isEqualTo(1);
            assertThat(m.rows(p, embedded)).containsExactly("1|NEW|" + m.liveKey(), "2|NEW|" + m.liveKey(),
                    "3|NEW|" + (m.liveKey() + 1));
        }
        // The way the message names
        m.seed(p);
        write(p, m, x -> x.update(root.set(column, live).whereKey(2L).throughEntities().build()));
        assertThat(m.rows(p, embedded)).containsExactly("1|NEW|" + m.liveKey(), "2|NEW|" + m.liveKey(),
                "3|NEW|" + (m.liveKey() + 1));
        if (embedded && m.tabled()) {
            return; // Hibernate 7.4's own flush fails to remove this row on MySQL (D-423)
        }
        write(p, m, x -> x.update(root.setNull(column).whereKey(1L).throughEntities().build()));
        assertThat(m.rows(p, embedded)).containsExactly("1|NEW|null", "2|NEW|" + m.liveKey(),
                "3|NEW|" + (m.liveKey() + 1));
    }

    private static <E, C> void conflictAssignment(InsertProbes p, Mapping<E, ?> m, ColumnField<Row, E, C> column,
            C live) {
        m.seed(p);
        boolean embedded = column.name().startsWith("spot");
        var set = upsert(m, u -> u.set(column, live));
        var setNull = upsert(m, u -> u.setNull(column));
        var setFromRow = ValuesInsert.builder(InsertColumns.<Row, E>of(m.rootField()).addKey(m.id(), Row::id)
                .add(m.status(), row -> "NEW").add(column, row -> live), Long.class, List.of(new Row(2L)))
                .onConflict(m.id()).doUpdate(u -> u.setFromRow(column)).anyUniqueKey().build();
        if (embedded && !m.tabled()) {
            // The attribute the key references, which the key's own column holds but the provider joins to read
            var code = m.column("spot.target.code", Long.class);
            var byCode = upsert(m, u -> u.set(code, 20L));
            if (m.joined()) {
                refused(p, m, x -> x.insert(byCode), MqCode.MQ1002, "spot.target.code", "no foreign key column");
            } else {
                write(p, m, x -> x.insert(byCode));
                assertThat(m.rows(p, true)).containsExactly("1|NEW|20", "2|NEW|20", "3|NEW|21");
                m.seed(p);
            }
        }
        // By its id a to-one is refused for its reference alone
        if (m.tabled() || m.joined() || !embedded) {
            for (var upsert : List.of(set, setNull, setFromRow)) {
                refused(p, m, x -> x.insert(upsert), m.tabled() ? MqCode.MQ1805 : MqCode.MQ1804,
                        m.tabled() ? "@SecondaryTable" : m.root().getSimpleName() + "." + column.name());
            }
            assertThat(m.rows(p, embedded)).isEqualTo(m.seeded());
            return;
        }
        write(p, m, x -> x.insert(set));
        assertThat(m.rows(p, embedded)).containsExactly("1|NEW|20", "2|NEW|20", "3|NEW|21");
        write(p, m, x -> x.insert(setNull));
        assertThat(m.rows(p, embedded)).isEqualTo(m.seeded());
        write(p, m, x -> x.insert(setFromRow));
        assertThat(m.rows(p, embedded)).containsExactly("1|NEW|20", "2|NEW|20", "3|NEW|21");
    }

    @TckTest
    void ac_wrt_58_a_joined_target_by_a_formula_or_a_shared_key_is_refused_in_a_filter(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seedGhosts(p);
            var byFormula = ghosts("byFormula", Soft.class);
            refused(p, Ghosts.class, x -> x.update(ghostUpdate(f -> f.isNull(byFormula))), MqCode.MQ1004, "byFormula",
                    "always joins");

            var shared = TableField.root(SharedKey.class);
            var plain = ColumnField.of(Row.class, shared, "plain", Plain.class);
            refused(p, SharedKey.class, x -> x.delete(ModelDelete.builder(shared)
                    .primaryKey(PrimaryKey.of(ColumnField.of(Row.class, shared, "id", Long.class)))
                    .where(f -> f.isNull(plain)).build()), MqCode.MQ1004, "plain", "always joins");
        }
    }

    // ---- AC-WRT-58: @NotFound is joined LEFT, so its filters miss no null key

    @TckTest
    void ac_wrt_58_a_write_filter_on_a_not_found_to_one_by_its_entity_finds_null_and_missing_targets(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            var plain = List.of(ghosts("plain", Plain.class), ghosts("spot.plain", Plain.class));
            for (var column : plain) {
                seedGhosts(p);
                assertThat(writeGhosts(p, x -> x.update(ghostUpdate(f -> f.isNull(column))))).isEqualTo(2);
                assertThat(p.rows("select id, status from mq_jt_ghosts order by id"))
                        .containsExactly("1|NEW", "2|DONE", "3|DONE");
                assertThat(writeGhosts(p, x -> x.delete(ModelDelete.builder(GHOSTS).primaryKey(PrimaryKey.of(GHOST_ID))
                        .where(f -> f.isNull(column)).build()))).isEqualTo(2);
                assertThat(p.rows("select id from mq_jt_ghosts")).containsExactly("1");
            }
            seedGhosts(p);
            var soft = ghosts("soft", Soft.class);
            assertThat(writeGhosts(p, x -> x.update(ghostUpdate(f -> f.isNull(soft))))).isEqualTo(2);
            assertThat(p.rows("select id, status from mq_jt_ghosts order by id"))
                    .containsExactly("1|NEW", "2|DONE", "3|DONE");

            // Its assignments write the key
            var plainId = ghosts("plain", Long.class);
            seedGhosts(p);
            var set = ModelUpdate.builder(GHOSTS).primaryKey(PrimaryKey.of(GHOST_ID)).set(plainId, 10L);
            assertThat(writeGhosts(p, x -> x.update(set.whereKey(2L).build()))).isEqualTo(1);
            assertThat(p.rows("select id, plain_id from mq_jt_ghosts order by id"))
                    .containsExactly("1|10", "2|10", "3|99");
        }
    }

    // ---- AC-WRT-58: a joined target read inside a nested group

    /** The join is as inner in the {@code EXISTS}: {@code isNull} finds no line, and {@code not} finds each owner. */
    @TckTest
    void ac_wrt_58_a_joined_target_inside_an_exists_or_a_group_is_mq1004_too(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            p.jdbc("delete from mq_jt_line");
            p.jdbc("delete from mq_jt_owner");
            p.jdbc("insert into mq_jt_owner (id, status) values (1, 'NEW')");
            p.jdbc("insert into mq_jt_owner (id, status) values (2, 'NEW')");
            p.jdbc("insert into mq_jt_line (id, owner_id, soft_id) values (1, 1, 10)");
            p.jdbc("insert into mq_jt_line (id, owner_id, soft_id) values (2, 2, null)");

            var owner = TableField.root(Owner.class);
            var lines = TableField.join(owner, "lines", JoinType.INNER);
            var id = ColumnField.of(Row.class, owner, "id", Long.class);
            var status = ColumnField.of(Row.class, owner, "status", String.class);
            var lineSoft = ColumnField.of(Row.class, lines, "soft", Soft.class);
            var lineSoftId = ColumnField.of(Row.class, lines, "soft", Long.class);
            var lineKey = ColumnField.of(Row.class, lines, "softKey", Long.class);
            var ownSoft = ColumnField.of(Row.class, owner, "soft", Soft.class);

            for (UnaryOperator<Filters<Row>> filter : List.<UnaryOperator<Filters<Row>>>of(
                    f -> f.exists(lines, g -> g.isNull(lineSoft)),
                    f -> f.exists(lines, g -> g.isNotNull(lineSoft)),
                    f -> f.exists(lines, g -> g.isNull(lineSoftId)),
                    f -> f.exists(lines, g -> g.or(h -> h.isNull(lineSoft), h -> h.eq(lineKey, 10L))),
                    f -> f.not(g -> g.exists(lines, h -> h.isNull(lineSoft))),
                    f -> f.or(g -> g.isNull(ownSoft), g -> g.eq(id, 1L)),
                    f -> f.not(g -> g.isNull(ownSoft)),
                    f -> f.add((ctx, cb) -> cb.isNull(ownSoft.expression(ctx))))) {
                refusedOwners(p, x -> x.update(ModelUpdate.builder(owner).primaryKey(PrimaryKey.of(id))
                        .set(status, "DONE").where(filter).build()));
                refusedOwners(p, x -> x.delete(ModelDelete.builder(owner).primaryKey(PrimaryKey.of(id))
                        .where(filter).build()));
            }

            // The key's own column answers in the sub-query too
            assertThat(writeOwners(p, x -> x.update(ModelUpdate.builder(owner).primaryKey(PrimaryKey.of(id))
                    .set(status, "DONE").where(f -> f.exists(lines, g -> g.isNull(lineKey))).build()))).isEqualTo(1);
            assertThat(p.rows("select id, status from mq_jt_owner order by id")).containsExactly("1|NEW", "2|DONE");
        }
    }

    // ---- helpers

    private static final TableField<Ghosts, Ghosts> GHOSTS = TableField.root(Ghosts.class);
    private static final ColumnField<Row, Ghosts, Long> GHOST_ID = ghosts("id", Long.class);

    private static <C> ColumnField<Row, Ghosts, C> ghosts(String name, Class<C> type) {
        return ColumnField.of(Row.class, GHOSTS, name, type);
    }

    private static ModelUpdate<Ghosts, Row> ghostUpdate(UnaryOperator<Filters<Row>> filter) {
        return ModelUpdate.builder(GHOSTS).primaryKey(PrimaryKey.of(GHOST_ID)).set(ghosts("status", String.class),
                "DONE").where(filter).build();
    }

    private static InsertProbes open(TckDatabase db) {
        InsertProbes p = InsertProbes.withRoots(db, Soft.class, Filtered.class, Plain.class, SoftByCode.class,
                SoftByTable.class, FilteredByCode.class, FilteredByTable.class, Ghosts.class, SharedKey.class,
                Owner.class, Line.class);
        p.factory().inTransaction(session -> {
            var hidden = new Soft(11L, 21L);
            session.persist(new Soft(10L, 20L));
            session.persist(hidden);
            session.persist(new Filtered(10L, 20L, true));
            session.persist(new Filtered(11L, 21L, false));
            session.persist(new Plain(10L));
            session.flush();
            session.remove(hidden);
        });
        return p;
    }

    private static void seedGhosts(InsertProbes p) {
        p.jdbc("delete from mq_jt_ghosts");
        String into = "insert into mq_jt_ghosts (id, status, code, plain_id, spot_plain_id, soft_id) values ";
        p.jdbc(into + "(1, 'NEW', 20, 10, 10, 10)");
        p.jdbc(into + "(2, 'NEW', null, null, null, null)");
        p.jdbc(into + "(3, 'NEW', 21, 99, 99, 11)");
    }

    private static <E> ModelUpdate.Resumable<E, Long, Row> update(Mapping<E, ?> m, UnaryOperator<Filters<Row>> filter) {
        return ModelUpdate.builder(m.rootField()).primaryKey(m.key()).set(m.status(), "DONE").where(filter);
    }

    private static <E> ModelDelete.Resumable<E, Long, Row> delete(Mapping<E, ?> m, UnaryOperator<Filters<Row>> filter) {
        return ModelDelete.builder(m.rootField()).primaryKey(m.key()).where(filter);
    }

    /** An upsert of row 2, which exists. */
    private static <E> ModelInsert<E, Row> upsert(Mapping<E, ?> m,
            Function<ConflictUpdate<E, Row>, ConflictUpdate.Action<E, Row>> action) {
        return ValuesInsert.builder(InsertColumns.<Row, E>of(m.rootField()).addKey(m.id(), Row::id)
                .add(m.status(), row -> "NEW"), Long.class, List.of(new Row(2L)))
                .onConflict(m.id()).doUpdate(action).anyUniqueKey().build();
    }

    private static <E> long write(InsertProbes p, Mapping<E, ?> m, ToLongFunction<ModelQueryExecutor<E>> work) {
        return write(p, m.root(), work);
    }

    private static long writeGhosts(InsertProbes p, ToLongFunction<ModelQueryExecutor<Ghosts>> work) {
        return write(p, Ghosts.class, work);
    }

    private static long writeOwners(InsertProbes p, ToLongFunction<ModelQueryExecutor<Owner>> work) {
        return write(p, Owner.class, work);
    }

    private static <E> long write(InsertProbes p, Class<E> root, ToLongFunction<ModelQueryExecutor<E>> work) {
        p.forget();
        return p.factory().fromTransaction(session -> work.applyAsLong(
                ModelQueryExecutor.create(session, root, ModelQueryConfig.defaults())));
    }

    private static <E> void refused(InsertProbes p, Mapping<E, ?> m, ToLongFunction<ModelQueryExecutor<E>> work,
            MqCode code, String... parts) {
        refused(p, m.root(), work, code, parts);
    }

    private static void refusedOwners(InsertProbes p, ToLongFunction<ModelQueryExecutor<Owner>> work) {
        refused(p, Owner.class, work, MqCode.MQ1004, "soft", "always joins");
    }

    private static <E> void refused(InsertProbes p, Class<E> root, ToLongFunction<ModelQueryExecutor<E>> work,
            MqCode code, String... parts) {
        assertThatThrownBy(() -> write(p, root, work)).as("%s %s", root.getSimpleName(), List.of(parts))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.getMessage()).contains(parts);
                });
        assertThat(p.statements()).isEmpty();
    }

    record Row(Long id) {}

    @Entity
    @Table(name = "mq_jt_soft")
    @SoftDelete
    static class Soft {
        @Id Long id;

        @Column(unique = true, nullable = false)
        Long code;

        Soft() {}

        Soft(Long id, Long code) {
            this.id = id;
            this.code = code;
        }
    }

    @Entity
    @Table(name = "mq_jt_filtered")
    @SQLRestriction("active = true")
    static class Filtered {
        @Id Long id;

        @Column(unique = true, nullable = false)
        Long code;

        boolean active;

        Filtered() {}

        Filtered(Long id, Long code, boolean active) {
            this.id = id;
            this.code = code;
            this.active = active;
        }
    }

    @Entity
    @Table(name = "mq_jt_plain")
    static class Plain {
        @Id Long id;

        Plain() {}

        Plain(Long id) {
            this.id = id;
        }
    }

    @Embeddable
    static class SoftCodeSpot {
        @ManyToOne
        @JoinColumn(name = "spot_code", referencedColumnName = "code")
        Soft target;
    }

    @Entity
    @Table(name = "mq_jt_soft_code")
    static class SoftByCode {
        @Id Long id;
        String status;

        @ManyToOne
        @JoinColumn(name = "target_code", referencedColumnName = "code")
        Soft target;

        @Column(name = "target_code", insertable = false, updatable = false)
        Long targetKey;

        @Embedded SoftCodeSpot spot;

        @Column(name = "spot_code", insertable = false, updatable = false)
        Long spotKey;
    }

    @Embeddable
    static class SoftTableSpot {
        @ManyToOne
        @JoinTable(name = "mq_jt_soft_table_s", joinColumns = @JoinColumn(name = "root_id"),
                inverseJoinColumns = @JoinColumn(name = "spot_id"))
        Soft target;
    }

    @Entity
    @Table(name = "mq_jt_soft_table")
    static class SoftByTable {
        @Id Long id;
        String status;

        @ManyToOne
        @JoinTable(name = "mq_jt_soft_table_t", joinColumns = @JoinColumn(name = "root_id"),
                inverseJoinColumns = @JoinColumn(name = "target_id"))
        Soft target;

        @Embedded SoftTableSpot spot;
    }

    @Embeddable
    static class FilteredCodeSpot {
        @ManyToOne
        @JoinColumn(name = "spot_code", referencedColumnName = "code")
        Filtered target;
    }

    @Entity
    @Table(name = "mq_jt_flt_code")
    static class FilteredByCode {
        @Id Long id;
        String status;

        @ManyToOne
        @JoinColumn(name = "target_code", referencedColumnName = "code")
        Filtered target;

        @Column(name = "target_code", insertable = false, updatable = false)
        Long targetKey;

        @Embedded FilteredCodeSpot spot;

        @Column(name = "spot_code", insertable = false, updatable = false)
        Long spotKey;
    }

    @Embeddable
    static class FilteredTableSpot {
        @ManyToOne
        @JoinTable(name = "mq_jt_flt_table_s", joinColumns = @JoinColumn(name = "root_id"),
                inverseJoinColumns = @JoinColumn(name = "spot_id"))
        Filtered target;
    }

    @Entity
    @Table(name = "mq_jt_flt_table")
    static class FilteredByTable {
        @Id Long id;
        String status;

        @ManyToOne
        @JoinTable(name = "mq_jt_flt_table_t", joinColumns = @JoinColumn(name = "root_id"),
                inverseJoinColumns = @JoinColumn(name = "target_id"))
        Filtered target;

        @Embedded FilteredTableSpot spot;
    }

    @Embeddable
    static class GhostSpot {
        @ManyToOne
        @JoinColumn(name = "spot_plain_id")
        @NotFound(action = NotFoundAction.IGNORE)
        Plain plain;
    }

    @Entity
    @Table(name = "mq_jt_ghosts")
    static class Ghosts {
        @Id Long id;
        String status;
        Long code;

        @ManyToOne
        @JoinColumn(name = "plain_id")
        @NotFound(action = NotFoundAction.IGNORE)
        Plain plain;

        @Embedded GhostSpot spot;

        @ManyToOne
        @JoinColumn(name = "soft_id")
        @NotFound(action = NotFoundAction.IGNORE)
        Soft soft;

        @ManyToOne
        @JoinFormula(value = "code", referencedColumnName = "code")
        Soft byFormula;
    }

    @Entity
    @Table(name = "mq_jt_shared")
    static class SharedKey {
        @Id Long id;

        @OneToOne
        @PrimaryKeyJoinColumn
        Plain plain;
    }

    @Entity
    @Table(name = "mq_jt_owner")
    static class Owner {
        @Id Long id;
        String status;

        @ManyToOne
        @JoinColumn(name = "soft_id")
        Soft soft;

        @OneToMany(mappedBy = "owner")
        List<Line> lines;
    }

    @Entity
    @Table(name = "mq_jt_line")
    static class Line {
        @Id Long id;

        @ManyToOne
        @JoinColumn(name = "owner_id")
        Owner owner;

        @ManyToOne
        @JoinColumn(name = "soft_id")
        Soft soft;

        @Column(name = "soft_id", insertable = false, updatable = false)
        Long softKey;
    }
}
