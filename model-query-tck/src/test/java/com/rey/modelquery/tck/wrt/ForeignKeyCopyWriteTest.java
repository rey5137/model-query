package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.ExpressionField;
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
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.AssociationOverride;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.JoinType;
import java.io.Serializable;
import java.util.List;
import java.util.Objects;
import java.util.function.ToLongFunction;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.annotations.SoftDelete;

/**
 * Bulk-write checks on foreign keys in {@code JOINED} supertypes, inside whole embeddables, inside {@code @EmbeddedId}
 * and {@code @IdClass} identifiers, and on unresolved write paths (spec api/10 R-COL-29, api/14 R-WRT-14, R-WRT-27,
 * R-WRT-34, vendor/40 R-VND-13, D-423).
 */
class ForeignKeyCopyWriteTest {

    record Row(Long id) {}

    private static <E, T> ColumnField<Row, E, T> col(Class<E> entity, String name, Class<T> type) {
        return ColumnField.of(Row.class, TableField.root(entity), name, type);
    }

    // ---- AC-WRT-58 part 3a: JOINED parent to-one

    @TckTest
    void ac_wrt_58_a_joined_parent_to_one_is_copied_from_a_source_and_refused_in_write_filters(TckDatabase db) {
        try (InsertProbes p = openJoined(db)) {
            var support = new HibernateProviderSupport();
            assertThat(support.foreignKeyColumn(p.factory(), JoinedBase.class, "baseParty"))
                    .isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);
            assertThat(support.foreignKeyColumn(p.factory(), JoinedBase.class, "place.party"))
                    .isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);
            assertThat(support.foreignKeyColumn(p.factory(), JoinedSub.class, "baseParty"))
                    .isEqualTo(ForeignKeyColumn.PARENT_COLUMN);
            assertThat(support.foreignKeyColumn(p.factory(), JoinedSub.class, "baseParty.id"))
                    .isEqualTo(ForeignKeyColumn.PARENT_COLUMN);
            assertThat(support.foreignKeyColumn(p.factory(), JoinedSub.class, "place.party"))
                    .isEqualTo(ForeignKeyColumn.PARENT_COLUMN);
            assertThat(support.foreignKeyColumn(p.factory(), JoinedSub.class, "place.party.id"))
                    .isEqualTo(ForeignKeyColumn.PARENT_COLUMN);
            assertThat(support.foreignKeyColumn(p.factory(), JoinedSub.class, "ownParty"))
                    .isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);
            assertThat(support.foreignKeyColumn(p.factory(), JoinedSub.class, "baseSoft"))
                    .isEqualTo(ForeignKeyColumn.TARGET_JOINED);

            seedJoined(p);

            // A plain to-one of a JOINED parent, at its root or in an embeddable, copies every row, a null key too
            for (String source : List.of("baseParty", "place.party", "ownParty")) {
                p.jdbc("delete from mq_fkc_target");
                assertThat(write(p, CopyTarget.class, x -> x.insert(
                        copy(CopyTarget.class, "spot.payer", JoinedSub.class, source, Party.class))))
                        .as(source).isEqualTo(2);
                assertThat(p.rows("select id, payer_id from mq_fkc_target order by id")).as(source)
                        .containsExactly("10|1", "11|null");
            }

            // One to a @SoftDelete target is still refused, by the column it is copied to
            refused(p, CopyTarget.class, x -> x.insert(
                    copy(CopyTarget.class, "soft", JoinedSub.class, "baseSoft", SoftTarget.class)), MqCode.MQ1801,
                    "an insert writes the to-one CopyTarget.soft");

            // Write filter on a JOINED parent to-one is still MQ1004 (PARENT_COLUMN != LOCAL_COLUMN)
            var subId = col(JoinedSub.class, "id", Long.class);
            var subBaseParty = col(JoinedSub.class, "baseParty", Long.class);
            var filterUpdate = ModelUpdate.builder(TableField.root(JoinedSub.class))
                    .primaryKey(PrimaryKey.of(subId))
                    .set(col(JoinedSub.class, "tag", String.class), "X")
                    .where(f -> f.isNull(subBaseParty)).build();
            refused(p, JoinedSub.class, x -> x.update(filterUpdate), MqCode.MQ1004,
                    "the provider reports that it is not");

            // Bulk insert into a JOINED subtype is refused as unsupported (MQ1805)
            var intoSub = ModelInsert.select(
                    InsertColumns.<Row, JoinedSub>of(TableField.root(JoinedSub.class))
                            .addKey(subId, Row::id)
                            .add(col(JoinedSub.class, "baseParty", Party.class), r -> null),
                    TableField.root(CopyTarget.class))
                    .map(subId, col(CopyTarget.class, "id", Long.class))
                    .map(col(JoinedSub.class, "baseParty", Party.class), col(CopyTarget.class, "buyer", Party.class))
                    .all().build();
            refused(p, JoinedSub.class, x -> x.insert(intoSub), MqCode.MQ1805, "JOINED inheritance");
        }
    }

    // ---- AC-WRT-58 part 3b: whole embeddable map

    @TckTest
    void ac_wrt_58_a_whole_embeddable_map_checks_every_nested_to_one(TckDatabase db) {
        try (InsertProbes p = openEmbeddable(db)) {
            seedEmbeddable(p);

            // Different mapping at depth 1 (Spot.payer overridden to referencedColumnName=code): MQ1801
            var targetSpot = col(CopyTarget.class, "spot", Spot.class);
            var badDepth1 = ModelInsert.select(
                    InsertColumns.<Row, CopyTarget>of(TableField.root(CopyTarget.class))
                            .addKey(col(CopyTarget.class, "id", Long.class), Row::id)
                            .add(targetSpot, r -> null),
                    TableField.root(OverriddenSource.class))
                    .map(col(CopyTarget.class, "id", Long.class), col(OverriddenSource.class, "nextId", Long.class))
                    .map(targetSpot, col(OverriddenSource.class, "spot", Spot.class))
                    .all().build();
            refused(p, CopyTarget.class, x -> x.insert(badDepth1), MqCode.MQ1801,
                    "CopyTarget.spot.payer", "OverriddenSource.spot.payer");

            // Different mapping at depth 2 (OuterSpot.inner.member overridden to code): MQ1801
            var targetOuter = col(CopyTarget.class, "outer", OuterSpot.class);
            var badDepth2 = ModelInsert.select(
                    InsertColumns.<Row, CopyTarget>of(TableField.root(CopyTarget.class))
                            .addKey(col(CopyTarget.class, "id", Long.class), Row::id)
                            .add(targetOuter, r -> null),
                    TableField.root(OverriddenSource.class))
                    .map(col(CopyTarget.class, "id", Long.class), col(OverriddenSource.class, "nextId", Long.class))
                    .map(targetOuter, col(OverriddenSource.class, "outer", OuterSpot.class))
                    .all().build();
            refused(p, CopyTarget.class, x -> x.insert(badDepth2), MqCode.MQ1801,
                    "CopyTarget.outer.inner.member", "OverriddenSource.outer.inner.member");

            // Same path of the same entity is proven by itself even with @AssociationOverride
            var ovSpot = col(OverriddenSource.class, "spot", Spot.class);
            var selfCopy = ModelInsert.select(
                    InsertColumns.<Row, OverriddenSource>of(TableField.root(OverriddenSource.class))
                            .addKey(col(OverriddenSource.class, "id", Long.class), Row::id)
                            .add(ovSpot, r -> null),
                    TableField.root(OverriddenSource.class))
                    .map(col(OverriddenSource.class, "id", Long.class),
                            col(OverriddenSource.class, "nextId", Long.class))
                    .map(ovSpot, ovSpot)
                    .where(f -> f.lt(col(OverriddenSource.class, "id", Long.class), 10L))
                    .build();
            assertThat(write(p, OverriddenSource.class, x -> x.insert(selfCopy))).isEqualTo(2);
            assertThat(p.rows("select id, ov_payer_code, agent_code from mq_fkc_ov_src where id >= 10 order by id"))
                    .containsExactly("10|2|2", "11|null|null");

            // Matching embeddable across two entities copies every row (both id and code columns right)
            p.jdbc("delete from mq_fkc_target");
            var goodCopy = ModelInsert.select(
                    InsertColumns.<Row, CopyTarget>of(TableField.root(CopyTarget.class))
                            .addKey(col(CopyTarget.class, "id", Long.class), Row::id)
                            .add(targetSpot, r -> null)
                            .add(targetOuter, r -> null),
                    TableField.root(PlainSource.class))
                    .map(col(CopyTarget.class, "id", Long.class), col(PlainSource.class, "nextId", Long.class))
                    .map(targetSpot, col(PlainSource.class, "spot", Spot.class))
                    .map(targetOuter, col(PlainSource.class, "outer", OuterSpot.class))
                    .all().build();
            assertThat(write(p, CopyTarget.class, x -> x.insert(goodCopy))).isEqualTo(2);
            assertThat(p.rows("select id, payer_id, agent_code, member_id, deputy_code from mq_fkc_target order by id"))
                    .containsExactly("10|1|2|1|2", "11|null|null|null|null");
        }
    }

    /**
     * An override on one side alone, of a to-one that references an attribute other than the id: the provider answers
     * alike for both, so only the annotation tells that the foreign keys differ.
     */
    @TckTest
    void ac_wrt_58_an_override_on_either_side_of_a_whole_embeddable_map_is_refused(TckDatabase db) {
        try (InsertProbes p = openEmbeddable(db)) {
            seedEmbeddable(p);

            // On the entity class
            refusedCopy(p, CopyTarget.class, "spot", MovedSource.class, "spot", Spot.class, "agent");
            refusedCopy(p, MovedSource.class, "spot", PlainSource.class, "spot", Spot.class, "agent");
            // In the outer embeddable of a nested one
            refusedCopy(p, CopyTarget.class, "outer.inner", MovedSource.class, "moved.inner", InnerSpot.class,
                    "deputy");
            refusedCopy(p, MovedSource.class, "moved.inner", PlainSource.class, "outer.inner", InnerSpot.class,
                    "deputy");
            // On the embedded attribute, of the inserted entity
            refusedCopy(p, OverriddenSource.class, "outer", PlainSource.class, "outer", OuterSpot.class,
                    "inner.member");

            // The same nested embeddable with no override is copied
            p.jdbc("delete from mq_fkc_target");
            assertThat(write(p, CopyTarget.class, x -> x.insert(
                    copy(CopyTarget.class, "outer.inner", PlainSource.class, "outer.inner", InnerSpot.class))))
                    .isEqualTo(2);
            assertThat(p.rows("select id, member_id, deputy_code from mq_fkc_target order by id"))
                    .containsExactly("10|1|2", "11|null|null");
        }
    }

    private static <E> void refusedCopy(InsertProbes p, Class<E> target, String to, Class<?> source, String from,
            Class<?> type, String toOne) {
        var insert = copy(target, to, source, from, type);
        refused(p, target, x -> x.insert(insert), MqCode.MQ1801, "foreign keys of " + target.getSimpleName() + "."
                + to + "." + toOne + " and " + source.getSimpleName() + "." + from + "." + toOne);
    }

    /** An insert into {@code target} of every row of {@code source} by its {@code nextId}, copying one column. */
    private static <E, S, T> ModelInsert<E, Row> copy(Class<E> target, String to, Class<S> source, String from,
            Class<T> type) {
        var id = col(target, "id", Long.class);
        var written = col(target, to, type);
        return ModelInsert.select(InsertColumns.<Row, E>of(TableField.root(target)).addKey(id, Row::id)
                .add(written, r -> null), TableField.root(source))
                .map(id, col(source, "nextId", Long.class)).map(written, col(source, from, type)).all().build();
    }

    @TckTest
    void ac_wrt_67_an_unanswered_source_still_copies_the_reference_and_the_whole_embeddable(TckDatabase db) {
        try (InsertProbes p = openEmbeddable(db)) {
            seedEmbeddable(p);
            NoTablesProviderSupport.serving(p.factory(), PartialWriteTest.OuterOnly.class, () -> {
                var one = copy(CopyTarget.class, "spot.payer", PlainSource.class, "spot.payer", Party.class);
                assertThat(write(p, CopyTarget.class, x -> x.insert(one))).isEqualTo(2);
                assertThat(p.rows("select id,payer_id from mq_fkc_target order by id"))
                        .containsExactly("10|1", "11|null");

                p.jdbc("delete from mq_fkc_target");
                var whole = copy(CopyTarget.class, "spot", PlainSource.class, "spot", Spot.class);
                assertThat(write(p, CopyTarget.class, x -> x.insert(whole))).isEqualTo(2);
                assertThat(p.rows("select id,payer_id,agent_code from mq_fkc_target order by id"))
                        .containsExactly("10|1|2", "11|null|null");
            });
        }
    }

    /** The provider reads an embeddable's columns with no join, so a hidden or missing target drops no row. */
    @TckTest
    void ac_wrt_58_a_whole_embeddable_map_copies_the_rows_of_targets_the_provider_joins(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Party.class, SoftTarget.class, FilteredTarget.class,
                SpecialEmbedSource.class, SpecialEmbedTarget.class)) {
            for (String table : List.of("sp_tgt", "sp_src", "soft", "filtered", "party")) {
                p.jdbc("delete from mq_fkc_" + table);
            }
            p.factory().inTransaction(s -> {
                s.persist(new Party(1L, 2L));
                s.persist(new SoftTarget(1L, "live"));
                var gone = new SoftTarget(2L, "gone");
                s.persist(gone);
                s.persist(new FilteredTarget(1L, true));
                s.persist(new FilteredTarget(2L, false));
                s.flush();
                s.remove(gone);
            });
            // A live target, none, and one that is missing (99), soft-deleted or filtered out
            String into = "insert into mq_fkc_sp_src (id, next_id, ghost_id, soft_id, flt_id) values ";
            p.jdbc(into + "(1, 10, 1, 1, 1)");
            p.jdbc(into + "(2, 11, null, null, null)");
            p.jdbc(into + "(3, 12, 99, 2, 2)");

            copiesEveryRow(p, "notFoundSpot", NotFoundSpot.class, "ghost_id", "12|99");
            copiesEveryRow(p, "softSpot", SoftSpot.class, "soft_id", "12|2");
            copiesEveryRow(p, "filteredSpot", FilteredSpot.class, "flt_id", "12|2");
        }
    }

    private static void copiesEveryRow(InsertProbes p, String embedded, Class<?> type, String column, String last) {
        p.jdbc("delete from mq_fkc_sp_tgt");
        var insert = copy(SpecialEmbedTarget.class, embedded, SpecialEmbedSource.class, embedded, type);
        assertThat(write(p, SpecialEmbedTarget.class, x -> x.insert(insert))).as(embedded).isEqualTo(3);
        assertThat(p.rows("select id, " + column + " from mq_fkc_sp_tgt order by id")).as(embedded)
                .containsExactly("10|1", "11|null", last);
    }

    // ---- AC-WRT-58 part 3c: @EmbeddedId and @IdClass to-ones

    @TckTest
    void ac_wrt_58_embedded_id_and_id_class_to_ones_are_resolved_by_provider(TckDatabase db) {
        try (InsertProbes p = openIdToOnes(db)) {
            var support = new HibernateProviderSupport();
            assertThat(support.foreignKeyColumn(p.factory(), EmbIdEntity.class, "id.party"))
                    .isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);
            assertThat(support.foreignKeyColumn(p.factory(), EmbIdEntity.class, "id.party.id"))
                    .isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);
            assertThat(support.foreignKeyColumn(p.factory(), EmbIdEntity.class, "id.party.code"))
                    .isEqualTo(ForeignKeyColumn.JOINS);
            assertThat(support.foreignKeyColumn(p.factory(), EmbIdEntity.class, "id.seq"))
                    .isEqualTo(ForeignKeyColumn.UNKNOWN);
            assertThat(support.foreignKeyColumn(p.factory(), EmbIdEntity.class, "id"))
                    .isEqualTo(ForeignKeyColumn.UNKNOWN);

            assertThat(support.foreignKeyColumn(p.factory(), EmbCodeEntity.class, "id.party"))
                    .isEqualTo(ForeignKeyColumn.JOINS);
            assertThat(support.foreignKeyColumn(p.factory(), EmbCodeEntity.class, "id.party.id"))
                    .isEqualTo(ForeignKeyColumn.JOINS);
            assertThat(support.foreignKeyColumn(p.factory(), EmbCodeEntity.class, "id.party.code"))
                    .isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);

            assertThat(support.foreignKeyColumn(p.factory(), IdClassEntity.class, "party"))
                    .isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);
            assertThat(support.foreignKeyColumn(p.factory(), IdClassEntity.class, "party.id"))
                    .isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);
            assertThat(support.foreignKeyColumn(p.factory(), IdClassEntity.class, "party.code"))
                    .isEqualTo(ForeignKeyColumn.JOINS);
            assertThat(support.foreignKeyColumn(p.factory(), IdClassEntity.class, "seq"))
                    .isEqualTo(ForeignKeyColumn.UNKNOWN);

            assertThat(support.foreignKeyColumn(p.factory(), IdClassCodeEntity.class, "party"))
                    .isEqualTo(ForeignKeyColumn.JOINS);
            assertThat(support.foreignKeyColumn(p.factory(), IdClassCodeEntity.class, "party.id"))
                    .isEqualTo(ForeignKeyColumn.JOINS);
            assertThat(support.foreignKeyColumn(p.factory(), IdClassCodeEntity.class, "party.code"))
                    .isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);

            seedIdToOnes(p);

            // Copy from @EmbeddedId to-one (PK) into CopyTarget.spot.payer works; from code-referenced is MQ1801
            p.jdbc("delete from mq_fkc_target");
            assertThat(write(p, CopyTarget.class, x -> x.insert(
                    copy(CopyTarget.class, "spot.payer", EmbIdEntity.class, "id.party", Party.class)))).isEqualTo(1);
            assertThat(p.rows("select id, payer_id from mq_fkc_target")).containsExactly("10|1");
            refused(p, CopyTarget.class, x -> x.insert(
                    copy(CopyTarget.class, "spot.payer", EmbCodeEntity.class, "id.party", Party.class)),
                    MqCode.MQ1801, "CopyTarget.spot.payer", "EmbCodeEntity.id.party");

            // Copy from EmbCodeEntity.id.party (code=2) into EmbIdEntity.id.party (id=1): MQ1801
            var badEmbToEmb = ModelInsert.select(
                    InsertColumns.<Row, EmbIdEntity>of(TableField.root(EmbIdEntity.class))
                            .addKey(col(EmbIdEntity.class, "id.party", Party.class), r -> null)
                            .addKey(col(EmbIdEntity.class, "id.seq", Long.class), Row::id),
                    TableField.root(EmbCodeEntity.class))
                    .map(col(EmbIdEntity.class, "id.party", Party.class),
                            col(EmbCodeEntity.class, "id.party", Party.class))
                    .map(col(EmbIdEntity.class, "id.seq", Long.class),
                            col(EmbCodeEntity.class, "nextId", Long.class))
                    .all().build();
            refused(p, EmbIdEntity.class, x -> x.insert(badEmbToEmb), MqCode.MQ1801,
                    "EmbIdEntity.id.party", "EmbCodeEntity.id.party");

            // Whole @EmbeddedId map between EmbIdEntity and EmbCodeEntity: MQ1801
            var badWholeEmb = ModelInsert.select(
                    InsertColumns.<Row, EmbIdEntity>of(TableField.root(EmbIdEntity.class))
                            .addKey(col(EmbIdEntity.class, "id", EmbKey.class), r -> null),
                    TableField.root(EmbCodeEntity.class))
                    .map(col(EmbIdEntity.class, "id", EmbKey.class), col(EmbCodeEntity.class, "id", EmbKey.class))
                    .all().build();
            refused(p, EmbIdEntity.class, x -> x.insert(badWholeEmb), MqCode.MQ1801,
                    "EmbIdEntity.id.party", "EmbCodeEntity.id.party");

            // Written by an id its foreign key does not hold, such a part is refused as any to-one is
            var codeId = col(EmbCodeEntity.class, "id.party", Long.class);
            var byId = ModelInsert.select(InsertColumns.<Row, EmbCodeEntity>of(TableField.root(EmbCodeEntity.class))
                    .addKey(codeId, r -> null).addKey(col(EmbCodeEntity.class, "id.seq", Long.class), Row::id),
                    TableField.root(IdClassEntity.class))
                    .map(codeId, col(IdClassEntity.class, "party", Long.class))
                    .map(col(EmbCodeEntity.class, "id.seq", Long.class), col(IdClassEntity.class, "nextId", Long.class))
                    .all().build();
            refused(p, EmbCodeEntity.class, x -> x.insert(byId), MqCode.MQ1801,
                    "an insert writes the to-one EmbCodeEntity.id.party");

            // Copy from @IdClass to-one (PK) works; from code-referenced is MQ1801
            p.jdbc("delete from mq_fkc_target");
            assertThat(write(p, CopyTarget.class, x -> x.insert(
                    copy(CopyTarget.class, "spot.payer", IdClassEntity.class, "party", Party.class)))).isEqualTo(1);
            assertThat(p.rows("select id, payer_id from mq_fkc_target")).containsExactly("10|1");

            refused(p, CopyTarget.class, x -> x.insert(
                    copy(CopyTarget.class, "spot.payer", IdClassCodeEntity.class, "party", Party.class)),
                    MqCode.MQ1801, "CopyTarget.spot.payer", "IdClassCodeEntity.party");

            // Filter on @IdClass to-one (LOCAL_COLUMN) now runs and renders NO join; code-referenced stays MQ1004
            var idParty = col(IdClassEntity.class, "party", Long.class);
            var idSeq = col(IdClassEntity.class, "seq", Long.class);
            var idUpdate = ModelUpdate.builder(TableField.root(IdClassEntity.class))
                    .primaryKey(PrimaryKey.composite(idParty, idSeq))
                    .set(col(IdClassEntity.class, "label", String.class), "UPDATED")
                    .where(f -> f.eq(idParty, 1L)).build();
            assertThat(write(p, IdClassEntity.class, x -> x.update(idUpdate))).isEqualTo(1);
            assertThat(p.statements()).hasSize(1)
                    .allSatisfy(sql -> assertThat(sql.toLowerCase()).doesNotContain("join"));
            assertThat(p.rows("select label from mq_fkc_idclass")).containsExactly("UPDATED");

            // The same for a to-one inside an @EmbeddedId, which a filter reads by its entity
            var embParty = col(EmbIdEntity.class, "id.party", Party.class);
            var embUpdate = ModelUpdate.builder(TableField.root(EmbIdEntity.class))
                    .primaryKey(PrimaryKey.composite(embParty, col(EmbIdEntity.class, "id.seq", Long.class)))
                    .set(col(EmbIdEntity.class, "label", String.class), "UPDATED")
                    .where(f -> f.eq(embParty, new Party(1L, 2L))).build();
            assertThat(write(p, EmbIdEntity.class, x -> x.update(embUpdate))).isEqualTo(1);
            assertThat(p.statements()).hasSize(1)
                    .allSatisfy(sql -> assertThat(sql.toLowerCase()).doesNotContain("join"));
            assertThat(p.rows("select label from mq_fkc_emb_id")).containsExactly("UPDATED");

            var codeParty = col(IdClassCodeEntity.class, "party", Long.class);
            var codeSeq = col(IdClassCodeEntity.class, "seq", Long.class);
            var codeUpdate = ModelUpdate.builder(TableField.root(IdClassCodeEntity.class))
                    .primaryKey(PrimaryKey.composite(codeParty, codeSeq))
                    .set(col(IdClassCodeEntity.class, "label", String.class), "NOPE")
                    .where(f -> f.eq(codeParty, 1L)).build();
            refused(p, IdClassCodeEntity.class, x -> x.update(codeUpdate), MqCode.MQ1004,
                    "the provider reports that it is not");
        }
    }

    /**
     * A to-one by its target's {@code @EmbeddedId} takes that id's columns as they are, so each to-one in the id is
     * checked as in a whole embeddable. The one id that both sides name is proven by itself, overridden or not.
     */
    @TckTest
    void ac_wrt_58_an_embedded_id_mapped_to_a_to_one_by_that_id_checks_the_to_ones_in_it(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Party.class, SoftTarget.class, CopyTarget.class,
                EmbIdEntity.class, EmbCodeEntity.class, IdClassEntity.class, IdClassCodeEntity.class,
                KeyReference.class)) {
            p.jdbc("delete from mq_fkc_key_ref");
            seedIdToOnes(p);
            // Party 2 has the key that party 1's code would be taken for, so no constraint stops a wrong copy
            p.factory().inTransaction(s -> s.persist(
                    new EmbIdEntity(new EmbKey(s.getReference(Party.class, 2L), 1L), 11L, "B")));

            for (String toOne : List.of("ref", "spot.ref")) {
                String column = toOne.equals("ref") ? "ref" : "spot_ref";
                refused(p, KeyReference.class, x -> x.insert(
                        copy(KeyReference.class, toOne, EmbCodeEntity.class, "id", EmbKey.class)), MqCode.MQ1801,
                        "foreign keys of EmbIdEntity.id.party and EmbCodeEntity.id.party");
                assertThat(write(p, KeyReference.class, x -> x.insert(
                        copy(KeyReference.class, toOne, EmbIdEntity.class, "id", EmbKey.class)))).isEqualTo(2);
                assertThat(p.rows("select id, " + column + "_party, " + column
                        + "_seq from mq_fkc_key_ref order by id"))
                        .containsExactly("10|1|1", "11|2|1");
                p.jdbc("delete from mq_fkc_key_ref");
            }
            refused(p, KeyReference.class, x -> x.insert(
                    copy(KeyReference.class, "coded", EmbIdEntity.class, "id", EmbKey.class)), MqCode.MQ1801,
                    "foreign keys of EmbCodeEntity.id.party and EmbIdEntity.id.party");
            assertThat(write(p, KeyReference.class, x -> x.insert(
                    copy(KeyReference.class, "coded", EmbCodeEntity.class, "id", EmbKey.class)))).isEqualTo(1);
            assertThat(p.rows("select id, coded_party, coded_seq from mq_fkc_key_ref")).containsExactly("10|2|1");

            // The other way round, from the to-one by its target's id and from that id past its join
            var target = col(EmbIdEntity.class, "id", EmbKey.class);
            var coded = TableField.join(TableField.root(KeyReference.class), "coded", JoinType.INNER);
            for (var source : List.of(ColumnField.of(Row.class, coded, "id", EmbKey.class),
                    col(KeyReference.class, "coded", EmbKey.class))) {
                refused(p, EmbIdEntity.class, x -> x.insert(ModelInsert.select(
                        InsertColumns.<Row, EmbIdEntity>of(TableField.root(EmbIdEntity.class))
                                .addKey(target, r -> null), TableField.root(KeyReference.class))
                        .map(target, source).all().build()), MqCode.MQ1801,
                        "foreign keys of EmbIdEntity.id.party and EmbCodeEntity.id.party");
            }
            assertThat(p.rows("select party_id from mq_fkc_emb_id order by party_id")).containsExactly("1", "2");
        }
    }

    /** Reading a to-one yields no {@code @EmbeddedId}; the id is read past a join of the to-one, and copied whole. */
    @TckTest
    void ac_wrt_58_a_to_one_is_mapped_to_an_embedded_id_by_its_target_s_id_past_a_join(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Party.class, SoftTarget.class, CopyTarget.class,
                EmbIdEntity.class, EmbCodeEntity.class, EmbIdCopy.class, IdClassEntity.class, IdClassCodeEntity.class,
                KeyReference.class)) {
            p.jdbc("delete from mq_fkc_key_ref");
            p.jdbc("delete from mq_fkc_emb_copy");
            seedIdToOnes(p);
            p.factory().inTransaction(s -> s.persist(
                    new EmbIdEntity(new EmbKey(s.getReference(Party.class, 2L), 1L), 11L, "B")));
            p.jdbc("insert into mq_fkc_key_ref (id, ref_party, ref_seq) values (10, 1, 1)");
            p.jdbc("insert into mq_fkc_key_ref (id, ref_party, ref_seq) values (11, 2, 1)");

            var written = col(EmbIdCopy.class, "id", EmbKey.class);
            var columns = InsertColumns.<Row, EmbIdCopy>of(TableField.root(EmbIdCopy.class))
                    .addKey(written, r -> null);
            var root = TableField.root(KeyReference.class);
            refused(p, EmbIdCopy.class, x -> x.insert(ModelInsert.select(columns, root)
                    .map(written, col(KeyReference.class, "ref", EmbKey.class)).all().build()), MqCode.MQ1001,
                    "KeyReference.ref");
            var past = ColumnField.of(Row.class, TableField.join(root, "ref", JoinType.INNER), "id", EmbKey.class);
            assertThat(write(p, EmbIdCopy.class, x -> x.insert(ModelInsert.select(columns, root)
                    .map(written, past).all().build()))).isEqualTo(2);
            assertThat(p.rows("select party_id, seq from mq_fkc_emb_copy order by party_id"))
                    .containsExactly("1|1", "2|1");
        }
    }

    // ---- AC-WRT-58 part 3d: unresolved write path is MQ1002 on every write

    @TckTest
    void ac_wrt_58_an_unresolved_write_path_is_mq1002_on_every_write_before_any_statement(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Party.class, SubBase.class, SubChild.class)) {
            p.jdbc("delete from mq_fkc_ub_w");
            p.jdbc("delete from mq_fkc_ub");
            p.jdbc("delete from mq_fkc_party");
            p.jdbc("insert into mq_fkc_party (id, code, alt) values (1, 2, 2)");
            p.jdbc("insert into mq_fkc_party (id, code, alt) values (2, 1, 1)");
            p.factory().inTransaction(s -> {
                var u = new SubChild();
                u.id = 1L;
                u.own = 1L;
                u.status = "NEW";
                var w = new SubWant();
                w.w = s.getReference(Party.class, 2L);
                u.wants = List.of(w);
                s.persist(u);
            });

            var root = TableField.root(SubBase.class);
            var id = col(SubBase.class, "id", Long.class);
            var baseCols = InsertColumns.<Row, SubBase>of(root).addKey(id, Row::id);

            for (ColumnField<Row, SubBase, ?> bad : List.<ColumnField<Row, SubBase, ?>>of(
                    col(SubBase.class, "wants.w", Long.class),
                    col(SubBase.class, "wants.w", Party.class),
                    col(SubBase.class, "noSuch", Long.class),
                    col(SubBase.class, "status.nope", String.class))) {
                checkUnresolved(p, root, id, baseCols, bad);
            }
            assertThat(p.rows("select id, w_t, status from mq_fkc_ub")).containsExactly("1|1|NEW");
        }
    }

    /**
     * The metamodel reports an embeddable typed by a type variable as the variable's bound, so it cannot tell which
     * attributes it has: an insert writes them, as the provider resolves the path itself, and a conflict update those
     * that the embeddable the class declarations name has ({@link TypeVariableWriteTest}).
     */
    @TckTest
    void ac_wrt_58_a_column_of_an_embeddable_typed_by_a_type_variable_is_written(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, FreePlaced.class, BoundPlaced.class)) {
            typeVariable(p, FreePlaced.class, "mq_fkc_free", "x");
            typeVariable(p, BoundPlaced.class, "mq_fkc_bound", "z");
        }
    }

    private static <E> void typeVariable(InsertProbes p, Class<E> entity, String table, String attribute) {
        p.jdbc("delete from " + table);
        var root = TableField.root(entity);
        var id = col(entity, "id", Long.class);
        var written = col(entity, "place." + attribute, Long.class);
        var ids = InsertColumns.<Row, E>of(root).addKey(id, Row::id);
        String rows = "select id, " + attribute + " from " + table + " order by id";

        write(p, entity, x -> x.insert(ValuesInsert.builder(ids.add(written, r -> 5L), Long.class,
                List.of(new Row(1L))).build()));
        write(p, entity, x -> x.insert(ValuesInsert.builder(ids, Long.class, List.of(new Row(2L)))
                .set(written, 6L).build()));
        assertThat(p.rows(rows)).containsExactly("1|5", "2|6");
        write(p, entity, x -> x.insert(ValuesInsert.builder(ids.add(written, r -> 7L), Long.class,
                List.of(new Row(1L))).onConflict(id).doUpdate(u -> u.setFromRow(written)).anyUniqueKey().build()));
        write(p, entity, x -> x.insert(ValuesInsert.builder(ids, Long.class, List.of(new Row(2L)))
                .onConflict(id).doUpdate(u -> u.set(written, 8L)).anyUniqueKey().build()));
        assertThat(p.rows(rows)).containsExactly("1|7", "2|8");

        // The owner is known there, so the path is refused
        for (String unknown : List.of("noSuch", "noSuch.x")) {
            var bad = col(entity, unknown, Long.class);
            refused(p, entity, x -> x.insert(ValuesInsert.builder(ids.add(bad, r -> 5L), Long.class,
                    List.of(new Row(3L))).build()), MqCode.MQ1002, unknown);
        }
        // Below the variable the provider refuses it, before any statement
        var bad = col(entity, "place.noSuch", Long.class);
        assertThatThrownBy(() -> write(p, entity, x -> x.insert(ValuesInsert.builder(ids.add(bad, r -> 5L),
                Long.class, List.of(new Row(3L))).build()))).hasMessageContaining("noSuch");
        assertThat(p.statements()).isEmpty();
        // A conflict update would write the root's own column where one had the name
        refused(p, entity, x -> x.insert(ValuesInsert.builder(ids, Long.class, List.of(new Row(1L))).onConflict(id)
                .doUpdate(u -> u.set(bad, 5L)).anyUniqueKey().build()), MqCode.MQ1002, "place.noSuch");
        assertThat(p.rows(rows)).containsExactly("1|7", "2|8");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <C> void checkUnresolved(InsertProbes p, TableField<SubBase, SubBase> root,
            ColumnField<Row, SubBase, Long> id, InsertColumns<Row, SubBase> baseCols,
            ColumnField<Row, SubBase, C> bad) {
        Object value = bad.attributeType() == Long.class ? 1L : bad.attributeType() == String.class ? "x"
                : new Party(1L, 2L);
        InsertColumns<Row, SubBase> withBad = baseCols.add(bad, r -> null);
        for (boolean entities : List.of(false, true)) {
            var upd = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id)).setNull(bad).whereKey(1L);
            var built = entities ? upd.throughEntities().build() : upd.build();
            refused(p, SubBase.class, x -> x.update(built), MqCode.MQ1002, bad.name());
        }
        refused(p, SubBase.class, x -> x.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                .setExpression(bad, (s, cb) -> s).whereKey(1L).build()), MqCode.MQ1002, bad.name());
        refused(p, SubBase.class, x -> x.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                .set(col(SubBase.class, "status", String.class), "X").where(f -> f.isNull(bad)).build()),
                MqCode.MQ1002, bad.name());
        refused(p, SubBase.class, x -> x.delete(ModelDelete.builder(root).primaryKey(PrimaryKey.of(id))
                .where(f -> f.isNull(bad)).build()), MqCode.MQ1002, bad.name());
        refused(p, SubBase.class, x -> x.insert(ValuesInsert.builder(withBad, Long.class, List.of(new Row(2L)))
                .build()), MqCode.MQ1002, bad.name());
        refused(p, SubBase.class, x -> x.insert(ValuesInsert.builder(baseCols, Long.class, List.of(new Row(2L)))
                .set((ColumnField) bad, value).build()), MqCode.MQ1002, bad.name());
        refused(p, SubBase.class, x -> x.insert(ValuesInsert.builder(baseCols, Long.class, List.of(new Row(2L)))
                .setExpression((ColumnField) bad, (ExpressionField) Expr.constant(1L)).build()), MqCode.MQ1002,
                bad.name());
        refused(p, SubBase.class, x -> x.insert(ValuesInsert.builder(baseCols, Long.class, List.of(new Row(1L)))
                .onConflict(id).doUpdate(u -> u.setNull(bad)).anyUniqueKey().build()), MqCode.MQ1002, bad.name());
        refused(p, SubBase.class, x -> x.insert(ValuesInsert.builder(withBad, Long.class, List.of(new Row(1L)))
                .onConflict(id).doUpdate(u -> u.setFromRow(bad)).anyUniqueKey().build()), MqCode.MQ1002, bad.name());
        refused(p, SubBase.class, x -> x.insert(ValuesInsert.builder(baseCols, Long.class, List.of(new Row(1L)))
                .onConflict(id).doUpdate(u -> u.set(col(SubBase.class, "status", String.class), "X")
                        .where(f -> f.isNull(bad))).anyUniqueKey().build()), MqCode.MQ1002, bad.name());
        refused(p, SubBase.class, x -> x.insert(ModelInsert.select(withBad, root)
                .map(id, id).map(bad, bad).all().build()), MqCode.MQ1002, bad.name());
        refused(p, SubBase.class, x -> {
            x.persist(ModelPersist.of(withBad, Long.class, new Row(2L)));
            return 0L;
        }, MqCode.MQ1002, bad.name());
    }

    // ---- helpers

    private static InsertProbes openJoined(TckDatabase db) {
        return InsertProbes.withRoots(db, Party.class, SoftTarget.class, JoinedBase.class, JoinedSub.class,
                CopyTarget.class);
    }

    private static InsertProbes openEmbeddable(TckDatabase db) {
        return InsertProbes.withRoots(db, Party.class, SoftTarget.class, CopyTarget.class, PlainSource.class,
                OverriddenSource.class, MovedSource.class);
    }

    private static InsertProbes openIdToOnes(TckDatabase db) {
        return InsertProbes.withRoots(db, Party.class, SoftTarget.class, CopyTarget.class, EmbIdEntity.class,
                EmbCodeEntity.class, IdClassEntity.class, IdClassCodeEntity.class);
    }

    private static void seedJoined(InsertProbes p) {
        p.jdbc("delete from mq_fkc_target");
        p.jdbc("delete from mq_fkc_jsub");
        p.jdbc("delete from mq_fkc_jbase");
        p.jdbc("delete from mq_fkc_soft");
        p.jdbc("delete from mq_fkc_party");
        p.factory().inTransaction(s -> {
            var p1 = new Party(1L, 2L);
            s.persist(p1);
            var s1 = new SoftTarget(1L, "live");
            s.persist(s1);
            var j1 = new JoinedSub();
            j1.id = 1L;
            j1.nextId = 10L;
            j1.baseParty = p1;
            j1.place = new JoinedPlace();
            j1.place.party = p1;
            j1.ownParty = p1;
            j1.baseSoft = s1;
            j1.tag = "A";
            s.persist(j1);
            var j2 = new JoinedSub();
            j2.id = 2L;
            j2.nextId = 11L;
            j2.tag = "B";
            s.persist(j2);
        });
    }

    private static void seedEmbeddable(InsertProbes p) {
        p.jdbc("delete from mq_fkc_target");
        p.jdbc("delete from mq_fkc_plain_src");
        p.jdbc("delete from mq_fkc_ov_src");
        p.jdbc("delete from mq_fkc_party");
        p.factory().inTransaction(s -> {
            var p1 = new Party(1L, 2L);
            var p2 = new Party(2L, 1L);
            s.persist(p1);
            s.persist(p2);
            var ps1 = new PlainSource(1L, 10L, p1, p1, p1);
            var ps2 = new PlainSource(2L, 11L, null, null, null);
            s.persist(ps1);
            s.persist(ps2);
            var os1 = new OverriddenSource(1L, 10L, p1, p1, p1);
            var os2 = new OverriddenSource(2L, 11L, null, null, null);
            s.persist(os1);
            s.persist(os2);
        });
    }

    private static void seedIdToOnes(InsertProbes p) {
        p.jdbc("delete from mq_fkc_target");
        p.jdbc("delete from mq_fkc_emb_id");
        p.jdbc("delete from mq_fkc_emb_code");
        p.jdbc("delete from mq_fkc_idclass");
        p.jdbc("delete from mq_fkc_idclass_code");
        p.jdbc("delete from mq_fkc_party");
        p.factory().inTransaction(s -> {
            var p1 = new Party(1L, 2L);
            var p2 = new Party(2L, 1L);
            s.persist(p1);
            s.persist(p2);
            s.persist(new EmbIdEntity(new EmbKey(p1, 1L), 10L, "A"));
            s.persist(new EmbCodeEntity(new EmbKey(p1, 1L), 10L, "A"));
            s.persist(new IdClassEntity(p1, 1L, 10L, "A"));
        });
        // Hibernate does not persist an @IdClass whose to-one references another attribute than its target's id
        p.jdbc("insert into mq_fkc_idclass_code (party_code, seq, next_id, label) values (2, 1, 10, 'A')");
    }

    private static <E> long write(InsertProbes p, Class<E> entity, ToLongFunction<ModelQueryExecutor<E>> work) {
        p.forget();
        return p.factory().fromTransaction(session -> work.applyAsLong(
                ModelQueryExecutor.create(session, entity, ModelQueryConfig.defaults())));
    }

    private static <E> void refused(InsertProbes p, Class<E> entity, ToLongFunction<ModelQueryExecutor<E>> work,
            MqCode code, String... parts) {
        assertThatThrownBy(() -> write(p, entity, work))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    for (String part : parts) {
                        assertThat(e.getMessage()).contains(part);
                    }
                });
        assertThat(p.statements()).isEmpty();
    }

    // ---- fixtures

    @Entity
    @Table(name = "mq_fkc_party")
    static class Party implements Serializable {
        @Id Long id;

        @Column(unique = true, nullable = false)
        Long code;

        @Column(unique = true, nullable = false)
        Long alt;

        Party() {}

        Party(Long id, Long code) {
            this.id = id;
            this.code = code;
            this.alt = code;
        }
    }

    @Entity
    @Table(name = "mq_fkc_soft")
    @SoftDelete
    static class SoftTarget implements Serializable {
        @Id Long id;
        String name;

        SoftTarget() {}

        SoftTarget(Long id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    @Entity
    @Table(name = "mq_fkc_filtered")
    @SQLRestriction("active = true")
    static class FilteredTarget implements Serializable {
        @Id Long id;
        boolean active;

        FilteredTarget() {}

        FilteredTarget(Long id, boolean active) {
            this.id = id;
            this.active = active;
        }
    }

    @Embeddable
    static class Spot {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "payer_id")
        Party payer;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "agent_code", referencedColumnName = "code")
        Party agent;
    }

    @Embeddable
    static class InnerSpot {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "member_id")
        Party member;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "deputy_code", referencedColumnName = "code")
        Party deputy;
    }

    @Embeddable
    static class OuterSpot {
        @Embedded
        InnerSpot inner;
    }

    @Entity
    @Table(name = "mq_fkc_target")
    static class CopyTarget {
        @Id Long id;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "buyer_id")
        Party buyer;

        @ManyToOne
        @JoinColumn(name = "soft_id")
        SoftTarget soft;

        @Embedded
        Spot spot;

        @Embedded
        OuterSpot outer;
    }

    @Embeddable
    static class JoinedPlace {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "pb_party_id")
        Party party;
    }

    @Entity
    @Table(name = "mq_fkc_jbase")
    @Inheritance(strategy = InheritanceType.JOINED)
    static class JoinedBase {
        @Id Long id;

        @Column(name = "next_id")
        Long nextId;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "base_party_id")
        Party baseParty;

        @Embedded
        JoinedPlace place;

        @ManyToOne
        @JoinColumn(name = "base_soft_id")
        SoftTarget baseSoft;
    }

    @Entity
    @Table(name = "mq_fkc_jsub")
    static class JoinedSub extends JoinedBase {
        String tag;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "sub_party_id")
        Party ownParty;
    }

    @Entity
    @Table(name = "mq_fkc_plain_src")
    static class PlainSource {
        @Id Long id;
        @Column(name = "next_id") Long nextId;
        @Embedded Spot spot;
        @Embedded OuterSpot outer;

        PlainSource() {}

        PlainSource(Long id, Long nextId, Party payer, Party agent, Party member) {
            this.id = id;
            this.nextId = nextId;
            this.spot = new Spot();
            this.spot.payer = payer;
            this.spot.agent = agent;
            this.outer = new OuterSpot();
            this.outer.inner = new InnerSpot();
            this.outer.inner.member = member;
            this.outer.inner.deputy = agent;
        }
    }

    @Entity
    @Table(name = "mq_fkc_ov_src")
    static class OverriddenSource {
        @Id Long id;
        @Column(name = "next_id") Long nextId;

        @Embedded
        @AssociationOverride(name = "payer",
                joinColumns = @JoinColumn(name = "ov_payer_code", referencedColumnName = "code"))
        Spot spot;

        @Embedded
        @AssociationOverride(name = "inner.member",
                joinColumns = @JoinColumn(name = "ov_member_code", referencedColumnName = "code"))
        OuterSpot outer;

        OverriddenSource() {}

        OverriddenSource(Long id, Long nextId, Party payer, Party agent, Party member) {
            this.id = id;
            this.nextId = nextId;
            this.spot = new Spot();
            this.spot.payer = payer;
            this.spot.agent = agent;
            this.outer = new OuterSpot();
            this.outer.inner = new InnerSpot();
            this.outer.inner.member = member;
        }
    }

    @MappedSuperclass
    static class SpotHolder {
        @Embedded Spot spot;
    }

    @Embeddable
    static class MovedOuter {
        @Embedded
        @AssociationOverride(name = "deputy",
                joinColumns = @JoinColumn(name = "mv_deputy_alt", referencedColumnName = "alt"))
        InnerSpot inner;
    }

    /** Overrides a to-one on the class and in an outer embeddable, to a column the provider cannot tell apart. */
    @Entity
    @Table(name = "mq_fkc_moved")
    @AssociationOverride(name = "spot.agent",
            joinColumns = @JoinColumn(name = "mv_agent_alt", referencedColumnName = "alt"))
    static class MovedSource extends SpotHolder {
        @Id Long id;
        @Column(name = "next_id") Long nextId;
        @Embedded MovedOuter moved;
    }

    @Embeddable
    static class NotFoundSpot {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "ghost_id")
        @NotFound(action = NotFoundAction.IGNORE)
        Party ghost;
    }

    @Embeddable
    static class SoftSpot {
        @ManyToOne
        @JoinColumn(name = "soft_id")
        SoftTarget soft;
    }

    @Embeddable
    static class FilteredSpot {
        @ManyToOne
        @JoinColumn(name = "flt_id")
        FilteredTarget filtered;
    }

    @Entity
    @Table(name = "mq_fkc_sp_src")
    static class SpecialEmbedSource {
        @Id Long id;
        @Column(name = "next_id") Long nextId;
        @Embedded NotFoundSpot notFoundSpot;
        @Embedded SoftSpot softSpot;
        @Embedded FilteredSpot filteredSpot;
    }

    @Entity
    @Table(name = "mq_fkc_sp_tgt")
    static class SpecialEmbedTarget {
        @Id Long id;
        @Embedded NotFoundSpot notFoundSpot;
        @Embedded SoftSpot softSpot;
        @Embedded FilteredSpot filteredSpot;
    }

    @Embeddable
    static class EmbKey implements Serializable {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "party_id")
        Party party;

        Long seq;

        EmbKey() {}

        EmbKey(Party party, Long seq) {
            this.party = party;
            this.seq = seq;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof EmbKey key && Objects.equals(party == null ? null : party.id,
                    key.party == null ? null : key.party.id) && Objects.equals(seq, key.seq);
        }

        @Override
        public int hashCode() {
            return Objects.hash(party == null ? null : party.id, seq);
        }
    }

    @Entity
    @Table(name = "mq_fkc_emb_id")
    static class EmbIdEntity {
        @EmbeddedId EmbKey id;
        @Column(name = "next_id") Long nextId;
        String label;

        EmbIdEntity() {}

        EmbIdEntity(EmbKey id, Long nextId, String label) {
            this.id = id;
            this.nextId = nextId;
            this.label = label;
        }
    }

    /** Has the id of {@link EmbIdEntity}, mapped alike. */
    @Entity
    @Table(name = "mq_fkc_emb_copy")
    static class EmbIdCopy {
        @EmbeddedId EmbKey id;
    }

    @Entity
    @Table(name = "mq_fkc_emb_code")
    static class EmbCodeEntity {
        @EmbeddedId
        @AssociationOverride(name = "party",
                joinColumns = @JoinColumn(name = "party_code", referencedColumnName = "code"))
        EmbKey id;

        @Column(name = "next_id") Long nextId;
        String label;

        EmbCodeEntity() {}

        EmbCodeEntity(EmbKey id, Long nextId, String label) {
            this.id = id;
            this.nextId = nextId;
            this.label = label;
        }
    }

    static class IdClassKey implements Serializable {
        Long party;
        Long seq;

        IdClassKey() {}

        IdClassKey(Long party, Long seq) {
            this.party = party;
            this.seq = seq;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof IdClassKey key && Objects.equals(party, key.party) && Objects.equals(seq, key.seq);
        }

        @Override
        public int hashCode() {
            return Objects.hash(party, seq);
        }
    }

    @Entity
    @Table(name = "mq_fkc_idclass")
    @IdClass(IdClassKey.class)
    static class IdClassEntity {
        @Id
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "party_id")
        Party party;

        @Id Long seq;
        @Column(name = "next_id") Long nextId;
        String label;

        IdClassEntity() {}

        IdClassEntity(Party party, Long seq, Long nextId, String label) {
            this.party = party;
            this.seq = seq;
            this.nextId = nextId;
            this.label = label;
        }
    }

    @Entity
    @Table(name = "mq_fkc_idclass_code")
    @IdClass(IdClassKey.class)
    static class IdClassCodeEntity {
        @Id
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "party_code", referencedColumnName = "code")
        Party party;

        @Id Long seq;
        @Column(name = "next_id") Long nextId;
        String label;

        IdClassCodeEntity() {}

        IdClassCodeEntity(Party party, Long seq, Long nextId, String label) {
            this.party = party;
            this.seq = seq;
            this.nextId = nextId;
            this.label = label;
        }
    }

    @Embeddable
    static class KeySpot {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "spot_ref_party", referencedColumnName = "party_id")
        @JoinColumn(name = "spot_ref_seq", referencedColumnName = "seq")
        EmbIdEntity ref;
    }

    /** To-ones to entities whose {@code @EmbeddedId} holds a to-one itself. */
    @Entity
    @Table(name = "mq_fkc_key_ref")
    static class KeyReference {
        @Id Long id;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "ref_party", referencedColumnName = "party_id")
        @JoinColumn(name = "ref_seq", referencedColumnName = "seq")
        EmbIdEntity ref;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "coded_party", referencedColumnName = "party_code")
        @JoinColumn(name = "coded_seq", referencedColumnName = "seq")
        EmbCodeEntity coded;

        @Embedded KeySpot spot;
    }

    @Embeddable
    static class FreePlace {
        Long x;
        Long y;
    }

    @MappedSuperclass
    static class Placed<S> {
        @Embedded S place;
    }

    @Entity
    @Table(name = "mq_fkc_free")
    static class FreePlaced extends Placed<FreePlace> {
        @Id Long id;
    }

    @MappedSuperclass
    static class BasePlace {
        Long x;
    }

    @Embeddable
    static class WiderPlace extends BasePlace {
        Long z;
    }

    @MappedSuperclass
    static class PlacedWithin<S extends BasePlace> {
        @Embedded S place;
    }

    @Entity
    @Table(name = "mq_fkc_bound")
    static class BoundPlaced extends PlacedWithin<WiderPlace> {
        @Id Long id;
    }

    @Embeddable
    static class SubWant {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "w_t")
        Party w;
    }

    @Entity
    @Table(name = "mq_fkc_ub")
    @DiscriminatorValue("base")
    static class SubBase {
        @Id Long id;
        @Column(name = "w_t") Long own;
        String status;
    }

    @Entity
    @DiscriminatorValue("child")
    static class SubChild extends SubBase {
        @ElementCollection
        @CollectionTable(name = "mq_fkc_ub_w", joinColumns = @JoinColumn(name = "u_id"))
        List<SubWant> wants;
    }
}
