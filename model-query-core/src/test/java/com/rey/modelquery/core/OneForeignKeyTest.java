package com.rey.modelquery.core;

import static com.rey.modelquery.core.ModelUpdateTest.fake;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import jakarta.persistence.metamodel.EmbeddableType;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.persistence.metamodel.Type;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * A to-one and its target's id, {@code buyer} and {@code buyer.code}, are one foreign key to the write checks that run
 * against the metamodel, at any depth of embeddables and for each component of a composite id, while any other path
 * below the to-one is another column (spec api/14 R-WRT-13, R-WRT-34, D-389, D-420).
 */
class OneForeignKeyTest {

    static final class Sale {}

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
        var buyerType = fake(EntityType.class, Map.of("getIdType", string, "hasSingleIdAttribute", true,
                "getSingularAttributes", Set.of(code), "getAttribute", plain));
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

        assertThat(insert.conflictWhereReadsAssigned(METAMODEL, List.of())).containsExactly(
                entry("buyer", List.of("buyer")), entry("status", List.of("status")));
    }

    @Test
    void ac_wrt_53_an_assignment_of_several_columns_counts_each_where_the_conflict_where_reads_any() {
        var insert = upsert(BUYER, ID, u -> u.setNull(column("part")).set(STATUS, "PAID")
                .where(f -> f.eq(column("part.id.b"), "b1")));

        assertThat(insert.conflictWhereReadsAssigned(METAMODEL, List.of())).containsExactly(
                entry("part", List.of("part.id.a", "part.id.b")));
    }

    @Test
    void ac_wrt_39_a_conflict_update_adds_no_write_assignment_on_an_attribute_of_an_embeddable_it_sets() {
        var insert = upsert(BUYER, ID, u -> u.setNull(column("place")));

        assertThat(insert.conflictUpdateAdds(List.of("place.city", "placed", "status")))
                .containsExactly("placed", "status");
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
