package com.rey.modelquery.core;

import static com.rey.modelquery.core.ModelUpdateTest.fake;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import com.rey.modelquery.core.ForeignKeyMapping.Storage;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.metamodel.EmbeddableType;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.persistence.metamodel.Type;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A to-one and its target's id, {@code buyer} and {@code buyer.code}, are one foreign key to the write checks that run
 * against the metamodel, at any depth of embeddables and for each component of a composite id, while any other path
 * below the to-one is another column (spec api/14 R-WRT-13, R-WRT-34, D-389, D-420). A conflict update asks the
 * executor which paths through a to-one are foreign key columns, and refuses the others (D-421).
 */
class OneForeignKeyTest {

    static final class Sale {}

    static final class BuyerTarget {}

    record NewSale(Long id, String buyer, String status) {}

    private static final TableField<Sale, Sale> ROOT = TableField.root(Sale.class);
    private static final ColumnField<NewSale, Sale, Long> ID = ColumnField.of(NewSale.class, ROOT, "id", Long.class);
    private static final ColumnField<NewSale, Sale, String> BUYER = column("buyer");
    private static final ColumnField<NewSale, Sale, String> BUYER_CODE = column("buyer.code");
    private static final ColumnField<NewSale, Sale, String> STATUS = column("status");

    /**
     * {@code Sale}: a {@code Long} id; a to-one {@code buyer} whose id is {@code code}, and another inside the
     * embeddable {@code place}; a to-one {@code part} of the embedded id {@code id(a, b)} and a to-one {@code lot} of
     * the {@code @IdClass} id {@code a, b}; and plain attributes.
     */
    static final Metamodel METAMODEL = metamodel();

    private static ColumnField<NewSale, Sale, String> column(String name) {
        return ColumnField.of(NewSale.class, ROOT, name, String.class);
    }

    private static Metamodel metamodel() {
        var id = fake(SingularAttribute.class, Map.of("getName", "id", "isId", true, "getJavaType", Long.class));
        var code = fake(SingularAttribute.class, Map.of("getName", "code", "isId", true, "getJavaType", String.class));
        var plain = fake(SingularAttribute.class, Map.of("getName", "plain"));
        Type<?> string = fake(Type.class, Map.of("getJavaType", String.class));
        var region = embeddable("region", code);
        var buyerType = fake(EntityType.class, Map.of("getJavaType", BuyerTarget.class, "getIdType", string,
                "hasSingleIdAttribute", true, "getSingularAttributes", Set.of(code),
                "getAttribute", (Function<Object[], Object>) args -> args[0].equals("region") ? region : plain));
        var buyer = toOne("buyer", buyerType);
        var city = fake(SingularAttribute.class, Map.of("getName", "city"));
        var place = fake(SingularAttribute.class, Map.of("getName", "place", "getType",
                fake(EmbeddableType.class, Map.of("getSingularAttributes", Set.of(buyer, city),
                        "getAttribute", (Function<Object[], Object>) args -> args[0].equals("buyer") ? buyer
                                : plain))));
        var a = fake(SingularAttribute.class, Map.of("getName", "a", "isId", true));
        var b = fake(SingularAttribute.class, Map.of("getName", "b", "isId", true));
        var partId = fake(SingularAttribute.class, Map.of("getName", "id", "isId", true, "getType",
                fake(EmbeddableType.class, Map.of("getSingularAttributes", Set.of(a, b), "getAttribute", plain))));
        var part = toOne("part", fake(EntityType.class, Map.of("hasSingleIdAttribute", true,
                "getSingularAttributes", Set.of(partId, city),
                "getAttribute", (Function<Object[], Object>) args -> args[0].equals("id") ? partId : plain)));
        var lot = toOne("lot", fake(EntityType.class,
                Map.of("getSingularAttributes", Set.of(a, b, city), "getAttribute", plain)));
        var sale = fake(EntityType.class, Map.of("getJavaType", Sale.class, "hasSingleIdAttribute", true,
                "getSingularAttributes", Set.of(id),
                "getAttribute", (Function<Object[], Object>) args -> switch ((String) args[0]) {
                    case "buyer" -> buyer;
                    case "place" -> place;
                    case "part" -> part;
                    case "lot" -> lot;
                    default -> plain;
                }));
        return fake(Metamodel.class, Map.of("entity", sale));
    }

    private static SingularAttribute<?, ?> toOne(String name, EntityType<?> target) {
        return fake(SingularAttribute.class, Map.of("getName", name, "isAssociation", true, "getType", target));
    }

    @Test
    void ac_wrt_63_a_copy_names_the_key_and_a_rewrite_for_that_write() {
        var sale = metamodel().entity(Sale.class);
        var column = ColumnField.of(NewSale.class, ROOT, "buyer", BuyerTarget.class);
        assertThatThrownBy(() -> InsertMetamodel.checkCopyWidth(sale, column, InsertMetamodel.Copy.FROM_ROW,
                width(2)))
                .hasMessage("MQ1804: NewSale.buyer: doUpdate(...) assigns Sale.buyer with setFromRow(...), "
                        + "but the foreign key has several columns and one expression can safely copy only one column; "
                        + "use a parameterized native update that sets every foreign key column");
        assertThatThrownBy(() -> InsertMetamodel.checkCopyWidth(sale, column, InsertMetamodel.Copy.BULK,
                (entity, path) -> ForeignKeyLookup.Answer.UNKNOWN))
                .hasMessage("MQ1609: NewSale.buyer: a bulk update assigns Sale.buyer with setExpression(...), "
                        + "but the provider does not report how many columns the foreign key has and one expression "
                        + "can safely copy only one column; use a parameterized native update that sets every "
                        + "foreign key column");
        for (int count : new int[] {-1, 0, 2, 3}) {
            assertThatThrownBy(() -> InsertMetamodel.checkCopyWidth(sale, column, InsertMetamodel.Copy.EXPRESSION,
                    width(count))).hasMessageContainingAll("MQ1804", "setExpression", "parameterized native update");
        }
    }

    @Test
    void ac_vnd_32_one_member_inside_an_aggregate_is_not_a_column_for_a_copy() {
        var sale = metamodel().entity(Sale.class);
        var column = ColumnField.of(NewSale.class, ROOT, "buyer", BuyerTarget.class);
        var aggregate = mapping(new ForeignKeyMapping(1, true, false, Storage.DOCUMENT));
        for (var copy : InsertMetamodel.Copy.values()) {
            assertThatThrownBy(() -> InsertMetamodel.checkCopyWidth(sale, column, copy, aggregate))
                    .hasMessageContainingAll(copy == InsertMetamodel.Copy.BULK ? "MQ1609" : "MQ1804",
                            "provider does not report", "parameterized native update");
            InsertMetamodel.checkCopyWidth(sale, column, copy, width(1));
        }
    }

    private static ForeignKeyLookup width(int count) {
        return mapping(new ForeignKeyMapping(count, true, false, Storage.COLUMNS));
    }

    private static ForeignKeyLookup mapping(ForeignKeyMapping key) {
        return new ForeignKeyLookup() {
            @Override
            public Answer answer(Class<?> entity, String path) {
                return Answer.UNKNOWN;
            }

            @Override
            public Optional<ForeignKeyMapping> mapping(Class<?> entity, String path) {
                return Optional.of(key);
            }
        };
    }

    @Test
    void ac_wrt_52_a_to_one_conflict_key_is_compared_by_its_converted_id() {
        var converted = ColumnField.of(NewSale.class, ROOT, "buyer", String.class, String.class,
                new InsertDefinitionTest.CodeConverter());
        for (var pair : List.of(List.of("b1", "b1"), List.of("b1", "B1"), List.of("b1", "b2"))) {
            boolean shared = pair.get(0).equals(pair.get(1));
            assertThat(refusesAsShared(BUYER, pair)).as("buyer %s", pair).isEqualTo(shared);
            assertThat(refusesAsShared(BUYER_CODE, pair)).as("buyer.code %s", pair).isEqualTo(shared);
            assertThat(refusesAsShared(converted, pair)).as("buyer, upper-cased %s", pair)
                    .isEqualTo(pair.get(0).equalsIgnoreCase(pair.get(1)));
        }
    }

    /** Whether two rows of {@code buyers}, inserted with the conflict key {@code buyer}, are {@code MQ1808}. */
    private static boolean refusesAsShared(ColumnField<NewSale, Sale, String> buyer, List<String> buyers) {
        var rows = List.of(new NewSale(1L, buyers.get(0), "NEW"), new NewSale(2L, buyers.get(1), "NEW"));
        var insert = ValuesInsert.builder(InsertColumns.<NewSale, Sale>of(ROOT).addKey(ID, NewSale::id)
                .add(buyer, NewSale::buyer), Long.class, rows).onConflict(buyer).doNothing();
        try {
            insert.build();
            return false;
        } catch (ModelQueryDefinitionException e) {
            assertThat(e.code()).isEqualTo(MqCode.MQ1808);
            return true;
        }
    }

    @Test
    void ac_wrt_53_an_update_setting_a_to_one_and_its_id_is_mq1602_against_the_metamodel_in_either_order() {
        assertThatThrownBy(() -> update(BUYER, BUYER_CODE).checkMetamodel(METAMODEL))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1602))
                .hasMessage("MQ1602: NewSale.buyer and NewSale.buyer.code: both assign one column, as a to-one and "
                        + "its target's id do, or an embeddable and its attribute; assign it once, a foreign key "
                        + "through its to-one");
        assertThatThrownBy(() -> update(BUYER_CODE, BUYER).checkMetamodel(METAMODEL))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1602))
                .hasMessageStartingWith("MQ1602: NewSale.buyer.code and NewSale.buyer: ");
    }

    @Test
    void ac_wrt_53_a_path_past_the_to_ones_id_is_not_compared_with_it_and_an_embeddables_parts_are_distinct() {
        assertThatCode(() -> update(BUYER, column("buyer.name")).checkMetamodel(METAMODEL))
                .doesNotThrowAnyException();
        assertThatCode(() -> update(BUYER, column("buyer.region.code")).checkMetamodel(METAMODEL))
                .doesNotThrowAnyException();
        assertThatCode(() -> update(column("place.city"), column("place.zip")).checkMetamodel(METAMODEL))
                .doesNotThrowAnyException();
    }

    @Test
    void ac_wrt_53_two_names_are_one_column_where_one_is_part_of_the_other_through_embeddables_and_ids() {
        for (var pair : List.of(List.of("place.buyer", "place.buyer.code"), List.of("place", "place.buyer.code"),
                List.of("place", "place.city"), List.of("part", "part.id"), List.of("part", "part.id.a"),
                List.of("part.id", "part.id.b"), List.of("lot", "lot.a"))) {
            assertThat(writtenTwice(pair.get(0), pair.get(1))).as("%s", pair).isTrue();
            assertThat(writtenTwice(pair.get(1), pair.get(0))).as("%s, reversed", pair).isTrue();
        }
        for (var pair : List.of(List.of("part.id.a", "part.id.b"), List.of("lot.a", "lot.b"),
                List.of("place.buyer", "place.city"), List.of("part", "partner"), List.of("buyer", "place.buyer"),
                // past the to-one's id: no column of the root, so the guard compares nothing
                List.of("place.buyer", "place.buyer.name"), List.of("part", "part.name"),
                List.of("lot", "lot.name"))) {
            assertThat(writtenTwice(pair.get(0), pair.get(1))).as("%s", pair).isFalse();
            assertThat(writtenTwice(pair.get(1), pair.get(0))).as("%s, reversed", pair).isFalse();
        }
    }

    private static boolean writtenTwice(String first, String second) {
        return !InsertMetamodel.writtenTwice(METAMODEL.entity(Sale.class), List.of(column(first), column(second)))
                .isEmpty();
    }

    @Test
    void ac_wrt_53_a_conflict_update_setting_a_to_one_and_its_id_is_mq1804_against_the_metamodel() {
        var fromRowAndSet = upsert(BUYER, ID, u -> u.setFromRow(BUYER).set(BUYER_CODE, "b2"));
        assertThatThrownBy(() -> fromRowAndSet.checkMetamodel(METAMODEL))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1804))
                .hasMessage("MQ1804: NewSale.buyer and NewSale.buyer.code: doUpdate(...) assigns one column twice, "
                        + "as a to-one and its target's id do, or an embeddable and its attribute; assign it through "
                        + "one of them");
        assertThatCode(() -> upsert(BUYER, ID, u -> u.setFromRow(BUYER).set(STATUS, "x")).checkMetamodel(METAMODEL))
                .doesNotThrowAnyException();
    }

    @Test
    void ac_wrt_53_a_conflict_update_setting_the_key_columns_foreign_key_by_its_other_name_is_mq1804() {
        assertThatThrownBy(() -> upsert(BUYER, BUYER, u -> u.set(BUYER_CODE, "b2")).checkMetamodel(METAMODEL))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1804))
                .hasMessage("MQ1804: NewSale.buyer.code: doUpdate(...) assigns a column that the key column "
                        + "NewSale.buyer names too; the conflict key and the id stay as stored");
        assertThatThrownBy(() -> upsert(BUYER_CODE, BUYER_CODE, u -> u.set(BUYER, "b2")).checkMetamodel(METAMODEL))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1804))
                .hasMessageStartingWith("MQ1804: NewSale.buyer: doUpdate(...) assigns a column that the key "
                        + "column NewSale.buyer.code names too");
    }

    @Test
    void ac_wrt_53_a_conflict_where_reading_a_to_ones_id_reads_the_to_one_the_update_assigns() {
        var insert = upsert(BUYER, ID, u -> u.setFromRow(BUYER, STATUS)
                .where(f -> f.eq(BUYER_CODE, "b1").eq(STATUS, "NEW")));

        assertThat(insert.conflictWhereReadsAssigned(METAMODEL, List.of(),
                (owner, path) -> ForeignKeyLookup.Answer.UNKNOWN)).containsExactly(
                entry("buyer", List.of("buyer")), entry("status", List.of("status")));
    }

    @Test
    void ac_wrt_53_an_assignment_of_several_columns_counts_each_where_the_conflict_where_reads_any() {
        var insert = upsert(BUYER, ID, u -> u.setNull(column("part")).set(STATUS, "PAID")
                .where(f -> f.eq(column("part.id.b"), "b1")));

        assertThat(insert.conflictWhereReadsAssigned(METAMODEL, List.of(),
                (owner, path) -> ForeignKeyLookup.Answer.UNKNOWN)).containsExactly(
                entry("part", List.of("part.id.a", "part.id.b")));
    }

    @Test
    void ac_wrt_39_a_conflict_update_adds_no_write_assignment_on_an_attribute_of_an_embeddable_it_sets() {
        var insert = upsert(BUYER, ID, u -> u.setNull(column("place")));

        assertThat(insert.conflictUpdateAdds(List.of("place.city", "placed", "status")))
                .containsExactly("placed", "status");
    }

    @Test
    void ac_wrt_56_where_the_provider_cannot_tell_a_do_update_writes_a_to_one_and_its_targets_id_only() {
        for (String path : List.of("status", "place", "place.city", "buyer", "buyer.code", "place.buyer",
                "place.buyer.code", "part", "part.id", "part.id.a", "lot", "lot.a")) {
            assertThatCode(() -> checkForeignKeys(ID, u -> u.setNull(column(path)), Map.of())).as(path)
                    .doesNotThrowAnyException();
        }
        for (String path : List.of("buyer.name", "place.buyer.name", "part.name", "lot.name")) {
            assertThatThrownBy(() -> checkForeignKeys(ID, u -> u.setNull(column(path)), Map.of())).as(path)
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1002))
                    .hasMessage("MQ1002: NewSale." + path + ": doUpdate(...) assigns Sale." + path + ", an attribute "
                            + "across the association Sale." + path.substring(0, path.lastIndexOf('.')) + ", and the "
                            + "provider cannot tell whether a foreign key column of Sale holds it; it writes only the "
                            + "stored row's own columns");
        }
    }

    @Test
    void ac_wrt_56_a_do_update_of_a_to_one_by_an_id_no_foreign_key_holds_names_the_attribute_one_references() {
        var toCity = Map.of("part.id", ForeignKeyLookup.Answer.JOINS, "part.city",
                ForeignKeyLookup.Answer.LOCAL_COLUMN);

        assertThatCode(() -> checkForeignKeys(ID, u -> u.set(column("part.city"), "x"), toCity))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> checkForeignKeys(ID, u -> u.setNull(column("part")), toCity))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1804: NewSale.part: doUpdate(...) assigns the to-one Sale.part by its target's id, but "
                        + "the provider reports that no foreign key column of Sale it can write holds that id; assign "
                        + "Sale.part.city, which the foreign key references");
        assertThatThrownBy(() -> checkForeignKeys(ID, u -> u.setNull(column("part")),
                Map.of("part.id", ForeignKeyLookup.Answer.JOINS)))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1804: NewSale.part: doUpdate(...) assigns the to-one Sale.part by its target's id, but "
                        + "the provider reports that no foreign key column of Sale it can write holds that id; use a "
                        + "parameterized native update that sets every foreign key column");
        assertThatThrownBy(() -> checkForeignKeys(ID, u -> u.set(column("part.id"), "x"), toCity))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1002: NewSale.part.id: doUpdate(...) assigns Sale.part.id, an attribute across the "
                        + "association Sale.part, and the provider reports that no foreign key column of Sale holds "
                        + "it; it writes only the stored row's own columns");
    }

    @Test
    void ac_wrt_56_a_to_one_and_the_attribute_its_foreign_key_references_are_one_column_to_every_conflict_check() {
        var toCity = Map.of("lot.city", ForeignKeyLookup.Answer.LOCAL_COLUMN);
        var lot = column("lot");
        var city = column("lot.city");

        assertThatThrownBy(() -> checkForeignKeys(ID, u -> u.setNull(lot).set(city, "x"), toCity))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1804: NewSale.lot and NewSale.lot.city: doUpdate(...) assigns one column twice, as a "
                        + "to-one and the attribute its foreign key references do, or an embeddable and its attribute; "
                        + "assign it through one of them");
        assertThatThrownBy(() -> checkForeignKeys(city, u -> u.setNull(lot), toCity))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1804: NewSale.lot: doUpdate(...) assigns a column that the key column NewSale.lot.city "
                        + "names too; the conflict key and the id stay as stored");
        var insert = upsert(BUYER, ID, u -> u.setNull(city).set(STATUS, "PAID").where(f -> f.isNotNull(lot)));
        assertThat(insert.conflictWhereReadsAssigned(METAMODEL, List.of(),
                (owner, path) -> ForeignKeyLookup.Answer.UNKNOWN)).containsExactly(
                entry("lot.city", List.of("lot.city")));
    }

    @Test
    void ac_wrt_56_a_to_one_with_several_foreign_key_columns_is_set_from_the_row_by_each_and_by_no_expression() {
        var sale = METAMODEL.entity(Sale.class);
        assertThat(InsertMetamodel.rowPaths(sale, column("lot"), false)).containsExactly("lot.a", "lot.b");
        assertThat(InsertMetamodel.rowPaths(sale, column("part"), false)).containsExactly("part.id");
        assertThat(InsertMetamodel.rowPaths(sale, column("buyer"), false)).containsExactly("buyer.code");
        assertThat(InsertMetamodel.rowPaths(sale, column("place.buyer"), false)).containsExactly("place.buyer.code");
        for (String whole : List.of("place", "part.id", "status")) {
            assertThat(InsertMetamodel.rowPaths(sale, column(whole), false)).containsExactly(whole);
        }
        // An entity-typed to-one inside an embeddable stays whole without a where and expands to its id path with one
        var entityBuyer = ColumnField.of(NewSale.class, ROOT, "place.buyer", BuyerTarget.class);
        assertThat(InsertMetamodel.rowPaths(sale, entityBuyer, false)).containsExactly("place.buyer");
        assertThat(InsertMetamodel.rowPaths(sale, entityBuyer, true)).containsExactly("place.buyer.code");

        assertThatThrownBy(() -> checkForeignKeys(ID, u -> u.setExpression(column("lot"),
                (stored, incoming, cb) -> incoming), Map.of())).isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1804: NewSale.lot: doUpdate(...) assigns the to-one Sale.lot, whose foreign key has "
                        + "several columns, with setExpression(...); assign its attributes one by one, Sale.lot.a, "
                        + "Sale.lot.b");
    }

    @Test
    void ac_wrt_58_conditional_set_from_row_of_an_embedded_entity_to_one_requires_local_column() {
        var sale = METAMODEL.entity(Sale.class);
        var entityBuyer = ColumnField.of(NewSale.class, ROOT, "place.buyer", BuyerTarget.class);
        assertThatCode(() -> InsertMetamodel.checkConflictCopy(sale, entityBuyer, false, true,
                (entity, path) -> ForeignKeyLookup.Answer.LOCAL_COLUMN)).doesNotThrowAnyException();
        for (var answer : List.of(ForeignKeyLookup.Answer.JOINS, ForeignKeyLookup.Answer.TARGET_JOINED,
                ForeignKeyLookup.Answer.PARENT_COLUMN, ForeignKeyLookup.Answer.UNKNOWN)) {
            assertThatCode(() -> InsertMetamodel.checkConflictCopy(sale, entityBuyer, false, false,
                    (entity, path) -> answer)).as("unconditional %s", answer).doesNotThrowAnyException();
            assertThatThrownBy(() -> InsertMetamodel.checkConflictCopy(sale, entityBuyer, false, true,
                    (entity, path) -> answer)).as("conditional %s", answer)
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1804))
                    .hasMessageContaining("NewSale.place.buyer")
                    .hasMessageContaining("use a parameterized native update that sets every foreign key column");
        }
    }

    @Test
    void ac_wrt_57_where_the_provider_cannot_tell_an_insert_and_an_update_write_every_to_one() {
        var sale = METAMODEL.entity(Sale.class);
        ForeignKeyLookup unknown = (entity, path) -> ForeignKeyLookup.Answer.UNKNOWN;
        for (String path : List.of("buyer", "place.buyer", "part", "lot", "status")) {
            assertThatCode(() -> InsertMetamodel.checkInsertColumn(sale, column(path), unknown)).as(path)
                    .doesNotThrowAnyException();
            assertThat(InsertMetamodel.alwaysJoined(sale, path, unknown)).as(path).isFalse();
        }
    }

    @Test
    void ac_wrt_57_an_insert_by_an_id_no_foreign_key_holds_names_the_attribute_one_references() {
        var sale = METAMODEL.entity(Sale.class);
        var toCity = Map.of("part.id", ForeignKeyLookup.Answer.JOINS, "part.city",
                ForeignKeyLookup.Answer.LOCAL_COLUMN);

        assertThatThrownBy(() -> InsertMetamodel.checkInsertColumn(sale, column("part"),
                (entity, path) -> toCity.getOrDefault(path, ForeignKeyLookup.Answer.UNKNOWN)))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1801: NewSale.part: an insert writes the to-one Sale.part by its target's id, but the "
                        + "provider reports that no foreign key column of Sale it can write holds that id; assign "
                        + "Sale.part.city, which the foreign key references");
        // TARGET_JOINED directly marks a target the provider always joins; the old pair of answers is not special-cased
        assertThat(InsertMetamodel.alwaysJoined(sale, "part", (entity, path) -> ForeignKeyLookup.Answer.TARGET_JOINED))
                .isTrue();
        for (var other : List.of(ForeignKeyLookup.Answer.LOCAL_COLUMN, ForeignKeyLookup.Answer.PARENT_COLUMN,
                ForeignKeyLookup.Answer.JOINS, ForeignKeyLookup.Answer.UNKNOWN)) {
            assertThat(InsertMetamodel.alwaysJoined(sale, "part", (entity, path) -> other)).as("%s", other).isFalse();
        }
        assertThat(InsertMetamodel.alwaysJoined(sale, "part", (entity, path) -> path.equals("part")
                ? ForeignKeyLookup.Answer.LOCAL_COLUMN : ForeignKeyLookup.Answer.JOINS)).isFalse();
    }

    @Test
    void ac_wrt_57_a_conflict_update_counts_each_column_of_a_composite_key() {
        var insert = upsert(BUYER, ID, u -> u.setNull(column("lot")).set(STATUS, "PAID")
                .where(f -> f.eq(STATUS, "NEW")));

        // where: 1 value; assignments: the key's two columns, the status and the version increment
        assertThat(insert.conflictRepeatedBinds(METAMODEL, List.of())).isEqualTo(4);
        assertThat(insert.conflictBinds(METAMODEL, List.of())).isEqualTo(4 + 1 + 4);
    }

    /** A key class that holds the target of its to-one part, where a value to write would be its id. */
    static final class HoldsBuyer {
        Sale buyer;
    }

    @Test
    void ac_wrt_57_a_key_is_split_only_where_each_of_its_parts_is_a_value() {
        var a = attribute("a", Map.of("isId", true));
        var b = attribute("b", Map.of("isId", true));
        var part = attribute("part", Map.of("isAssociation", true, "getType", keyed(Pair.class, a, b)));
        assertThat(parts(part)).containsExactly("part.a", "part.b");

        Type<?> sale = fake(EntityType.class, Map.of("getJavaType", Sale.class));
        var buyer = attribute("buyer", Map.of("isId", true, "isAssociation", true, "getType", sale));
        assertThat(parts(attribute("part", Map.of("isAssociation", true, "getType", keyed(HoldsBuyer.class, buyer)))))
                .containsExactly("part");
        assertThat(parts(attribute("part", Map.of("isAssociation", true, "getType", keyed(HoldsBuyer.class, a)))))
                .containsExactly("part");
    }

    record Pair(Long a, String b) {}

    /** An entity of the {@code @IdClass} {@code key}, with {@code ids}. */
    private static EntityType<?> keyed(Class<?> key, SingularAttribute<?, ?>... ids) {
        return fake(EntityType.class, Map.of("getIdType", fake(Type.class, Map.of("getJavaType", key)),
                "getSingularAttributes", Set.of(ids)));
    }

    private static List<String> parts(SingularAttribute<?, ?> toOne) {
        EntityType<?> root = fake(EntityType.class, Map.of("getAttribute", toOne));
        return InsertMetamodel.writtenParts(root, column("part")).stream().map(KeyPart::path).toList();
    }

    static final class Unit {}

    /** To-ones to a unit, by columns named alike, in another order or form, in part or not at all. */
    static final class ToUnit {
        @JoinColumn(name = "a", referencedColumnName = "line")
        @JoinColumn(name = "b", referencedColumnName = "code")
        Object pair;
        @JoinColumn(name = "c", referencedColumnName = "code")
        @JoinColumn(name = "d", referencedColumnName = "line")
        Object swapped;
        @JoinColumn(name = "a", referencedColumnName = "code")
        Object code;
        @JoinColumn(name = "a", referencedColumnName = "`code`")
        Object quoted;
        @JoinColumn(name = "a", referencedColumnName = "code")
        @JoinTable(name = "unit_code")
        Object tabled;
        @JoinColumn(name = "a", referencedColumnName = "code")
        @JoinColumn(name = "b")
        Object partly;
        @JoinColumn(name = "a")
        Object unnamed;
    }

    @Test
    void ac_wrt_57_a_partial_answer_allows_a_copy_unless_the_known_references_disagree()
            throws NoSuchFieldException {
        var id = attribute("id", Map.of("isId", true, "getPersistentAttributeType",
                Attribute.PersistentAttributeType.BASIC));
        var unit = fake(EntityType.class, Map.of("getJavaType", Unit.class, "hasSingleIdAttribute", true,
                "getSingularAttributes", Set.of(id), "getAttribute", id));
        var toOnes = new HashMap<String, Object>();
        for (Field field : ToUnit.class.getDeclaredFields()) {
            toOnes.put(field.getName(), attribute(field.getName(), Map.of("isAssociation", true, "getType", unit,
                    "getJavaMember", field)));
        }
        for (String name : List.of("local", "other")) {
            toOnes.put(name, attribute(name, Map.of("isAssociation", true, "getType", unit)));
        }
        var sale = fake(EntityType.class, Map.of("getJavaType", Sale.class, "getAttribute",
                (Function<Object[], Object>) args -> toOnes.get(args[0])));
        ForeignKeyLookup lookup = (entity, path) -> path.startsWith("local") || path.startsWith("other")
                ? ForeignKeyLookup.Answer.LOCAL_COLUMN : ForeignKeyLookup.Answer.JOINS;

        for (var mapping : List.of(mapping("local", "other"), mapping("pair", "swapped"), mapping("code", "code"))) {
            assertThatCode(() -> InsertMetamodel.checkCopiedForeignKey(sale, sale, mapping, lookup)).as("%s", mapping)
                    .doesNotThrowAnyException();
        }
        for (var mapping : List.of(mapping("local", "code"), mapping("code", "local"), mapping("pair", "code"),
                mapping("code", "quoted"), mapping("code", "tabled"), mapping("tabled", "tabled"),
                mapping("partly", "partly"), mapping("unnamed", "unnamed"), mapping("local", "unnamed"))) {
            assertThatThrownBy(() -> InsertMetamodel.checkCopiedForeignKey(sale, sale, mapping, lookup))
                    .as("%s", mapping).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1801))
                    .hasMessageContainingAll("Sale.", "joins to read the target id through",
                            mapping.target().name().equals("local")
                                    ? "LEFT join the source association and map Sale.local.id"
                                    : "parameterized native insert-select");
            // With neither answer the provider still handles the copy.
            assertThatCode(() -> InsertMetamodel.checkCopiedForeignKey(sale, sale, mapping,
                    (entity, path) -> ForeignKeyLookup.Answer.UNKNOWN)).doesNotThrowAnyException();
        }
        ForeignKeyLookup oneNamed = (entity, path) -> path.startsWith("quoted")
                ? ForeignKeyLookup.Answer.UNKNOWN : ForeignKeyLookup.Answer.JOINS;
        assertThatThrownBy(() -> InsertMetamodel.checkCopiedForeignKey(sale, sale, mapping("code", "quoted"),
                oneNamed)).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1801));
        for (String unknown : List.of("local", "other")) {
            ForeignKeyLookup partial = (entity, path) -> path.startsWith(unknown)
                    ? ForeignKeyLookup.Answer.UNKNOWN : ForeignKeyLookup.Answer.LOCAL_COLUMN;
            assertThatCode(() -> InsertMetamodel.checkCopiedForeignKey(sale, sale, mapping("local", "other"),
                    partial)).doesNotThrowAnyException();
        }
    }

    /** A source of its own class, whose to-ones the provider may answer for apart from {@code Sale}'s. */
    static final class Archive {}

    @Test
    void ac_wrt_58_a_whole_embeddable_is_copied_where_no_answer_contradicts_that_its_to_ones_have_one_mapping() {
        var id = attribute("id", Map.of("isId", true, "getPersistentAttributeType",
                Attribute.PersistentAttributeType.BASIC));
        var unit = fake(EntityType.class, Map.of("getJavaType", Unit.class, "hasSingleIdAttribute", true,
                "getSingularAttributes", Set.of(id), "getAttribute", id));
        var spot = embeddable("spot", attribute("unit", Map.of("isAssociation", true, "getType", unit)));
        var sale = fake(EntityType.class, Map.of("getJavaType", Sale.class, "getAttribute", spot));
        var archive = fake(EntityType.class, Map.of("getJavaType", Archive.class, "getAttribute", spot));
        var local = ForeignKeyLookup.Answer.LOCAL_COLUMN;
        var parent = ForeignKeyLookup.Answer.PARENT_COLUMN;
        var joins = ForeignKeyLookup.Answer.JOINS;
        var unknown = ForeignKeyLookup.Answer.UNKNOWN;

        for (var same : List.of(List.of(local, parent), List.of(joins, joins), List.of(unknown, unknown),
                List.of(unknown, local), List.of(local, unknown))) {
            assertThatCode(() -> copySpot(sale, archive, same)).as("%s", same).doesNotThrowAnyException();
        }
        var joined = ForeignKeyLookup.Answer.TARGET_JOINED;
        for (var other : List.of(List.of(local, joined), List.of(joined, parent))) {
            assertThatThrownBy(() -> copySpot(sale, archive, other)).as("%s", other)
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1801))
                    .hasMessageContainingAll("always joins the target of "
                            + (other.get(0) == joined ? "Sale.spot.unit" : "Archive.spot.unit")
                            + ", or one inside its key", "parameterized native insert-select")
                    .hasMessageNotContaining("LEFT join");
        }
        // As by an override that only a mapping file declares
        for (var other : List.of(List.of(local, joins), List.of(joins, parent))) {
            assertThatThrownBy(() -> copySpot(sale, archive, other)).as("%s", other)
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1801))
                    .hasMessageContainingAll(other.get(0) == joins ? "Sale.spot.unit" : "Archive.spot.unit",
                            "joins to read the target id through", other.get(0) == local
                                    ? "LEFT join the source association and map Sale.spot.unit.id"
                                    : "parameterized native insert-select")
                    .hasMessageNotContaining("do not both identify");
        }
    }

    /** Checks a {@code map} of {@code spot} to itself, with {@code answers} for its target and its source. */
    private static void copySpot(EntityType<?> target, EntityType<?> source, List<ForeignKeyLookup.Answer> answers) {
        InsertMetamodel.checkCopiedForeignKey(target, source, mapping("spot", "spot"),
                (entity, path) -> answers.get(entity == Sale.class ? 0 : 1));
    }

    private static InsertDraft.Mapped mapping(String target, String source) {
        return new InsertDraft.Mapped(ColumnField.of(NewSale.class, ROOT, target, Unit.class),
                ColumnField.of(NewSale.class, ROOT, source, Unit.class));
    }

    /** The bound a provider reports for an id is all there is to go by where no class says what it stands for. */
    @Test
    void ac_wrt_57_a_to_one_takes_any_type_its_reported_id_type_is_assignable_from() {
        assertThatCode(() -> checkToOneType(Number.class, Long.class)).doesNotThrowAnyException();
        assertThatCode(() -> checkToOneType(Long.class, Number.class)).doesNotThrowAnyException();
        for (Class<?> wrong : List.of(String.class, Integer.class)) {
            assertThatThrownBy(() -> checkToOneType(Long.class, wrong))
                    .isInstanceOf(ModelQueryDefinitionException.class)
                    .hasMessage("MQ1001: NewSale.part: writes the to-one Sale.part by id, whose type is Long, not "
                            + wrong.getSimpleName());
        }
        assertThatThrownBy(() -> checkToOneType(Number.class, String.class))
                .isInstanceOf(ModelQueryDefinitionException.class).hasMessageContaining("whose type is Number, not");
    }

    /** Checks the to-one {@code part} as a {@code declared}, whose target's id the metamodel reports as another. */
    private static void checkToOneType(Class<?> reported, Class<?> declared) {
        var id = attribute("id", Map.of("isId", true));
        var part = attribute("part", Map.of("isAssociation", true, "getType", fake(EntityType.class, Map.of(
                "getIdType", fake(Type.class, Map.of("getJavaType", reported)), "hasSingleIdAttribute", true,
                "getSingularAttributes", Set.of(id), "getJavaType", Unit.class))));
        InsertMetamodel.checkToOneType(fake(EntityType.class, Map.of("getAttribute", part, "getJavaType", Sale.class)),
                ColumnField.of(NewSale.class, ROOT, "part", declared));
    }

    /** To-ones whose foreign keys do not have as many columns as their target's id has attributes. */
    static final class Keys {
        @JoinColumn(name = "pair_x", referencedColumnName = "x")
        @JoinColumn(name = "pair_y", referencedColumnName = "y")
        Object pair;

        @JoinColumn(name = "lot_code", referencedColumnName = "code")
        Object lotByCode;
    }

    @Test
    void ac_wrt_56_a_conflict_where_counts_a_to_one_by_its_foreign_keys_columns_not_by_its_targets_id()
            throws NoSuchFieldException {
        SingularAttribute<?, ?> id = attribute("id", Map.of("isId", true));
        var pair = attribute("pair", Map.of("isAssociation", true, "getType", target(id), "getJavaMember",
                Keys.class.getDeclaredField("pair")));
        var lotByCode = attribute("lotByCode", Map.of("isAssociation", true, "getType",
                target(attribute("a", Map.of("isId", true)), attribute("b", Map.of("isId", true))), "getJavaMember",
                Keys.class.getDeclaredField("lotByCode")));
        var attributes = Map.of("pair", pair, "lotByCode", lotByCode, "pairOnly", embeddable("pairOnly", pair),
                "lotOnly", embeddable("lotOnly", lotByCode), "both", embeddable("both", lotByCode, pair));
        var metamodel = fake(Metamodel.class, Map.of("entity", fake(EntityType.class, Map.of(
                "getSingularAttributes", Set.of(), "getAttribute",
                (Function<Object[], Object>) args -> attributes.get(args[0])))));

        Map.of("pair", List.of("pair_x", "pair_y"), "lotByCode", List.of("lotByCode"),
                "pairOnly", List.of("pair_x", "pair_y"), "lotOnly", List.of("lotOnly"),
                "both", List.of("both.lotByCode", "pair_x", "pair_y")).forEach((name, columns) -> {
                    var insert = upsert(BUYER, ID, u -> u.setNull(column(name))
                            .where(f -> f.isNotNull(column(name))));
                    assertThat(insert.conflictWhereReadsAssigned(metamodel, List.of(),
                            (owner, path) -> ForeignKeyLookup.Answer.UNKNOWN))
                            .containsExactly(entry(name, columns));
                });
    }

    private static SingularAttribute<?, ?> attribute(String name, Map<String, Object> answers) {
        var all = new HashMap<>(answers);
        all.put("getName", name);
        return fake(SingularAttribute.class, all);
    }

    private static EntityType<?> target(SingularAttribute<?, ?>... ids) {
        return fake(EntityType.class, Map.of("getSingularAttributes", Set.of(ids)));
    }

    private static SingularAttribute<?, ?> embeddable(String name, SingularAttribute<?, ?>... parts) {
        return attribute(name, Map.of("getType", fake(EmbeddableType.class, Map.of("getSingularAttributes",
                Set.of(parts), "getAttribute", (Function<Object[], Object>) args -> Stream.of(parts)
                        .filter(part -> part.getName().equals(args[0])).findFirst().orElseThrow()))));
    }

    /** The foreign key checks of a {@code doUpdate}, with a lookup that knows {@code answers} and no other path. */
    private static void checkForeignKeys(ColumnField<NewSale, Sale, ?> key,
            Function<ConflictUpdate<Sale, NewSale>, ConflictUpdate.Action<Sale, NewSale>> update,
            Map<String, ForeignKeyLookup.Answer> answers) {
        var buyer = key == ID ? BUYER : column(key.name());
        upsert(buyer, key, update).checkConflictForeignKeys(METAMODEL.entity(Sale.class),
                (entity, path) -> answers.getOrDefault(path, ForeignKeyLookup.Answer.UNKNOWN));
    }

    private static ModelUpdate<Sale, NewSale> update(ColumnField<NewSale, Sale, String> first,
            ColumnField<NewSale, Sale, String> second) {
        return ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(first, "b1").set(second, "b2").whereKey(1L)
                .build();
    }

    /** One row written with its buyer through {@code buyer}, upserted on {@code key}. */
    private static ModelInsert<Sale, NewSale> upsert(ColumnField<NewSale, Sale, String> buyer,
            ColumnField<NewSale, Sale, ?> key,
            Function<ConflictUpdate<Sale, NewSale>, ConflictUpdate.Action<Sale, NewSale>> update) {
        var columns = InsertColumns.<NewSale, Sale>of(ROOT).addKey(ID, NewSale::id).add(buyer, NewSale::buyer)
                .add(STATUS, NewSale::status);
        return ValuesInsert.builder(columns, Long.class, List.of(new NewSale(1L, "b1", "NEW"))).onConflict(key)
                .doUpdate(update).build();
    }
}
