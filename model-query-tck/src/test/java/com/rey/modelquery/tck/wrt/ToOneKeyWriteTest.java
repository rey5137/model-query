package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ConflictUpdate;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.AssociationOverride;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ConstraintMode;
import jakarta.persistence.DiscriminatorColumn;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapKey;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.JoinType;
import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.function.UnaryOperator;
import org.hibernate.annotations.JoinFormula;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;

/**
 * The keys a to-one write stores where the mapping hides them: one copied from a to-one the provider joins to read,
 * whose rows without a target a join drops; one whose class changes a part in its getter; and one declared by a type
 * variable of a mapped superclass. Alike on every vendor and both Hibernate lines (spec api/14 R-WRT-14, R-WRT-27,
 * R-WRT-30, R-WRT-39, D-422).
 */
class ToOneKeyWriteTest {

    private static final TableField<Parcel, Parcel> ROOT = TableField.root(Parcel.class);
    private static final TableField<Draft, Draft> DRAFT = TableField.root(Draft.class);
    private static final TableField<Draft, Draft> ORIGIN = TableField.join(DRAFT, "origin", JoinType.LEFT);
    private static final ColumnField<Row, Parcel, Long> ID = column("id", Long.class);
    private static final InsertColumns<Row, Parcel> KEY =
            InsertColumns.<Row, Parcel>of(ROOT).addKey(ID, Row::id);

    /** Where a parcel holds a to-one: itself, in an embeddable, and in one inside that. */
    private static final List<String> OWNERS = List.of("", "place.", "place.inner.");

    record Row(Long id) {}

    private static <T> ColumnField<Row, Parcel, T> column(String name, Class<T> type) {
        return ColumnField.of(Row.class, ROOT, name, type);
    }

    private static <T> ColumnField<Row, Draft, T> source(TableField<Draft, Draft> table, String name,
            Class<T> type) {
        return ColumnField.of(Row.class, table, name, type);
    }

    // ---- AC-WRT-57: a copy from a to-one the provider joins

    /** The join drops the drafts whose key is null or dangling, 6 and 7, and reads the id where the key is a code. */
    @TckTest
    void ac_wrt_57_an_insert_select_from_a_to_one_the_provider_joins_is_mq1801(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            for (TableField<Draft, Draft> table : List.of(DRAFT, ORIGIN)) {
                for (String target : List.of("place.buyer", "place.inner.buyer")) {
                    for (String from : List.of("ghost", "hints.ghost", "hints.deep.ghost")) {
                        copyRefused(p, target, table, from, Buyer.class);
                    }
                }
                copyRefused(p, "place.agent", table, "hints.ghostAgent", Buyer.class);
                for (String target : List.of("lot", "place.lot", "place.inner.lot")) {
                    for (String from : List.of("ghostLot", "hints.ghostLot")) {
                        copyRefused(p, target, table, from, Lot.class);
                    }
                }
                copyRefused(p, "place.crate", table, "ghostCrate", Crate.class);
                copyRefused(p, "place.crate", table, "hints.ghostCrate", Crate.class);
                // A to-one of two columns that are not the id, and one whose target holds the foreign key
                copyRefused(p, "place.pair", table, "hints.ghostPair", Pair.class);
                copyRefused(p, "place.mirror", table, "mirror", Mirror.class);
            }
        }
    }

    private static <T> void copyRefused(InsertProbes p, String target, TableField<Draft, Draft> table, String from,
            Class<T> type) {
        refused(p, x -> x.insert(copy(target, table, from, type)), MqCode.MQ1801, "Row." + target + ": mapped from Row."
                + from + ", but the provider joins " + type.getSimpleName() + " to read Draft." + from);
    }

    // ---- AC-WRT-57: a copy from past a collection join

    /**
     * Each way a path leaves the draft through a collection, with the class whose attribute the key then is: a
     * collection of the entity, inherited, in an embeddable or a map, two in a row and one after a to-one, and an
     * element collection of embeddables, a map of them included.
     */
    private static Map<TableField<?, ?>, String> collections() {
        var paths = new LinkedHashMap<TableField<?, ?>, String>();
        TableField<Draft, Item> items = left(DRAFT, "items");
        paths.put(items, "Item.");
        paths.put(left(items, "items"), "Item.");
        paths.put(left(ORIGIN, "items"), "Item.");
        paths.put(left(left(items, "draft"), "items"), "Item.");
        paths.put(left(DRAFT, "ownItems"), "Item.");
        paths.put(left(left(DRAFT, "hints"), "items"), "Item.");
        paths.put(left(DRAFT, "itemsById"), "Item.");
        paths.put(left(DRAFT, "rushItems"), "RushItem.");
        paths.put(left(left(DRAFT, "rushItems"), "items"), "Item.");
        paths.put(left(DRAFT, "wants"), "Draft.wants.");
        paths.put(left(ORIGIN, "wants"), "Draft.wants.");
        paths.put(left(items, "wants"), "Item.wants.");
        paths.put(left(DRAFT, "wantsByName"), "Draft.wantsByName.");
        paths.put(left(left(DRAFT, "hints"), "wants"), "Draft.hints.wants.");
        return paths;
    }

    private static <P, T> TableField<P, T> left(TableField<?, P> parent, String attribute) {
        return TableField.join(parent, attribute, JoinType.LEFT);
    }

    /** A left join keeps drafts 6 and 7, and the join of the {@code @NotFound} target would drop them again. */
    @TckTest
    void ac_wrt_57_an_insert_select_past_a_collection_from_a_to_one_the_provider_joins_is_mq1801(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            collections().forEach((table, owner) -> {
                for (String from : owner.endsWith("Item.") ? List.of("ghost", "want.ghost", "want.deep.ghost")
                        : List.of("ghost", "deep.ghost")) {
                    refused(p, x -> x.insert(copy("place.buyer", table, from, Buyer.class)), MqCode.MQ1801,
                            "Row.place.buyer: mapped from Row." + from + ", but the provider joins Buyer to read "
                                    + owner + from);
                }
            });
        }
    }

    /** The key of an item is copied as it is stored, so its code is no id and its id no code. */
    @TckTest
    void ac_wrt_57_an_insert_select_past_a_collection_copies_keys_of_one_attribute(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            collections().forEach((table, owner) -> {
                for (String above : owner.endsWith("Item.") ? List.of("", "want.") : List.of("")) {
                    copied(p, copy("place.buyer", table, above + "buyer", Buyer.class), "buyer_id", "2", "null", "99");
                    copied(p, copy("place.agent", table, above + "agent", Buyer.class), "agent_code", "1", "null",
                            "99");
                    copied(p, copy("place.lot", table, above + "lot", Lot.class), "lot_serial, lot_plant", "2|p2",
                            "null|null", "99|p9");
                    otherAttribute(p, "place.buyer", table, above + "agent", owner);
                    otherAttribute(p, "place.agent", table, above + "buyer", owner);
                }
            });
        }
    }

    private static void otherAttribute(InsertProbes p, String target, TableField<?, ?> table, String from,
            String owner) {
        refused(p, x -> x.insert(copy(target, table, from, Buyer.class)), MqCode.MQ1801, "Row." + target
                + ": mapped from Row." + from + ", but the foreign keys of Parcel." + target
                + " and " + owner + from + " do not both identify the same attributes of Buyer");
    }

    /** A treated join, whose subtype the path does not show, takes no part in an insert-select at all (MQ4016). */
    @TckTest
    void ac_wrt_57_an_insert_select_past_a_treated_collection_join_is_mq4016(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            TableField<Draft, Item> items = left(DRAFT, "items");
            for (String from : List.of("ghost", "agent", "want.ghost", "want.agent")) {
                seed(p);
                assertThatThrownBy(() -> execute(p, x -> x.insert(
                        copy("place.buyer", items.treat(RushItem.class), from, Buyer.class))))
                        .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ4016));
                assertThat(p.statements()).isEmpty();
            }
        }
    }

    /** What the refusal says to map instead: an attribute that is the foreign key's column. */
    @TckTest
    void ac_wrt_57_an_insert_select_from_the_foreign_key_column_itself_copies_every_row(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            copied(p, copy("place.buyer", DRAFT, "ghostKey", Long.class), "buyer_id", "2", "null", "99");
            copied(p, copy("place.agent.code", DRAFT, "ghostCode", Long.class), "agent_code", "4", "null", "99");
            copied(p, ModelInsert.select(KEY.add(column("place.lot.serial", Long.class), r -> null)
                            .add(column("place.lot.plant", String.class), r -> null), DRAFT)
                    .map(ID, source(DRAFT, "nextId", Long.class))
                    .map(column("place.lot.serial", Long.class), source(DRAFT, "ghostSerial", Long.class))
                    .map(column("place.lot.plant", String.class), source(DRAFT, "ghostPlant", String.class))
                    .all().build(), "lot_serial, lot_plant", "2|p2", "null|null", "99|p9");
        }
    }

    /**
     * The provider cannot tell what a foreign key in another table references, which it joins left; both naming the
     * same columns, in any order, does.
     */
    @TckTest
    void ac_wrt_57_an_insert_select_between_foreign_keys_that_name_the_same_columns_copies_every_row(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            for (TableField<Draft, Draft> table : List.of(DRAFT, ORIGIN)) {
                copied(p, copy("place.named", table, "second", Buyer.class), "named_id", "2", "null", "99");
                copied(p, copy("place.lot", table, "secondLot", Lot.class), "lot_serial, lot_plant", "2|p2",
                        "null|null", "99|p9");
                copied(p, copy("place.bearer", table, "secondBearer", Buyer.class), "bearer_no", "8", "null", "null");
                copied(p, copy("place.medal", table, "secondMedal", Medal.class), "medal_lvl, medal_family", "2|f2",
                        "null|null", "null|null");
                // Of the root's own table, by attributes that are not the id
                copied(p, copy("place.pair", table, "hints.pair", Pair.class), "pair_x, pair_y", "2|4", "null|null",
                        "null|null");
                // An override whose foreign key the provider reports as the id's
                copied(p, copy("place.buyer", table, "hints.overridden.buyer", Buyer.class), "buyer_id", "2", "null",
                        "null");
            }
        }
    }

    /** A secondary table, formula or override can fail the local id check even for two equal references. */
    @TckTest
    void ac_wrt_57_a_left_join_reads_the_buyers_id_even_with_a_join_table(TckDatabase db) {
        try (var p = open(db)) {
            TableField<Draft, Buyer> buyer = TableField.join(DRAFT, "tabled", JoinType.LEFT);
            copied(p, copy("place.buyer", buyer, "id", Long.class), "buyer_id", "2", "null", "null");
        }
    }

    @TckTest
    void ac_wrt_67_a_formula_still_reports_a_join_without_a_mapping(TckDatabase db) {
        try (var p = open(db)) {
            var id = source(DRAFT, "id", Long.class);
            var formula = source(DRAFT, "formulaAgent", Long.class);
            var update = ModelUpdate.builder(DRAFT).primaryKey(PrimaryKey.of(id)).set(formula, 8L).all().build();
            NoTablesProviderSupport.serving(p.factory(), PartialWriteTest.NoMapping.class, () ->
                    assertThatThrownBy(() -> p.factory().inTransaction(s ->
                            ModelQueryExecutor.create(s, Draft.class, ModelQueryConfig.defaults()).update(update)))
                            .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ1004))
                            .hasMessageContainingAll("formulaAgent", "joins to read", "parameterized native update"));
            assertThat(p.rows("select id,h_agent_code from mq_key_draft order by id"))
                    .containsExactly("5|1", "6|null", "7|null");
        }
    }

    @TckTest
    void ac_wrt_57_an_insert_select_names_the_join_or_reference_mismatch(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            for (TableField<Draft, Draft> table : List.of(DRAFT, ORIGIN)) {
                for (String target : List.of("place.buyer", "place.named", "place.agent", "place.bearer")) {
                    // A @JoinTable, a @JoinFormula and an @AssociationOverride of an attribute or a superclass
                    for (String from : List.of("tabled", "tabledAgent", "formulaAgent", "hints.overridden.agent",
                            "owner")) {
                        unproven(p, target, table, from, Buyer.class);
                    }
                }
                unproven(p, "place.buyer", table, "second", Buyer.class); // only one names the id
                // An override of the target's
                unproven(p, "overridden.agent", table, "hints.agent", Buyer.class);
                unproven(p, "overridden.agent", table, "hints.buyer", Buyer.class);
                // tray_no is not the id column trayno, whose names differ by an underscore
                unproven(p, "place.tray", table, "secondTray", Tray.class);
                unproven(p, "place.numberedTray", table, "hints.tray", Tray.class);
                // The column of a @MapsId to-one is the id, which only the target's mapping says
                unproven(p, "place.badge", table, "secondBadge", Badge.class);
            }
        }
    }

    private static <T> void unproven(InsertProbes p, String target, TableField<?, ?> table, String from,
            Class<T> type) {
        String keys = "the foreign keys of Parcel." + target + " and Draft." + from;
        String reason = switch (from) {
            case "secondTray", "hints.tray" -> keys + " do not both identify the same attributes of Tray";
            case "hints.agent" -> "joins to read the target id through Parcel." + target + " and Draft." + from;
            case "hints.buyer" -> "joins to read the target id through Parcel." + target;
            default -> "joins to read the target id through "
                    + (target.equals("place.agent") || target.equals("place.bearer")
                            ? "Parcel." + target + " and " : "")
                    + "Draft." + from;
        };
        seed(p);
        assertThatThrownBy(() -> execute(p, x -> x.insert(copy(target, table, from, type))))
                .as("%s from %s", target, from).isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(MqCode.MQ1801);
                    assertThat(e.getMessage()).contains("Row." + target + ": mapped from Row." + from, keys, reason);
                    String part = switch (target) {
                        case "place.agent", "overridden.agent" -> "code";
                        case "place.bearer" -> "badge";
                        case "place.numberedTray" -> "number";
                        default -> "id";
                    };
                    assertThat(e.getMessage()).contains("LEFT join the source association and map Parcel."
                            + target + "." + part);
                    if (type != Tray.class) {
                        assertThat(e.getMessage()).doesNotContain("do not both identify", "map two associations");
                    }
                });
        assertThat(p.statements()).isEmpty();
    }

    // ---- AC-WRT-57: a write through a collection

    /**
     * The collection's table has columns of the parcel's names, which such a write would set on the parcel itself: each
     * is refused, and neither table changes.
     */
    @TckTest
    void ac_wrt_57_every_write_of_a_column_through_a_collection_is_mq1002_and_changes_no_row(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);
            for (String path : List.of("needs.buyer", "needs.buyer.id", "needs.agent", "needs.agent.code",
                    "needs.count", "place.parts.buyer", "place.parts.buyer.id", "place.parts.id")) {
                throughCollection(p, column(path, Long.class), 2L);
                ColumnField<Row, Parcel, Long> column = column(path, Long.class);
                crossing(p, column, update(b -> b.setExpression(column, (stored, cb) -> cb.literal(2L)), false));
                crossing(p, column, x -> x.insert(rows(KEY).setExpression(column, Expr.constant(2L)).build()));
                crossing(p, column, upsert(KEY, u -> u.setExpression(column, (stored, in, cb) -> cb.literal(2L))));
                crossing(p, column, upsert(KEY, u -> u.setExpression(column, Expr.constant(2L))));
                crossing(p, column, x -> x.insert(copy(path, DRAFT, "ghostKey", Long.class)));
            }
            throughCollection(p, column("needs.buyer", Buyer.class), new Buyer(2L, 4L));
            throughCollection(p, column("place.parts.buyer", Buyer.class), new Buyer(2L, 4L));
            crossing(p, column("needs.buyer", Buyer.class),
                    x -> x.insert(copy("needs.buyer", DRAFT, "wants.buyer", Buyer.class)));
        }
    }

    private static <C> void throughCollection(InsertProbes p, ColumnField<Row, Parcel, C> column, C value) {
        var added = KEY.add(column, r -> value);
        for (boolean entities : List.of(false, true)) {
            crossing(p, column, update(b -> b.set(column, value), entities));
            crossing(p, column, update(b -> b.setNull(column), entities));
            crossing(p, column, update(b -> b.set(new ToOneByIdWriteTest.OneChange<>(column, value)), entities));
        }
        crossing(p, column, x -> x.insert(rows(added).build()));
        crossing(p, column, x -> x.insert(rows(KEY).set(column, value).build()));
        crossing(p, column, x -> x.insert(constant(column, value)));
        crossing(p, column, upsert(KEY, u -> u.set(column, value)));
        crossing(p, column, upsert(KEY, u -> u.setNull(column)));
        crossing(p, column, upsert(added, u -> u.setFromRow(column)));
        crossing(p, column, x -> x.insert(ValuesInsert.builder(added, Long.class, List.of(new Row(1L)))
                .onConflict(column).doNothing().build()));
        crossing(p, column, persist(column, value));
    }

    private static void crossing(InsertProbes p, ColumnField<Row, Parcel, ?> column,
            ToLongFunction<ModelQueryExecutor<Parcel>> work) {
        String collection = column.name().startsWith("needs") ? "needs" : "place.parts";
        // Each finds the rows the one before left, so a changed one fails here
        refusedOnSeeded(p, work, MqCode.MQ1002, "Row." + column.name() + ": a write through the collection Parcel."
                + collection);
        assertThat(p.rows("select p.id, p.buyer_id, p.agent_code, p.tag_id, n.buyer_id, n.agent_code, n.tag_id, "
                + "i.buyer_id from mq_key_parcel p left join mq_key_parcel_need n on n.parcel_id = p.id "
                + "left join mq_key_item i on i.id = 5")).containsExactly("1|1|2|1|4|1|4|2");
    }

    /** A {@code @NotFound} target takes no copy by its entity: the provider would join it in the insert's target. */
    @TckTest
    void ac_wrt_57_an_insert_into_a_to_one_the_provider_joins_is_mq1801(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            joinedTarget(p, "ghost", "hints.buyer", Buyer.class, new Buyer(2L, 4L));
            joinedTarget(p, "ghostLot", "hints.lot", Lot.class, new Lot(2L, "p2"));
            joinedTarget(p, "ghostCrate", "hints.crate", Crate.class, new Crate(new CrateKey(2L, "f2")));
        }
    }

    private static <T> void joinedTarget(InsertProbes p, String name, String from, Class<T> type, T value) {
        for (String owner : OWNERS) {
            var column = column(owner + name, type);
            String message = "an insert writes the to-one Parcel." + column.name() + ", but the provider reports that "
                    + "no foreign key column of Parcel it can write holds its target's id";
            refused(p, x -> x.insert(copy(column.name(), DRAFT, from, type)), MqCode.MQ1801, message);
            refused(p, x -> x.insert(rows(KEY.add(column, r -> value)).build()), MqCode.MQ1801, message);
        }
    }

    /** Drafts 5 to 7, copied to parcels 15 to 17 with {@code target} from {@code from}. */
    private static <T> ModelInsert<Parcel, Row> copy(String target, TableField<?, ?> table, String from,
            Class<T> type) {
        var column = column(target, type);
        return ModelInsert.select(KEY.add(column, r -> null), DRAFT).map(ID, source(DRAFT, "nextId", Long.class))
                .map(column, ColumnField.of(Row.class, table, from, type)).all().build();
    }

    private static void copied(InsertProbes p, ModelInsert<Parcel, Row> insert, String columns, String... rows) {
        seed(p);
        assertThat(execute(p, x -> x.insert(insert))).isEqualTo(3);
        assertThat(p.rows("select " + columns + " from mq_key_parcel where id >= 15 order by id"))
                .as("%s", insert).containsExactly(rows);
    }

    // ---- AC-WRT-57: a key class that changes a part in its getter

    /** Hibernate stores what the getter returns, {@code q2}, where the field holds {@code p2}. */
    @TckTest
    void ac_wrt_57_every_write_of_a_property_access_key_stores_what_its_getters_return(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            for (String owner : OWNERS) {
                String prefix = prefix(owner);
                written(p, column(owner + "stall", StallKey.class), new StallKey(new Spot("p2"), 2L),
                        prefix + "stall_plant, " + prefix + "stall_no", "q2|2");
                written(p, column(owner + "booth", BoothKey.class), new BoothKey("p2", 2L),
                        prefix + "booth_plant, " + prefix + "booth_no", "q2|2");
            }
        }
    }

    // ---- AC-WRT-57: a target whose id is a type variable

    @TckTest
    void ac_wrt_57_every_write_takes_a_generic_id_by_the_type_its_entity_gives_it(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            for (String owner : OWNERS) {
                written(p, column(owner + "tag", Long.class), 2L, prefix(owner) + "tag_id", "2");
                written(p, column(owner + "lotTag", LotKey.class), new LotKey(2L, "p2"),
                        prefix(owner) + "lt_serial, " + prefix(owner) + "lt_plant", "2|p2");

                var tag = column(owner + "tag", Long.class);
                stored(p, tag, "doUpdate setExpression", upsert(KEY, u -> u.setExpression(tag,
                        (stored, in, cb) -> cb.literal(2L))), 1, prefix(owner) + "tag_id", "2");
                // Hibernate takes no expression but of the bound's own type here
                String expression = "Row." + tag.name() + ": setExpression(...) on the to-one Parcel." + tag.name()
                        + ", whose id the provider reports as Serializable, not Long";
                refused(p, update(b -> b.setExpression(tag, (stored, cb) -> stored), false), MqCode.MQ1001, expression);
                refused(p, x -> x.insert(rows(KEY).setExpression(tag, Expr.constant(2L)).build()), MqCode.MQ1001,
                        expression);

                String name = tag.name();
                var wrong = column(name, String.class);
                String message = "Row." + name + ": writes the to-one Parcel." + name + " by id, whose type is Long, "
                        + "not String";
                refused(p, update(b -> b.set(wrong, "2"), false), MqCode.MQ1001, message);
                refused(p, update(b -> b.setNull(wrong), true), MqCode.MQ1001, message);
                refused(p, x -> x.insert(rows(KEY.add(wrong, r -> "2")).build()), MqCode.MQ1001, message);
                refused(p, x -> x.insert(rows(KEY).set(wrong, "2").build()), MqCode.MQ1001, message);
                refused(p, x -> x.insert(constant(wrong, "2")), MqCode.MQ1001, message);
                refused(p, upsert(KEY, u -> u.set(wrong, "2")), MqCode.MQ1001, message);
                refused(p, persist(wrong, "2"), MqCode.MQ1001, message);
            }
        }
    }

    /** Hibernate reports no attributes of such an id, which an insert would write; it binds a reference elsewhere. */
    @TckTest
    void ac_wrt_57_a_generic_embedded_id_is_written_by_reference_and_is_mq1001_in_an_insert(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            for (String owner : OWNERS) {
                var column = column(owner + "crateTag", CrateKey.class);
                var value = new CrateKey(2L, "f2");
                String columns = prefix(owner) + "ct_lvl, " + prefix(owner) + "ct_family";
                stored(p, column, "update", update(b -> b.set(column, value), false), 1, columns, "2|f2");
                stored(p, column, "update setNull", update(b -> b.setNull(column), false), 1, columns, "null|null");
                stored(p, column, "update throughEntities", update(b -> b.set(column, value), true), 1, columns,
                        "2|f2");
                stored(p, column, "persist", persist(column, value), 10, columns, "2|f2");
                stored(p, column, "doUpdate setNull", upsert(KEY, u -> u.setNull(column)), 1, columns, "null|null");

                String message = "Row." + column.name() + ": an insert writes the to-one Parcel." + column.name()
                        + " by each attribute of its id, and the provider reports the id of CrateTag as Serializable";
                var added = KEY.add(column, r -> value);
                refused(p, x -> x.insert(rows(added).build()), MqCode.MQ1001, message);
                refused(p, x -> x.insert(rows(KEY).set(column, value).build()), MqCode.MQ1001, message);
                refused(p, x -> x.insert(constant(column, value)), MqCode.MQ1001, message);
                refused(p, upsert(KEY, u -> u.set(column, value)), MqCode.MQ1001, message);
                refused(p, upsert(added, u -> u.setFromRow(column)), MqCode.MQ1001, message);
            }
        }
    }

    private static String prefix(String owner) {
        return owner.isEmpty() ? "" : owner.equals("place.") ? "p_" : "i_";
    }

    /** Writes {@code value} to {@code column} by each kind of write: {@code columns} then hold {@code stored}. */
    private static <C> void written(InsertProbes p, ColumnField<Row, Parcel, C> column, C value, String columns,
            String stored) {
        var added = KEY.add(column, r -> value);
        stored(p, column, "insert", x -> x.insert(rows(added).build()), 10, columns, stored);
        stored(p, column, "insert set", x -> x.insert(rows(KEY).set(column, value).build()), 10, columns, stored);
        stored(p, column, "insert-select set", x -> x.insert(constant(column, value)), 15, columns, stored);
        stored(p, column, "doUpdate set", upsert(KEY, u -> u.set(column, value)), 1, columns, stored);
        stored(p, column, "doUpdate setFromRow", upsert(added, u -> u.setFromRow(column)), 1, columns, stored);
        stored(p, column, "update", update(b -> b.set(column, value), false), 1, columns, stored);
        stored(p, column, "update throughEntities", update(b -> b.set(column, value), true), 1, columns, stored);
        stored(p, column, "persist", persist(column, value), 10, columns, stored);
        String nulls = stored.replaceAll("[^|]+", "null");
        stored(p, column, "insert of a null", x -> x.insert(rows(KEY.add(column, r -> null)).build()), 10, columns,
                nulls);
        stored(p, column, "update setNull", update(b -> b.setNull(column), false), 1, columns, nulls);
        stored(p, column, "doUpdate setNull", upsert(KEY, u -> u.setNull(column)), 1, columns, nulls);
    }

    private static void stored(InsertProbes p, ColumnField<Row, Parcel, ?> column, String path,
            ToLongFunction<ModelQueryExecutor<Parcel>> work, long id, String columns, String stored) {
        seed(p);
        execute(p, work);
        assertThat(p.rows("select " + columns + " from mq_key_parcel where id = " + id)).as("%s, %s", column, path)
                .containsExactly(stored);
    }

    // ---- fixture

    /** Parcel 15, of draft 5, with {@code column} a constant. */
    private static <C> ModelInsert<Parcel, Row> constant(ColumnField<Row, Parcel, C> column, C value) {
        return ModelInsert.select(KEY, DRAFT).map(ID, source(DRAFT, "nextId", Long.class)).set(column, value)
                .where(f -> f.eq(source(DRAFT, "id", Long.class), 5L)).build();
    }

    private static ValuesInsert.Rows<Parcel, Long, Row> rows(InsertColumns<Row, Parcel> columns) {
        return ValuesInsert.builder(columns, Long.class, List.of(new Row(10L)));
    }

    private static ToLongFunction<ModelQueryExecutor<Parcel>> update(
            UnaryOperator<ModelUpdate.Builder<Parcel, Long, Row>> set, boolean entities) {
        var rows = set.apply(ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))).whereKey(1L);
        var update = entities ? rows.throughEntities().build() : rows.build();
        return x -> x.update(update);
    }

    private static ToLongFunction<ModelQueryExecutor<Parcel>> upsert(InsertColumns<Row, Parcel> columns,
            Function<ConflictUpdate<Parcel, Row>, ConflictUpdate.Action<Parcel, Row>> clause) {
        var insert = ValuesInsert.builder(columns, Long.class, List.of(new Row(1L))).onConflict(ID).doUpdate(clause)
                .anyUniqueKey().build();
        return x -> x.insert(insert);
    }

    private static <C> ToLongFunction<ModelQueryExecutor<Parcel>> persist(ColumnField<Row, Parcel, C> column,
            C value) {
        return x -> x.persist(ModelPersist.of(KEY.add(column, r -> value), Long.class, new Row(10L)));
    }

    private static void refused(InsertProbes p, ToLongFunction<ModelQueryExecutor<Parcel>> work, MqCode code,
            String message) {
        seed(p);
        refusedOnSeeded(p, work, code, message);
    }

    private static void refusedOnSeeded(InsertProbes p, ToLongFunction<ModelQueryExecutor<Parcel>> work, MqCode code,
            String message) {
        assertThatThrownBy(() -> execute(p, work)).as("%s of %s", code, message)
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.getMessage()).contains(message);
                });
        assertThat(p.statements()).isEmpty();
    }

    private static long execute(InsertProbes p, ToLongFunction<ModelQueryExecutor<Parcel>> work) {
        p.forget();
        return p.factory().fromTransaction(session -> work.applyAsLong(
                ModelQueryExecutor.create(session, Parcel.class, ModelQueryConfig.defaults())));
    }

    private static InsertProbes open(TckDatabase db) {
        InsertProbes p = InsertProbes.withRoots(db, Buyer.class, Lot.class, Crate.class, Pair.class, Mirror.class,
                Stall.class, Booth.class, Tag.class, CrateTag.class, LotTag.class, Badge.class, Medal.class,
                Tray.class, Item.class, RushItem.class, Draft.class, Parcel.class);
        p.jdbc("insert into mq_key_buyer (id, code, badge_no) values (1, 2, 7), (2, 4, 8), (4, 1, 9)");
        p.jdbc("insert into mq_key_lot (serial, lot_plant) values (1, 'p1'), (2, 'p2')");
        p.jdbc("insert into mq_key_crate (lvl, family) values (1, 'f1'), (2, 'f2')");
        p.jdbc("insert into mq_key_pair (id, x, y) values (1, 2, 4)");
        // Both forms of the key exist, so a wrong one is stored rather than refused by its foreign key
        for (String table : List.of("mq_key_stall", "mq_key_booth")) {
            p.jdbc("insert into " + table + " (plant, no) values ('q1', 1), ('q2', 2), ('p2', 2)");
        }
        p.jdbc("insert into mq_key_tag (id) values (1), (2)");
        p.jdbc("insert into mq_key_lot_tag (serial, plant) values (1, 'p1'), (2, 'p2')");
        p.jdbc("insert into mq_key_crate_tag (lvl, family) values (1, 'f1'), (2, 'f2')");
        // Draft 5 has every key, 6 none, and 7 those of no target; each is its own origin
        p.jdbc("insert into mq_key_draft (id, next_id, origin_id, ghost_id, ghost_code, ghost_serial, ghost_plant, "
                + "ghost_lvl, ghost_family, h_ghost_id, h_ghost_code, h_ghost_serial, h_ghost_plant, h_ghost_lvl, "
                + "h_ghost_family, h_ghost_x, h_ghost_y, d_ghost_id) values "
                + "(5, 15, 5, 2, 4, 2, 'p2', 2, 'f2', 2, 4, 2, 'p2', 2, 'f2', 2, 4, 2), "
                + "(7, 17, 7, 99, 99, 99, 'p9', 99, 'f9', 99, 99, 99, 'p9', 99, 'f9', 99, 99, 99)");
        p.jdbc("insert into mq_key_draft (id, next_id, origin_id) values (6, 16, 6)");
        p.jdbc("insert into mq_key_badge (wearer_key) values (2)");
        p.jdbc("insert into mq_key_tray (trayno, tray_no) values (1, 2), (2, 1)");
        p.jdbc("insert into mq_key_medal (winner_key, family) values (2, 'f2')");
        p.jdbc("insert into mq_key_draft_second (id, second_id, second_serial, second_plant, second_badge, "
                + "second_medal, second_family, second_bearer, second_tray) values "
                + "(5, 2, 2, 'p2', 2, 2, 'f2', 8, 1), (7, 99, 99, 'p9', null, null, null, null, null)");
        p.jdbc("update mq_key_draft set h_pair_x = 2, h_pair_y = 4, h_over_id = 2, h_over_code = 1, owner_code = 1, "
                + "h_agent_code = 1, h_tray_id = 1 where id = 5");
        // One of each per draft, its code that of another buyer's id
        p.jdbc("insert into mq_key_item (id, kind, draft_id, parent_id) values (6, 'rush', 6, 6)");
        String want = "w_buyer_id, w_agent_code, w_lot_serial, w_lot_plant, w_ghost_id, d_ghost_id";
        p.jdbc("insert into mq_key_item (id, kind, draft_id, parent_id, buyer_id, agent_code, lot_serial, lot_plant, "
                + "ghost_id, " + want + ") values (5, 'rush', 5, 5, 2, 1, 2, 'p2', 2, 2, 1, 2, 'p2', 2, 2), "
                + "(7, 'rush', 7, 7, 99, 99, 99, 'p9', 99, 99, 99, 99, 'p9', 99, 99)");
        for (String table : List.of("draft_want", "draft_hint_want", "draft_named_want", "item_want")) {
            boolean named = table.equals("draft_named_want");
            p.jdbc("insert into mq_key_" + table + " (" + (named ? "name, " : "") + "owner_id, " + want + ") values ("
                    + (named ? "'a', " : "") + "5, 2, 1, 2, 'p2', 2, 2), (" + (named ? "'b', " : "")
                    + "7, 99, 99, 99, 'p9', 99, 99)");
        }
        p.jdbc("insert into mq_key_draft_buyer (draft_id, buyer_id) values (5, 2)");
        p.jdbc("insert into mq_key_draft_agent (draft_id, agent_code) values (5, 1)");
        p.jdbc("insert into mq_key_mirror (id, draft_id) values (1, 5)");
        return p;
    }

    /** Parcel 1, with the first of each key a write replaces. */
    private static void seed(InsertProbes p) {
        p.jdbc("delete from mq_key_parcel_part");
        p.jdbc("delete from mq_key_parcel_need");
        p.jdbc("delete from mq_key_parcel");
        p.jdbc("insert into mq_key_parcel (id, stall_plant, stall_no, p_stall_plant, p_stall_no, i_stall_plant, "
                + "i_stall_no, booth_plant, booth_no, p_booth_plant, p_booth_no, i_booth_plant, i_booth_no, tag_id, "
                + "p_tag_id, i_tag_id, ct_lvl, ct_family, p_ct_lvl, p_ct_family, i_ct_lvl, i_ct_family, "
                + "lt_serial, lt_plant, p_lt_serial, p_lt_plant, i_lt_serial, i_lt_plant) values "
                + "(1, 'q1', 1, 'q1', 1, 'q1', 1, 'q1', 1, 'q1', 1, 'q1', 1, 1, 1, 1, 1, 'f1', 1, 'f1', 1, 'f1', "
                + "1, 'p1', 1, 'p1', 1, 'p1')");
        p.jdbc("update mq_key_parcel set buyer_id = 1, agent_code = 2 where id = 1");
        p.jdbc("insert into mq_key_parcel_need (parcel_id, buyer_id, agent_code, tag_id) values (1, 4, 1, 4)");
        p.jdbc("insert into mq_key_parcel_part (parcel_id, item_id) values (1, 5)");
    }

    @Entity
    @Table(name = "mq_key_buyer")
    static class Buyer implements Serializable {
        @Id Long id;

        @Column(unique = true)
        Long code;

        @Column(name = "badge_no", unique = true)
        Long badge;

        Buyer() {}

        Buyer(Long id, Long code) {
            this.id = id;
            this.code = code;
        }
    }

    static class LotKey implements Serializable {
        Long serial;
        String plant;

        LotKey() {}

        LotKey(Long serial, String plant) {
            this.serial = serial;
            this.plant = plant;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof LotKey key && Objects.equals(serial, key.serial)
                    && Objects.equals(plant, key.plant);
        }

        @Override
        public int hashCode() {
            return Objects.hash(serial, plant);
        }
    }

    @Entity
    @IdClass(LotKey.class)
    @Table(name = "mq_key_lot")
    static class Lot implements Serializable {
        @Id Long serial;

        @Id
        @Column(name = "lot_plant")
        String plant;

        Lot() {}

        Lot(Long serial, String plant) {
            this.serial = serial;
            this.plant = plant;
        }
    }

    @Embeddable
    static class CrateKey implements Serializable {
        @Column(name = "lvl")
        Long level;
        String family;

        CrateKey() {}

        CrateKey(Long level, String family) {
            this.level = level;
            this.family = family;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof CrateKey key && Objects.equals(level, key.level)
                    && Objects.equals(family, key.family);
        }

        @Override
        public int hashCode() {
            return Objects.hash(level, family);
        }
    }

    @Entity
    @Table(name = "mq_key_crate")
    static class Crate implements Serializable {
        @EmbeddedId CrateKey id;

        Crate() {}

        Crate(CrateKey id) {
            this.id = id;
        }
    }

    @Entity
    @Table(name = "mq_key_pair")
    static class Pair implements Serializable {
        @Id Long id;
        Long x;
        Long y;
    }

    /** The other side of a draft's {@code mirror}, which holds its foreign key. */
    @Entity
    @Table(name = "mq_key_mirror")
    static class Mirror implements Serializable {
        @Id Long id;

        @OneToOne
        @JoinColumn(name = "draft_id")
        Draft draft;
    }

    /** Property access: its getter, which the provider reads it by, changes the plant. */
    @Embeddable
    static class Spot implements Serializable {
        private String plant;

        Spot() {}

        Spot(String plant) {
            this.plant = plant;
        }

        public String getPlant() {
            return plant == null ? null : plant.replace('p', 'q');
        }

        public void setPlant(String plant) {
            this.plant = plant;
        }
    }

    @Embeddable
    static class StallKey implements Serializable {
        private Spot spot;
        private Long no;

        StallKey() {}

        StallKey(Spot spot, Long no) {
            this.spot = spot;
            this.no = no;
        }

        @Embedded
        public Spot getSpot() {
            return spot;
        }

        public void setSpot(Spot spot) {
            this.spot = spot;
        }

        public Long getNo() {
            return no;
        }

        public void setNo(Long no) {
            this.no = no;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof StallKey key && Objects.equals(no, key.no)
                    && Objects.equals(spot.getPlant(), key.spot.getPlant());
        }

        @Override
        public int hashCode() {
            return Objects.hash(no, spot.getPlant());
        }
    }

    @Entity
    @Table(name = "mq_key_stall")
    static class Stall {
        private StallKey id;

        @EmbeddedId
        public StallKey getId() {
            return id;
        }

        public void setId(StallKey id) {
            this.id = id;
        }
    }

    static class BoothKey implements Serializable {
        private String plant;
        private Long no;

        BoothKey() {}

        BoothKey(String plant, Long no) {
            this.plant = plant;
            this.no = no;
        }

        public String getPlant() {
            return plant == null ? null : plant.replace('p', 'q');
        }

        public void setPlant(String plant) {
            this.plant = plant;
        }

        public Long getNo() {
            return no;
        }

        public void setNo(Long no) {
            this.no = no;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof BoothKey key && Objects.equals(no, key.no)
                    && Objects.equals(getPlant(), key.getPlant());
        }

        @Override
        public int hashCode() {
            return Objects.hash(no, getPlant());
        }
    }

    @Entity
    @IdClass(BoothKey.class)
    @Table(name = "mq_key_booth")
    static class Booth {
        private String plant;
        private Long no;

        @Id
        public String getPlant() {
            return plant;
        }

        public void setPlant(String plant) {
            this.plant = plant;
        }

        @Id
        public Long getNo() {
            return no;
        }

        public void setNo(Long no) {
            this.no = no;
        }
    }

    @MappedSuperclass
    abstract static class Keyed<K extends Serializable> {
        @Id K id;
    }

    /** Between the two, so the variable is given through another. */
    @MappedSuperclass
    abstract static class Labelled<L extends Serializable> extends Keyed<L> {}

    @Entity
    @Table(name = "mq_key_tag")
    static class Tag extends Labelled<Long> {}

    @MappedSuperclass
    abstract static class Embedding<K extends Serializable> {
        @EmbeddedId K id;
    }

    @Entity
    @Table(name = "mq_key_crate_tag")
    static class CrateTag extends Embedding<CrateKey> {}

    @MappedSuperclass
    abstract static class Numbered<S extends Serializable> {
        @Id S serial;
        @Id String plant;
    }

    @Entity
    @IdClass(LotKey.class)
    @Table(name = "mq_key_lot_tag")
    static class LotTag extends Numbered<Long> {}

    /** Its id is the column of its to-one, so it has none named {@code id}. */
    @Entity
    @Table(name = "mq_key_badge")
    static class Badge implements Serializable {
        @Id Long id;

        @MapsId
        @OneToOne
        @JoinColumn(name = "wearer_key")
        Buyer wearer;
    }

    /** One part of its id is the column of its to-one. */
    @Entity
    @Table(name = "mq_key_medal")
    static class Medal implements Serializable {
        @EmbeddedId CrateKey id;

        @MapsId("level")
        @ManyToOne
        @JoinColumn(name = "winner_key")
        Buyer winner;
    }

    /** The names of its id's column and of another differ by an underscore. */
    @Entity
    @Table(name = "mq_key_tray")
    static class Tray implements Serializable {
        @Id
        @Column(name = "trayno")
        Long id;

        @Column(name = "tray_no", unique = true)
        Long number;
    }

    /** What a parcel needs, in columns named as the parcel's own. */
    @Embeddable
    static class Need {
        @ManyToOne
        @JoinColumn(name = "buyer_id")
        Buyer buyer;

        @ManyToOne
        @JoinColumn(name = "agent_code", referencedColumnName = "code")
        Buyer agent;

        @Column(name = "tag_id")
        Long count;
    }

    /** Two to-ones whose holder says what they reference, in place of what they name. */
    @Embeddable
    static class Overridden {
        @ManyToOne
        @JoinColumn(name = "o_buyer_id")
        Buyer buyer;

        @ManyToOne
        @JoinColumn(name = "o_agent_badge", referencedColumnName = "badge_no")
        Buyer agent;
    }

    @Embeddable
    static class Inner {
        @ManyToOne
        @JoinColumn(name = "i_buyer_id")
        Buyer buyer;

        @ManyToOne
        @JoinColumn(name = "i_lot_serial", referencedColumnName = "serial")
        @JoinColumn(name = "i_lot_plant", referencedColumnName = "lot_plant")
        Lot lot;

        @ManyToOne
        @JoinColumn(name = "i_stall_plant", referencedColumnName = "plant")
        @JoinColumn(name = "i_stall_no", referencedColumnName = "no")
        Stall stall;

        @ManyToOne
        @JoinColumn(name = "i_booth_plant", referencedColumnName = "plant")
        @JoinColumn(name = "i_booth_no", referencedColumnName = "no")
        Booth booth;

        @ManyToOne
        @JoinColumn(name = "i_tag_id")
        Tag tag;

        @ManyToOne
        @JoinColumn(name = "i_ct_lvl", referencedColumnName = "lvl")
        @JoinColumn(name = "i_ct_family", referencedColumnName = "family")
        CrateTag crateTag;

        @ManyToOne
        @JoinColumn(name = "i_lt_serial", referencedColumnName = "serial")
        @JoinColumn(name = "i_lt_plant", referencedColumnName = "plant")
        LotTag lotTag;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "i_ghost_id", referencedColumnName = "id")
        Buyer ghost;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "i_ghost_plant", referencedColumnName = "lot_plant")
        @JoinColumn(name = "i_ghost_serial", referencedColumnName = "serial")
        Lot ghostLot;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "i_ghost_family", referencedColumnName = "family")
        @JoinColumn(name = "i_ghost_lvl", referencedColumnName = "lvl")
        Crate ghostCrate;
    }

    @Embeddable
    static class Place {
        /** Without a constraint, as the lot below, so that a key of no target can be copied. */
        @ManyToOne
        @JoinColumn(name = "buyer_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Buyer buyer;

        @ManyToOne
        @JoinColumn(name = "agent_code", referencedColumnName = "code",
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Buyer agent;

        @ManyToOne
        @JoinColumns(value = {
            @JoinColumn(name = "lot_serial", referencedColumnName = "serial"),
            @JoinColumn(name = "lot_plant", referencedColumnName = "lot_plant")
        }, foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Lot lot;

        @ManyToOne
        @JoinColumn(name = "crate_lvl", referencedColumnName = "lvl")
        @JoinColumn(name = "crate_family", referencedColumnName = "family")
        Crate crate;

        @ManyToOne
        @JoinColumn(name = "pair_x", referencedColumnName = "x")
        @JoinColumn(name = "pair_y", referencedColumnName = "y")
        Pair pair;

        @ManyToOne
        @JoinColumn(name = "mirror_id")
        Mirror mirror;

        @ManyToOne
        @JoinColumn(name = "bearer_no", referencedColumnName = "badge_no")
        Buyer bearer;

        @ManyToOne
        @JoinColumn(name = "badge_id")
        Badge badge;

        @ManyToOne
        @JoinColumn(name = "named_id", referencedColumnName = "id",
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Buyer named;

        @ManyToOne
        @JoinColumn(name = "tray_id")
        Tray tray;

        @ManyToOne
        @JoinColumn(name = "numbered_tray", referencedColumnName = "tray_no")
        Tray numberedTray;

        @ManyToMany
        @JoinTable(name = "mq_key_parcel_part", joinColumns = @JoinColumn(name = "parcel_id"),
                inverseJoinColumns = @JoinColumn(name = "item_id"))
        List<Item> parts;

        @ManyToOne
        @JoinColumn(name = "medal_lvl", referencedColumnName = "winner_key")
        @JoinColumn(name = "medal_family", referencedColumnName = "family")
        Medal medal;

        @ManyToOne
        @JoinColumn(name = "p_stall_plant", referencedColumnName = "plant")
        @JoinColumn(name = "p_stall_no", referencedColumnName = "no")
        Stall stall;

        @ManyToOne
        @JoinColumn(name = "p_booth_plant", referencedColumnName = "plant")
        @JoinColumn(name = "p_booth_no", referencedColumnName = "no")
        Booth booth;

        @ManyToOne
        @JoinColumn(name = "p_tag_id")
        Tag tag;

        @ManyToOne
        @JoinColumn(name = "p_ct_lvl", referencedColumnName = "lvl")
        @JoinColumn(name = "p_ct_family", referencedColumnName = "family")
        CrateTag crateTag;

        @ManyToOne
        @JoinColumn(name = "p_lt_serial", referencedColumnName = "serial")
        @JoinColumn(name = "p_lt_plant", referencedColumnName = "plant")
        LotTag lotTag;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "p_ghost_id", referencedColumnName = "id")
        Buyer ghost;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "p_ghost_plant", referencedColumnName = "lot_plant")
        @JoinColumn(name = "p_ghost_serial", referencedColumnName = "serial")
        Lot ghostLot;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "p_ghost_family", referencedColumnName = "family")
        @JoinColumn(name = "p_ghost_lvl", referencedColumnName = "lvl")
        Crate ghostCrate;

        @Embedded
        Inner inner;
    }

    /** The entity written. */
    @Entity
    @Table(name = "mq_key_parcel")
    static class Parcel {
        @Id Long id;

        @Embedded
        Place place;

        @ElementCollection
        @CollectionTable(name = "mq_key_parcel_need", joinColumns = @JoinColumn(name = "parcel_id"))
        List<Need> needs;

        @Embedded
        @AssociationOverride(name = "agent",
                joinColumns = @JoinColumn(name = "o_agent_code", referencedColumnName = "code"))
        Overridden overridden;

        @ManyToOne
        @JoinColumn(name = "r_lot_serial", referencedColumnName = "serial")
        @JoinColumn(name = "r_lot_plant", referencedColumnName = "lot_plant")
        Lot lot;

        @ManyToOne
        @JoinColumn(name = "stall_plant", referencedColumnName = "plant")
        @JoinColumn(name = "stall_no", referencedColumnName = "no")
        Stall stall;

        @ManyToOne
        @JoinColumn(name = "booth_plant", referencedColumnName = "plant")
        @JoinColumn(name = "booth_no", referencedColumnName = "no")
        Booth booth;

        @ManyToOne
        @JoinColumn(name = "tag_id")
        Tag tag;

        @ManyToOne
        @JoinColumn(name = "ct_lvl", referencedColumnName = "lvl")
        @JoinColumn(name = "ct_family", referencedColumnName = "family")
        CrateTag crateTag;

        @ManyToOne
        @JoinColumn(name = "lt_serial", referencedColumnName = "serial")
        @JoinColumn(name = "lt_plant", referencedColumnName = "plant")
        LotTag lotTag;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "r_ghost_id", referencedColumnName = "id")
        Buyer ghost;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "r_ghost_plant", referencedColumnName = "lot_plant")
        @JoinColumn(name = "r_ghost_serial", referencedColumnName = "serial")
        Lot ghostLot;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "r_ghost_family", referencedColumnName = "family")
        @JoinColumn(name = "r_ghost_lvl", referencedColumnName = "lvl")
        Crate ghostCrate;
    }

    @Embeddable
    static class Deep {
        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "d_ghost_id")
        Buyer ghost;
    }

    /** What a draft or an item wants: embedded, or an element of a collection. */
    @Embeddable
    static class Want {
        @ManyToOne
        @JoinColumn(name = "w_buyer_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Buyer buyer;

        @ManyToOne
        @JoinColumn(name = "w_agent_code", referencedColumnName = "code",
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Buyer agent;

        @ManyToOne
        @JoinColumns(value = {
            @JoinColumn(name = "w_lot_serial", referencedColumnName = "serial"),
            @JoinColumn(name = "w_lot_plant", referencedColumnName = "lot_plant")
        }, foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Lot lot;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "w_ghost_id")
        Buyer ghost;

        @Embedded
        Deep deep;
    }

    /** A row of a draft's collections, each its own parent. */
    @Entity
    @Table(name = "mq_key_item")
    @DiscriminatorColumn(name = "kind")
    static class Item implements Serializable {
        @Id Long id;

        @ManyToOne
        @JoinColumn(name = "draft_id")
        Draft draft;

        @ManyToOne
        @JoinColumn(name = "parent_id")
        Item parent;

        @OneToMany(mappedBy = "parent")
        List<Item> items;

        @ElementCollection
        @CollectionTable(name = "mq_key_item_want", joinColumns = @JoinColumn(name = "owner_id"))
        List<Want> wants;

        @ManyToOne
        @JoinColumn(name = "buyer_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Buyer buyer;

        @ManyToOne
        @JoinColumn(name = "agent_code", referencedColumnName = "code",
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Buyer agent;

        @ManyToOne
        @JoinColumns(value = {
            @JoinColumn(name = "lot_serial", referencedColumnName = "serial"),
            @JoinColumn(name = "lot_plant", referencedColumnName = "lot_plant")
        }, foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Lot lot;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "ghost_id")
        Buyer ghost;

        @Embedded
        Want want;
    }

    /** It has its keys and its collection from {@link Item}. */
    @Entity
    @DiscriminatorValue("rush")
    static class RushItem extends Item {}

    @MappedSuperclass
    abstract static class Owning implements Serializable {
        @OneToMany(mappedBy = "draft")
        List<Item> ownItems;

        @ManyToOne
        @JoinColumn(name = "owner_badge", referencedColumnName = "badge_no")
        Buyer owner;
    }

    @Embeddable
    static class Hints {
        @OneToMany(mappedBy = "draft")
        List<Item> items;

        @ElementCollection
        @CollectionTable(name = "mq_key_draft_hint_want", joinColumns = @JoinColumn(name = "owner_id"))
        List<Want> wants;

        @ManyToOne
        @JoinColumn(name = "h_buyer_id")
        Buyer buyer;

        @ManyToOne
        @JoinColumn(name = "h_agent_code", referencedColumnName = "code")
        Buyer agent;

        @ManyToOne
        @JoinColumn(name = "h_tray_id")
        Tray tray;

        /** Named in another order than a parcel's. */
        @ManyToOne
        @JoinColumn(name = "h_pair_y", referencedColumnName = "y")
        @JoinColumn(name = "h_pair_x", referencedColumnName = "x")
        Pair pair;

        @Embedded
        @AssociationOverride(name = "buyer", joinColumns = @JoinColumn(name = "h_over_id"))
        @AssociationOverride(name = "agent",
                joinColumns = @JoinColumn(name = "h_over_code", referencedColumnName = "code"))
        Overridden overridden;

        @ManyToOne
        @JoinColumn(name = "h_lot_serial", referencedColumnName = "serial")
        @JoinColumn(name = "h_lot_plant", referencedColumnName = "lot_plant")
        Lot lot;

        @ManyToOne
        @JoinColumn(name = "h_crate_lvl", referencedColumnName = "lvl")
        @JoinColumn(name = "h_crate_family", referencedColumnName = "family")
        Crate crate;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "h_ghost_id", referencedColumnName = "id")
        Buyer ghost;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "h_ghost_code", referencedColumnName = "code")
        Buyer ghostAgent;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "h_ghost_serial", referencedColumnName = "serial")
        @JoinColumn(name = "h_ghost_plant", referencedColumnName = "lot_plant")
        Lot ghostLot;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "h_ghost_lvl", referencedColumnName = "lvl")
        @JoinColumn(name = "h_ghost_family", referencedColumnName = "family")
        Crate ghostCrate;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "h_ghost_x", referencedColumnName = "x")
        @JoinColumn(name = "h_ghost_y", referencedColumnName = "y")
        Pair ghostPair;

        @Embedded
        Deep deep;
    }

    /** The entity copied: its second table is one an insert could not write. */
    @Entity
    @Table(name = "mq_key_draft")
    @SecondaryTable(name = "mq_key_draft_second")
    @AssociationOverride(name = "owner",
            joinColumns = @JoinColumn(name = "owner_code", referencedColumnName = "code"))
    static class Draft extends Owning {
        @Id Long id;

        @OneToMany(mappedBy = "draft")
        List<Item> items;

        @OneToMany(mappedBy = "draft")
        @MapKey(name = "id")
        Map<Long, Item> itemsById;

        @OneToMany(mappedBy = "draft")
        List<RushItem> rushItems;

        @ElementCollection
        @CollectionTable(name = "mq_key_draft_want", joinColumns = @JoinColumn(name = "owner_id"))
        List<Want> wants;

        @ElementCollection
        @CollectionTable(name = "mq_key_draft_named_want", joinColumns = @JoinColumn(name = "owner_id"))
        @MapKeyColumn(name = "name")
        Map<String, Want> wantsByName;

        @Column(name = "next_id")
        Long nextId;

        @ManyToOne
        @JoinColumn(name = "origin_id")
        Draft origin;

        @Embedded
        Hints hints;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "ghost_id")
        Buyer ghost;

        @Column(name = "ghost_id", insertable = false, updatable = false)
        Long ghostKey;

        @Column(name = "ghost_code")
        Long ghostCode;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "ghost_serial", referencedColumnName = "serial")
        @JoinColumn(name = "ghost_plant", referencedColumnName = "lot_plant")
        Lot ghostLot;

        @Column(name = "ghost_serial", insertable = false, updatable = false)
        Long ghostSerial;

        @Column(name = "ghost_plant", insertable = false, updatable = false)
        String ghostPlant;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "ghost_lvl", referencedColumnName = "lvl")
        @JoinColumn(name = "ghost_family", referencedColumnName = "family")
        Crate ghostCrate;

        @ManyToOne
        @JoinTable(name = "mq_key_draft_buyer", joinColumns = @JoinColumn(name = "draft_id"),
                inverseJoinColumns = @JoinColumn(name = "buyer_id"))
        Buyer tabled;

        @ManyToOne
        @JoinTable(name = "mq_key_draft_agent", joinColumns = @JoinColumn(name = "draft_id"),
                inverseJoinColumns = @JoinColumn(name = "agent_code", referencedColumnName = "code"))
        Buyer tabledAgent;

        @ManyToOne
        @JoinFormula(value = "h_agent_code", referencedColumnName = "code")
        Buyer formulaAgent;

        /** Without a constraint, as the lot below, so that a key of no target can be copied. */
        @ManyToOne
        @JoinColumn(name = "second_id", referencedColumnName = "id", table = "mq_key_draft_second",
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Buyer second;

        @ManyToOne
        @JoinColumn(name = "second_bearer", referencedColumnName = "badge_no", table = "mq_key_draft_second")
        Buyer secondBearer;

        /** Named in another order than the target's id has. */
        @ManyToOne
        @JoinColumns(value = {
            @JoinColumn(name = "second_plant", referencedColumnName = "lot_plant", table = "mq_key_draft_second"),
            @JoinColumn(name = "second_serial", referencedColumnName = "serial", table = "mq_key_draft_second")
        }, foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Lot secondLot;

        @ManyToOne
        @JoinColumn(name = "second_badge", referencedColumnName = "wearer_key", table = "mq_key_draft_second")
        Badge secondBadge;

        @ManyToOne
        @JoinColumn(name = "second_tray", referencedColumnName = "tray_no", table = "mq_key_draft_second")
        Tray secondTray;

        @ManyToOne
        @JoinColumn(name = "second_medal", referencedColumnName = "winner_key", table = "mq_key_draft_second")
        @JoinColumn(name = "second_family", referencedColumnName = "family", table = "mq_key_draft_second")
        Medal secondMedal;

        @OneToOne(mappedBy = "draft")
        Mirror mirror;
    }
}
