package com.rey.modelquery.tck.col;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.inheritance.CellEntities;
import com.rey.modelquery.tck.inheritance.GateEntities;
import com.rey.modelquery.tck.inheritance.VariantEntities;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.EntityManager;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.criteria.JoinType;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import org.assertj.core.api.SoftAssertions;
import org.hibernate.AnnotationException;
import org.hibernate.SessionFactory;
import org.hibernate.Version;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;

/**
 * The mapping gates and variants of AC-VND-18 through the executor and Hibernate's own renderer, on each line: a gated
 * hierarchy is {@code MQ4016} before any statement, a root restriction keeps only its visible rows, and each variant
 * runs its measured cells and refuses the ones its runs lacked.
 */
class TreatMappingVariantsTest {

    @TckTest
    void ac_vnd_18_composite_ids_and_null_or_not_null_discriminators_are_refused_before_any_statement(
            TckDatabase db) {
        for (var mapping : List.of(
                new Mapping<>("id-class", GateEntities.IdClassPayment.class, GateEntities.IdClassCard.class),
                new Mapping<>("embedded-id", GateEntities.EmbeddedPayment.class, GateEntities.EmbeddedCard.class),
                new Mapping<>("null", GateEntities.NullPayment.class, GateEntities.NullCard.class),
                new Mapping<>("not-null", GateEntities.NotNullPayment.class, GateEntities.NotNullCard.class)
                        .also(GateEntities.NotNullItem.class))) {
            assertGated(db, mapping);
        }
    }

    /** The count joins the path, so it asks the renderer about its treat, as {@code list} does (R-COL-35, D-407). */
    @TckTest
    void ac_exe_38_a_left_to_many_join_below_a_refused_treat_is_refused_by_every_count(TckDatabase db) {
        var notNull = new Mapping<>("not-null", GateEntities.NotNullPayment.class, GateEntities.NotNullCard.class)
                .also(GateEntities.NotNullItem.class);
        var unforced = new Mapping<>("unforced", GateEntities.UnforcedPayment.class, GateEntities.UnforcedCard.class)
                .also(GateEntities.UnforcedItem.class);
        TableField<?, ?> owner = TableField.join(notNull.root.treat(notNull.card), "owner", JoinType.LEFT);
        var soft = new SoftAssertions();
        assertCountsRefused(db, soft, notNull, Map.of(
                "items", TableField.join(notNull.root.treat(notNull.card), "items", JoinType.LEFT),
                // Only the subtype declares these items: Hibernate 6.6 joins them from the declared supertype.
                "owner.payment.items", TableField.join(TableField.join(owner, "payment", JoinType.LEFT), "items",
                        JoinType.LEFT)));
        assertCountsRefused(db, soft, unforced, Map.of(
                "items", TableField.join(unforced.root.treat(unforced.card), "items", JoinType.LEFT)));
        soft.assertAll();
    }

    /** A path through a foreign key that another subtype maps too is unmeasured, in a count as in {@code list}. */
    @TckTest
    void ac_exe_38_a_join_through_a_shared_foreign_key_below_a_treat_is_refused_by_every_count(TckDatabase db) {
        var mapping = sharedKey();
        TableField<?, ?> card = mapping.root.treat(mapping.card);
        var soft = new SoftAssertions();
        assertCountsRefused(db, soft, mapping, Map.of(
                "LEFT owner.items", TableField.join(TableField.join(card, "owner", JoinType.LEFT), "items",
                        JoinType.LEFT),
                "INNER owner", TableField.join(card, "owner", JoinType.INNER)));
        soft.assertAll();
    }

    @TckTest
    void ac_exe_38_a_join_through_an_unshared_foreign_key_below_a_treat_counts_as_listed(TckDatabase db) {
        var mapping = sharedKey();
        TableField<?, ?> card = mapping.root.treat(mapping.card);
        var tables = Map.of(
                "LEFT issuer.items", TableField.join(TableField.join(card, "issuer", JoinType.LEFT), "items",
                        JoinType.LEFT),
                "INNER issuer", TableField.join(card, "issuer", JoinType.INNER),
                "INNER issuer.items", TableField.join(TableField.join(card, "issuer", JoinType.INNER), "items",
                        JoinType.INNER));
        // Two cards of one issuer with two items, a card without an issuer and a bank transfer.
        var rows = Map.of("LEFT issuer.items", 6, "INNER issuer", 2, "INNER issuer.items", 4);
        var soft = new SoftAssertions();
        try (SessionFactory schema = mapping.schema(db)) {
            schema.inTransaction(em -> {
                var issuer = new GateEntities.SharedKeyParty();
                issuer.id = 1L;
                issuer.label = "p";
                em.persist(issuer);
                for (long id = 1; id <= 2; id++) {
                    var item = new GateEntities.SharedKeyItem();
                    item.id = id;
                    item.label = "i" + id;
                    item.party = issuer;
                    em.persist(item);
                    var row = (GateEntities.SharedKeyCard) mapping.row(mapping.card, id, "s", null);
                    row.issuer = issuer;
                    em.persist(row);
                }
                em.persist(mapping.row(mapping.card, 3, "s", null));
                em.persist(mapping.row(mapping.others.get(0), 4, "s", null));
            });
            mapping.serving(db, executor -> tables.forEach((path, table) ->
                    mapping.labels(table).forEach((read, query) -> soft.check(() ->
                            assertCounts(executor, query, rows.get(path), path + " " + read)))));
        }
        soft.assertAll();
    }

    /**
     * A join of a one-to-one that maps no column is on the id, which a row of any type has. The treat restricts it
     * where the join is the treat's own, so it gives the rows SQL gives. Inside an embeddable it is not restricted,
     * and it gives them only when its foreign key refers to the subtype itself ({@code holder}), or on
     * {@code JOINED}, where the id is the subtype's table's; the others are refused (D-407).
     */
    @TckTest
    void ac_exe_38_a_path_through_a_one_to_one_that_maps_no_column_reads_as_sql_or_is_refused(TckDatabase db) {
        for (InheritanceType strategy : InheritanceType.values()) {
            var mapping = new Mapping<>("inverse " + strategy, GateEntities.InversePayment.class,
                    GateEntities.InverseCard.class, GateEntities.InverseBank.class, GateEntities.InverseGold.class)
                            .also(GateEntities.InverseHolder.class).also(GateEntities.InverseItem.class).as(strategy);
            TableField<?, ?> card = mapping.root.treat(mapping.card);
            TableField<?, ?> gold = mapping.root.treat(GateEntities.InverseGold.class);
            boolean single = strategy == InheritanceType.SINGLE_TABLE;
            boolean joined = strategy == InheritanceType.JOINED;
            var right = new ArrayList<NativePath>();
            var wrong = new ArrayList<NativePath>();
            for (var one : Map.of("holder", "h.card_id", "guest", "h.payment_id", "twin", "h.id").entrySet()) {
                for (JoinType type : List.of(JoinType.LEFT, JoinType.INNER)) {
                    String name = strategy + " " + type + " " + one.getKey();
                    if (single || joined) {
                        inverse(right, name, TableField.join(card, one.getKey(), type), type, one.getValue());
                    }
                    if (!"twin".equals(one.getKey())) {
                        inverse(joined || single && "holder".equals(one.getKey()) ? right : wrong, name + " in links",
                                TableField.join(TableField.join(card, "links", type), one.getKey(), type), type,
                                one.getValue());
                        inverse(wrong, name + " in the links of a supertype", TableField.join(TableField.join(gold,
                                "links", type), one.getKey(), type), type, one.getValue());
                    }
                }
            }
            assertPathsRefused(db, mapping, wrong);
            if (single || joined) {
                assertReadsAsSql(db, mapping, payments(strategy, "GateInverse", "", "Card", "Gold"), right,
                        TreatMappingVariantsTest::holders);
            }
        }
    }

    /** The same for the one-to-ones of an embeddable that share the id, one by a column of its own (D-407). */
    @TckTest
    void ac_exe_38_a_path_through_an_embeddable_s_shared_id_reads_as_sql_or_is_refused(TckDatabase db) {
        for (InheritanceType strategy : Version.getVersionString().startsWith("7.") ? InheritanceType.values()
                : new InheritanceType[] {InheritanceType.SINGLE_TABLE}) {
            var mapping = new Mapping<>("keys " + strategy, GateEntities.InversePayment.class,
                    GateEntities.InverseSilver.class, GateEntities.InverseBank.class, GateEntities.InverseCard.class)
                            .also(GateEntities.InverseHolder.class).also(GateEntities.InverseItem.class).as(strategy);
            var paths = new ArrayList<NativePath>();
            for (String one : List.of("twin", "self")) {
                for (JoinType type : List.of(JoinType.LEFT, JoinType.INNER)) {
                    inverse(paths, strategy + " " + type + " " + one, TableField.join(TableField.join(
                            mapping.root.treat(mapping.card), "keys", type), one, type), type, "h.id");
                }
            }
            if (strategy == InheritanceType.JOINED) {
                assertReadsAsSql(db, mapping, payments(strategy, "GateInverse", "", "Silver"), paths, em -> {
                    holders(em);
                    var silver = new GateEntities.InverseSilver();
                    silver.id = 6L;
                    silver.status = "s6";
                    em.persist(silver);
                    var holder = new GateEntities.InverseHolder();
                    holder.id = 6L;
                    holder.label = "l6";
                    em.persist(holder);
                });
            } else {
                assertPathsRefused(db, mapping, paths);
            }
        }
    }

    /** Two cards, two bank transfers and a payment, and a holder of each kind with two items, whatever its type. */
    private static void holders(EntityManager em) {
        for (long id = 1; id <= 5; id++) {
            var row = id <= 2 ? new GateEntities.InverseCard() : id <= 4 ? new GateEntities.InverseBank()
                    : new GateEntities.InversePayment();
            row.id = id;
            row.status = "s" + id;
            em.persist(row);
        }
        for (long id = 1; id <= 5; id++) {
            var each = new GateEntities.InverseHolder();
            each.id = id;
            each.label = "l" + id;
            each.card = id == 1 ? em.find(GateEntities.InverseCard.class, 1L) : null;
            each.bank = id == 2 ? em.find(GateEntities.InverseBank.class, 3L) : null;
            each.payment = id == 3 ? em.find(GateEntities.InversePayment.class, 1L)
                    : id == 4 ? em.find(GateEntities.InversePayment.class, 3L)
                    : id == 5 ? em.find(GateEntities.InversePayment.class, 5L) : null;
            em.persist(each);
            for (long n = 1; n <= 2; n++) {
                var item = new GateEntities.InverseItem();
                item.id = id * 10 + n;
                item.label = "l" + item.id;
                item.holder = each;
                em.persist(item);
            }
        }
    }

    /** The path of a holder that {@code key} joins on a card's id, and of its items. */
    private static void inverse(List<NativePath> paths, String name, TableField<?, ?> holder, JoinType type,
            String key) {
        String join = " " + type + " join GateInverseHolder h on " + key + " = p.card";
        paths.add(new NativePath(name, holder, "label", join, "h.label", true));
        paths.add(new NativePath(name + ".items", TableField.join(holder, "items", type), "label", join + " " + type
                + " join GateInverseItem i on i.holder_id = h.id", "i.label", false));
    }

    /**
     * Hibernate restricts to the subtype no read below an embeddable, so one gives the rows SQL gives only where every
     * other row has null: in a column the treated subtype adds and no other maps, or in its own table. The rest are
     * refused, and all on {@code TABLE_PER_CLASS}, whose statement the preflight can't check (D-407).
     */
    @TckTest
    void ac_exe_38_a_path_through_an_embeddable_reads_as_sql_or_is_refused(TckDatabase db) {
        for (InheritanceType strategy : InheritanceType.values()) {
            var mapping = address(strategy);
            TableField<?, ?> card = mapping.root.treat(mapping.card);
            TableField<?, ?> gold = mapping.root.treat(GateEntities.AddressGold.class);
            var right = new ArrayList<NativePath>();
            var wrong = new ArrayList<NativePath>();
            for (JoinType type : List.of(JoinType.LEFT, JoinType.INNER)) {
                String name = strategy + " " + type + " ";
                var unshared = strategy == InheritanceType.TABLE_PER_CLASS ? wrong : right;
                var shared = strategy == InheritanceType.JOINED ? right : wrong;
                // A join of the embeddable goes through no column: its columns are the payment's own.
                var address = TableField.join(card, "address", type);
                unshared.add(new NativePath(name + "address.zip", address, "zip", "", "p.zip", true));
                country(unshared, name + "address.country", address, "country", type, "p.country_id");
                shared.add(new NativePath(name + "address.city", address, "city", "", "p.city", true));
                country(shared, name + "address.region", address, "region", type, "p.region_id");
                shared.add(new NativePath(name + "address.items", TableField.join(address, "items", type), "label",
                        " " + type + " join GateAddressItem i on i.payment_id = p.card", "i.label", false));
                // The rows below the embeddable of a supertype are its own, whatever their type.
                var place = TableField.join(card, "place", type);
                wrong.add(new NativePath(name + "place.street", place, "street", "", "", true));
                country(wrong, name + "place.land", place, "land", type, "");
                var golden = TableField.join(gold, "address", type);
                wrong.add(new NativePath(name + "gold address.zip", golden, "zip", "", "", true));
                country(wrong, name + "gold address.country", golden, "country", type, "");
                wrong.add(new NativePath(name + "gold address.items", TableField.join(golden, "items", type), "label",
                        "", "", false));
            }
            (strategy == InheritanceType.TABLE_PER_CLASS ? wrong : right)
                    .add(new NativePath(strategy + " address.zip", card, "address.zip", "", "p.zip", true));
            wrong.add(new NativePath(strategy + " place.street", card, "place.street", "", "", true));
            assertPathsRefused(db, mapping, wrong);
            if (!right.isEmpty()) {
                assertReadsAsSql(db, mapping, payments(strategy, "GateAddress",
                        ", city, zip, country_id, region_id", "Card", "Gold"), right,
                        TreatMappingVariantsTest::addresses);
            }
        }
    }

    /** The path of the country that {@code key} joins, and of its items. */
    private static void country(List<NativePath> paths, String name, TableField<?, ?> embeddable, String attribute,
            JoinType type, String key) {
        var country = TableField.join(embeddable, attribute, type);
        String join = " " + type + " join GateAddressCountry c on c.id = " + key;
        paths.add(new NativePath(name, country, "label", join, "c.label", true));
        paths.add(new NativePath(name + ".items", TableField.join(country, "items", type), "label", join + " " + type
                + " join GateAddressItem i on i.country_id = c.id", "i.label", false));
    }

    /**
     * Every payment of a {@code SINGLE_TABLE} or {@code JOINED} hierarchy, with the {@code columns} the subtype adds,
     * null on another type's row, and with its id as {@code card} when it is one of the {@code subtypes}, of which
     * the first declares the columns.
     */
    private static String payments(InheritanceType strategy, String entity, String columns, String... subtypes) {
        String cards = strategy == InheritanceType.JOINED ? "select id" + columns + " from " + entity + subtypes[0]
                : "select id" + columns + " from " + entity + "Payment where dtype in ('" + entity
                        + String.join("', '" + entity, subtypes) + "')";
        return "(select x.id, x.status, c.id card" + columns.replace(", ", ", c.") + " from " + entity
                + "Payment x left join (" + cards + ") c on c.id = x.id)";
    }

    /**
     * Three cards, one without an address, a bank transfer, a payment and a gold card, each with a place, and a
     * country and two items of each row's id.
     */
    private static void addresses(EntityManager em) {
        for (long id = 1; id <= 6; id++) {
            var country = new GateEntities.AddressCountry();
            country.id = id;
            country.label = "l" + id;
            em.persist(country);
            GateEntities.AddressPayment row = switch ((int) id) {
                case 4 -> new GateEntities.AddressBank();
                case 5 -> new GateEntities.AddressPayment();
                case 6 -> new GateEntities.AddressGold();
                default -> new GateEntities.AddressCard();
            };
            row.id = id;
            row.status = "s" + id;
            row.place = new GateEntities.Place();
            row.place.street = "l" + id;
            row.place.land = country;
            if (row instanceof GateEntities.AddressCard each && id != 3) {
                each.address = new GateEntities.Address();
                each.address.city = "l" + id;
                each.address.zip = "l" + id;
                each.address.country = id == 2 ? em.find(GateEntities.AddressCountry.class, 1L) : country;
                each.address.region = country;
            }
            if (row instanceof GateEntities.AddressBank each) {
                each.city = "l1";
                each.region = em.find(GateEntities.AddressCountry.class, 1L);
            }
            em.persist(row);
            for (long n = 1; n <= 2; n++) {
                var item = new GateEntities.AddressItem();
                item.id = id * 10 + n;
                item.label = "l" + item.id;
                item.country = country;
                item.payment = row;
                em.persist(item);
            }
        }
    }

    private static Mapping<GateEntities.AddressPayment, GateEntities.AddressCard> address(
            InheritanceType strategy) {
        return new Mapping<>("address " + strategy, GateEntities.AddressPayment.class, GateEntities.AddressCard.class,
                GateEntities.AddressBank.class, GateEntities.AddressGold.class)
                        .also(GateEntities.AddressCountry.class).also(GateEntities.AddressItem.class).as(strategy);
    }

    /**
     * An {@code INNER} join changes the count, which so refuses it as {@code list} does, where the renderer can't read
     * the columns it goes through: of a to-one whose embeddable also holds a formula, and of one that only a deeper
     * subtype declares, which 6.6 would join from the treated type (R-VND-26, D-407).
     */
    @TckTest
    void ac_exe_38_an_inner_join_beside_a_formula_or_of_a_deeper_subtype_is_counted_as_listed(TckDatabase db) {
        var mapping = new Mapping<>("loud", GateEntities.LoudPayment.class, GateEntities.LoudCard.class,
                GateEntities.LoudGold.class).also(GateEntities.AddressCountry.class)
                        .also(GateEntities.AddressItem.class).also(GateEntities.AddressPayment.class);
        TableField<?, ?> card = mapping.root.treat(mapping.card);
        var soft = new SoftAssertions();
        assertCountsRefused(db, soft, mapping, Map.of(
                "INNER address.country", TableField.join(TableField.join(card, "address", JoinType.INNER), "country",
                        JoinType.INNER),
                "INNER issuer", TableField.join(card, "issuer", JoinType.INNER)));
        soft.assertAll();
    }

    /** Two subtypes below the treat map {@code owner} to different entities: 6.6 joins the one it finds first. */
    @TckTest
    void ac_exe_38_a_join_through_an_attribute_two_deeper_subtypes_map_differently_is_refused(TckDatabase db) {
        var mapping = new Mapping<>("conflict", GateEntities.ConflictPayment.class, GateEntities.ConflictCard.class,
                GateEntities.ConflictMid.class, GateEntities.ConflictGold.class, GateEntities.ConflictSilver.class)
                        .also(GateEntities.ConflictParty.class).also(GateEntities.ConflictFirm.class)
                        .also(GateEntities.ConflictItem.class);
        TableField<?, ?> card = mapping.root.treat(mapping.card);
        var soft = new SoftAssertions();
        assertCountsRefused(db, soft, mapping, Map.of(
                "INNER owner", TableField.join(card, "owner", JoinType.INNER),
                "LEFT owner.items", TableField.join(TableField.join(card, "owner", JoinType.LEFT), "items",
                        JoinType.LEFT)));
        // By name, as for list: not by the preflight, which an offline dry run skips.
        try (SessionFactory schema = mapping.schema(db)) {
            mapping.serving(db, executor -> mapping.labels(TableField.join(card, "owner", JoinType.INNER))
                    .forEach((read, query) -> {
                        soft.assertThatThrownBy(() -> executor.count(query)).as(read)
                                .hasMessageContaining("ConflictCard.owner maps no column");
                        soft.assertThatThrownBy(() -> executor.list(query, Limit.of(5))).as(read)
                                .hasMessageContaining("ConflictCard.owner maps no column");
                    }));
        }
        soft.assertAll();
    }

    /**
     * Two deeper subtypes each declare an {@code owner}, of one entity, on a foreign key of their own, or an inverse
     * side: a join reads one of the two only, so it is refused by name, not by the preflight, which an offline dry run
     * skips, and which lets the inverse side pass. What one deeper entity declares is one attribute, and reads as SQL
     * where Hibernate finds it from the declared type, on 6.6, unless a row of another type has its key too. From a
     * mapped superclass it is one as well, on a column for each entity, so 6.6 refuses to translate it (D-407).
     */
    @TckTest
    void ac_exe_38_a_join_through_an_attribute_two_deeper_subtypes_declare_is_refused(TckDatabase db) {
        boolean seven = Version.getVersionString().startsWith("7.");
        for (InheritanceType strategy : List.of(InheritanceType.JOINED, InheritanceType.TABLE_PER_CLASS)) {
            var mapping = new Mapping<>("owner " + strategy, GateEntities.OwnerPayment.class,
                    GateEntities.OwnerCard.class, GateEntities.OwnerMid.class, GateEntities.OwnerGold.class,
                    GateEntities.OwnerSilver.class).also(GateEntities.OwnerParty.class)
                            .also(GateEntities.OwnerVip.class).as(strategy);
            var held = new Mapping<>("held " + strategy, GateEntities.HeldPayment.class, GateEntities.HeldCard.class,
                    GateEntities.HeldMid.class, GateEntities.HeldGold.class, GateEntities.HeldSilver.class)
                            .also(GateEntities.HeldParty.class).as(strategy);
            var conflicts = new ArrayList<NativePath>();
            var agents = new ArrayList<NativePath>();
            for (JoinType type : List.of(JoinType.LEFT, JoinType.INNER)) {
                String name = strategy + " " + type + " ";
                for (String attribute : List.of("owner", "guest", "guests")) {
                    conflicts.add(new NativePath(name + attribute, TableField.join(mapping.root.treat(mapping.card),
                            attribute, type), "label", "", "", !"guests".equals(attribute)));
                }
                // On the union of TABLE_PER_CLASS a card that has no host has the id, and a silver one the column.
                for (var one : Map.of("agent", "o.id = p.agent_id", "host", "o.payment_id = p.mid", "broker",
                        "o.id = p.broker_id").entrySet()) {
                    (strategy == InheritanceType.JOINED || "agent".equals(one.getKey()) ? agents : conflicts)
                            .add(new NativePath(name + one.getKey(), TableField.join(mapping.root.treat(mapping.card),
                                    one.getKey(), type), "label", " " + type + " join GateOwnerParty o on "
                                    + one.getValue(), "o.label", true));
                }
            }
            assertPathsRefused(db, mapping, conflicts);
            try (SessionFactory schema = mapping.schema(db)) {
                mapping.serving(db, executor -> {
                    for (String attribute : List.of("owner", "agent")) {
                        // The treat of a join needs its declared type, which has no such attribute.
                        @SuppressWarnings("unchecked")
                        var party = (TableField<?, GateEntities.OwnerParty>) (TableField<?, ?>) TableField.join(
                                mapping.root.treat(mapping.card), attribute, JoinType.LEFT);
                        var query = mapping.labels(party.treat(GateEntities.OwnerVip.class)).get("selected");
                        assertUnknown(() -> executor.list(query, Limit.of(5)));
                    }
                    if (seven) {
                        agents.forEach(path -> mapping.labels(path.table).values().forEach(query -> {
                            assertUnknown(() -> executor.list(query, Limit.of(5)));
                            assertUnknown(() -> executor.count(query));
                        }));
                    }
                });
            }
            if (!seven) {
                assertReadsAsSql(db, mapping, agents(strategy), agents, TreatMappingVariantsTest::agents);
            }
            try (SessionFactory schema = held.schema(db)) {
                held.serving(db, executor -> held.labels(TableField.join(held.root.treat(held.card), "owner",
                        JoinType.INNER)).forEach((read, query) -> {
                            for (Runnable action : List.<Runnable>of(() -> executor.list(query, Limit.of(5)),
                                    () -> executor.count(query))) {
                                // On the union the two share the column, which the check refuses on either line.
                                if (seven && strategy == InheritanceType.JOINED) {
                                    assertUnknown(action);
                                } else {
                                    assertRefused(action, held.name + " " + read);
                                }
                            }
                        }));
            }
        }
    }

    /** Every payment with its agent and broker, and its id as {@code mid} when it is of the type that has an agent. */
    private static String agents(InheritanceType strategy) {
        String all = "select id, status from GateOwnerPayment";
        String mids = "select id, agent_id from GateOwnerMid";
        if (strategy == InheritanceType.TABLE_PER_CLASS) {
            for (String type : List.of("Card", "Mid", "Gold", "Silver")) {
                all += " union all select id, status from GateOwner" + type;
            }
            mids += " union all select id, agent_id from GateOwnerGold union all select id, agent_id from "
                    + "GateOwnerSilver";
        }
        return "(select x.id, x.status, m.agent_id, m.id mid, g.broker_id from (" + all + ") x left join (" + mids
                + ") m on m.id = x.id left join GateOwnerGold g on g.id = x.id)";
    }

    /** One payment of each type, of which each has a party to itself, by whichever attributes it has. */
    private static void agents(EntityManager em) {
        for (long id = 1; id <= 5; id++) {
            var party = new GateEntities.OwnerParty();
            party.id = id;
            party.label = "l" + id;
            em.persist(party);
            GateEntities.OwnerPayment row = switch ((int) id) {
                case 1 -> new GateEntities.OwnerGold();
                case 2 -> new GateEntities.OwnerSilver();
                case 3 -> new GateEntities.OwnerMid();
                case 4 -> new GateEntities.OwnerCard();
                default -> new GateEntities.OwnerPayment();
            };
            row.id = id;
            row.status = "s" + id;
            if (row instanceof GateEntities.OwnerMid each) {
                each.agent = party;
            }
            if (row instanceof GateEntities.OwnerGold each) {
                each.broker = party;
            }
            if (row instanceof GateEntities.OwnerSilver each) {
                each.seller = party;
            }
            em.persist(row);
            party.payment = row;
        }
    }

    /**
     * A path below the treat and the same read in SQL: its joins from {@code p}, the payment, and its value.
     * {@code toOne} when a filter reads it through no to-many join.
     */
    private record NativePath(String name, TableField<?, ?> table, String attribute, String joins, String value,
            boolean toOne) {}

    /** Selects, orders by, filters on and tests each path, in {@code list}, every count and a source body. */
    private static <P, C extends P> void assertReadsAsSql(TckDatabase db, Mapping<P, C> mapping,
            String payments, List<NativePath> paths, Consumer<EntityManager> rows) {
        var soft = new SoftAssertions();
        try (SessionFactory schema = mapping.schema(db)) {
            schema.inTransaction(rows::accept);
            schema.inSession(em -> mapping.serving(db, executor -> {
                for (var path : paths) {
                    var label = ColumnField.of(String.class, path.table, path.attribute, String.class);
                    String from = " from " + payments + " p" + path.joins;
                    var selected = ModelQuery.builder(mapping.root, row -> row.get(mapping.id) + ":" + row.get(label))
                            .select(SelectSet.of(mapping.id, label)).primaryKey(PrimaryKey.of(mapping.id)).build();
                    var ordered = ModelQuery.builder(mapping.root, row -> "" + row.get(mapping.id))
                            .select(SelectSet.of(mapping.id)).primaryKey(PrimaryKey.of(mapping.id))
                            .orderBy(label.asc()).build();
                    assertRows(soft, executor, selected, sql(em, "select p.id, " + path.value + from),
                            path.name + " selected");
                    assertRows(soft, executor, ordered, sql(em, "select p.id" + from), path.name + " ordered");
                    if (!path.toOne) {
                        // The sub-query holds the whole path, so SQL's is the rows of the joins written out.
                        String existing = "select p.id" + from + " where " + path.value + " = 'l11'";
                        assertRows(soft, executor, filtered(mapping, f -> f.exists(path.table, e -> e.eq(label,
                                "l11"))), sql(em, "select p.id from " + payments + " p where p.id in (" + existing
                                        + ")"),
                                path.name + " exists");
                        assertRows(soft, executor, filtered(mapping, f -> f.not(n -> n.exists(path.table,
                                e -> e.eq(label, "l11")))), sql(em, "select p.id from " + payments
                                + " p where p.id not in (" + existing + ")"), path.name + " not exists");
                        continue;
                    }
                    var filters = new LinkedHashMap<String, UnaryOperator<Filters<String>>>();
                    filters.put(" = 'l1'", f -> f.eq(label, "l1"));
                    filters.put(" is null", f -> f.isNull(label));
                    filters.put(" is not null", f -> f.not(n -> n.isNull(label)));
                    filters.put(" <> 'l1' or " + path.value + " is null", f -> f.ne(label, "l1"));
                    filters.put(" <> 'l1'", f -> f.not(n -> n.eq(label, "l1")));
                    filters.put(" = 'l1' or p.status = 's3'", f -> f.or(a -> a.eq(label, "l1"),
                            b -> b.eq(mapping.status, "s3")));
                    // A filter's join under an or is LEFT, whatever the path declares (R-FLT-10).
                    filters.forEach((where, filter) -> assertRows(soft, executor, filtered(mapping, filter),
                            sql(em, "select p.id" + (where.contains("p.status") ? from.replace("INNER", "LEFT") : from)
                                    + " where " + path.value + where), path.name + where));
                    var bodyId = ColumnField.of(Body.class, mapping.root, "id", Long.class).named("id");
                    var bodyLabel = ColumnField.of(Body.class, path.table, path.attribute, String.class)
                            .named("label");
                    assertRows(soft, executor, body(mapping.root, bodyId, bodyLabel), sql(em, "select p.id, "
                            + path.value + from), path.name + " in a source body");
                }
            }));
        }
        soft.assertAll();
    }

    /**
     * Every read of each path, in {@code list}, {@code count} and a page of each count mode, is {@code MQ4016} before
     * any statement, and by the check of the treats, not the preflight, which an offline dry run skips.
     */
    private static <P, C extends P> void assertPathsRefused(TckDatabase db, Mapping<P, C> mapping,
            List<NativePath> paths) {
        var soft = new SoftAssertions();
        try (SessionFactory schema = mapping.schema(db)) {
            soft.assertThat(statements(db, ds -> mapping.serving(ds, executor -> {
                for (var path : paths) {
                    var label = ColumnField.of(String.class, path.table, path.attribute, String.class);
                    var reads = new LinkedHashMap<String, ModelQuery<P, ?, String>>();
                    reads.put("selected", ModelQuery.builder(mapping.root, row -> row.get(label))
                            .select(SelectSet.of(mapping.id, label)).primaryKey(PrimaryKey.of(mapping.id)).build());
                    reads.put("ordered", ModelQuery.builder(mapping.root, row -> "" + row.get(mapping.id))
                            .select(SelectSet.of(mapping.id)).primaryKey(PrimaryKey.of(mapping.id))
                            .orderBy(label.asc()).build());
                    reads.put("exists", filtered(mapping, f -> f.exists(path.table, e -> e.eq(label, "l1"))));
                    if (path.toOne) {
                        reads.put("filtered", filtered(mapping, f -> f.eq(label, "l1")));
                        reads.put("not filtered", filtered(mapping, f -> f.not(n -> n.isNull(label))));
                        reads.put("in a source body", body(mapping.root,
                                ColumnField.of(Body.class, mapping.root, "id", Long.class).named("id"),
                                ColumnField.of(Body.class, path.table, path.attribute, String.class).named("label")));
                    }
                    reads.forEach((read, query) -> {
                        // A count drops the selection and the order, with the joins that change no row.
                        boolean counted = !"selected".equals(read) && !"ordered".equals(read) || !path.toOne
                                || path.name.contains("INNER") && "label".equals(path.attribute);
                        var actions = new LinkedHashMap<String, Runnable>();
                        actions.put("list", () -> executor.list(query, Limit.of(5)));
                        for (CountMode mode : CountMode.values()) {
                            actions.put("page " + mode, () -> executor.page(query, PageSpec.of(0, 5), mode));
                        }
                        if (counted) {
                            actions.put("count", () -> executor.count(query));
                        } else {
                            actions.remove("page " + CountMode.ONLY_COUNT);
                        }
                        actions.forEach((name, action) -> soft.assertThatThrownBy(action::run)
                                .as(path.name + " " + read + " " + name)
                                .isExactlyInstanceOf(ModelQueryConfigurationException.class)
                                .hasMessageStartingWith("MQ4016").hasMessageNotContaining("the preflight refuses"));
                    });
                }
            }))).isEmpty();
        }
        soft.assertAll();
    }

    /** The vocabulary of a source body. */
    private static final class Body {}

    private static <P, C extends P> ModelQuery<P, ?, String> filtered(Mapping<P, C> mapping,
            UnaryOperator<Filters<String>> where) {
        return ModelQuery.builder(mapping.root, row -> "" + row.get(mapping.id)).select(SelectSet.of(mapping.id))
                .primaryKey(PrimaryKey.of(mapping.id)).where(where).build();
    }

    /** Reads {@code id} and {@code label} over a source body that selects them. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <P> ModelQuery<P, ?, String> body(TableField<P, P> payments, ColumnField<Body, ?, Long> id,
            ColumnField<Body, ?, String> label) {
        var root = TableField.source(Body.class);
        var outerId = ColumnField.over(String.class, root, id);
        var outerLabel = ColumnField.over(String.class, root, label);
        var body = SourceQuery.builder(Body.class, payments, SelectSet.of(id, label), PrimaryKey.of(id)).build();
        return (ModelQuery) ModelQuery.builder(root, row -> row.get(outerId) + ":" + row.get(outerLabel), body)
                .select(SelectSet.of(outerId, outerLabel)).primaryKey(PrimaryKey.of(outerId)).build();
    }

    private static List<String> sql(EntityManager em, String sql) {
        return ((List<?>) em.createNativeQuery(sql).getResultList()).stream().map(row -> row instanceof Object[] each
                ? ((Number) each[0]).longValue() + ":" + each[1] : "" + ((Number) row).longValue()).toList();
    }

    private static <P> void assertRows(SoftAssertions soft, ModelQueryExecutor<P> executor,
            ModelQuery<P, ?, String> query, List<String> rows, String shape) {
        soft.check(() -> assertThat(executor.list(query, Limit.unlimited())).as(shape + " list")
                .containsExactlyInAnyOrderElementsOf(rows));
        soft.check(() -> assertThat(executor.count(query)).as(shape + " count").isEqualTo(rows.size()));
        for (CountMode mode : List.of(CountMode.COUNT, CountMode.INLINE_COUNT, CountMode.ONLY_COUNT)) {
            soft.check(() -> assertThat(executor.page(query, PageSpec.of(0, 1), mode).total()).as(shape + " " + mode)
                    .hasValue(rows.size()));
        }
    }

    /** Hibernate 6.6 joins a subtype's attribute from the declared type, 7.4 refuses it: a count is as {@code list}. */
    @TckTest
    void ac_exe_38_a_path_through_a_subtype_s_attribute_below_a_treat_counts_as_listed(TckDatabase db) {
        var mapping = new Mapping<>("single-table", CellEntities.StPayment.class, CellEntities.StCard.class,
                CellEntities.StBank.class).also(CellEntities.StHolder.class);
        TableField<?, ?> payment = TableField.join(TableField.join(mapping.root.treat(mapping.card), "owner",
                JoinType.LEFT), "payment", JoinType.LEFT);
        var status = ColumnField.of(String.class, TableField.join(TableField.join(payment, "owner", JoinType.LEFT),
                "card", JoinType.LEFT), "status", String.class);
        var holder = ColumnField.of(String.class, TableField.join(payment, "holders", JoinType.LEFT), "id",
                Long.class);
        var toOnes = ModelQuery.builder(mapping.root, row -> row.get(mapping.id) + ":" + row.get(status))
                .select(SelectSet.of(mapping.id, status)).primaryKey(PrimaryKey.of(mapping.id)).build();
        var toMany = ModelQuery.builder(mapping.root, row -> row.get(mapping.id) + ":" + row.get(holder))
                .select(SelectSet.of(mapping.id, holder)).build();
        try (SessionFactory schema = mapping.schema(db)) {
            schema.inTransaction(em -> {
                var card = (CellEntities.StCard) mapping.row(mapping.card, 2, "s2", null);
                em.persist(mapping.row(mapping.payment, 1, "s1", null));
                em.persist(card);
                for (long id = 1; id <= 2; id++) {
                    var each = new CellEntities.StHolder();
                    each.id = id;
                    each.payment = card;
                    each.card = card;
                    em.persist(each);
                    card.owner = each;
                }
            });
            mapping.serving(db, executor -> {
                if (Version.getVersionString().startsWith("7.")) {
                    for (var query : List.of(toOnes, toMany)) {
                        assertUnknown(() -> executor.list(query, Limit.of(5)));
                        assertUnknown(() -> executor.count(query));
                    }
                    return;
                }
                assertCounts(executor, toOnes, 2, "to-ones");
                assertThat(executor.list(toMany, Limit.unlimited())).hasSize(3);
                assertThat(executor.count(toMany)).isEqualTo(3);
            });
        }
    }

    /** The check of the treats resolves no such attribute, and leaves it to the build to say so (D-407). */
    @TckTest
    void ac_exe_38_a_misspelt_path_below_a_treat_is_mq1002_from_a_count(TckDatabase db) {
        assertMisspelt(db, new Mapping<>("single-table", CellEntities.StPayment.class, CellEntities.StCard.class,
                CellEntities.StBank.class).also(CellEntities.StHolder.class));
        assertMisspelt(db, new Mapping<>("joined", CellEntities.JdPayment.class, CellEntities.JdCard.class,
                CellEntities.JdBank.class).also(CellEntities.JdHolder.class));
    }

    private static <P, C extends P> void assertMisspelt(TckDatabase db, Mapping<P, C> mapping) {
        TableField<?, ?> card = mapping.root.treat(mapping.card);
        @SuppressWarnings("unchecked")
        var misspelt = (TableField<?, P>) (TableField<?, ?>) TableField.join(card, "ownr", JoinType.LEFT);
        var tables = List.of(TableField.join(misspelt, "address", JoinType.LEFT),
                TableField.join(TableField.join(card, "owner", JoinType.LEFT), "adress", JoinType.LEFT),
                TableField.join(misspelt.treat(mapping.card), "holders", JoinType.LEFT));
        try (SessionFactory schema = mapping.schema(db)) {
            for (var table : tables) {
                assertThat(statements(db, ds -> mapping.serving(ds, executor -> mapping.labels(table).values()
                        .forEach(query -> assertUnknown(() -> executor.count(query)))))).isEmpty();
            }
        }
    }

    private static Mapping<GateEntities.SharedKeyPayment, GateEntities.SharedKeyCard> sharedKey() {
        return new Mapping<>("shared-key", GateEntities.SharedKeyPayment.class, GateEntities.SharedKeyCard.class,
                GateEntities.SharedKeyBank.class).also(GateEntities.SharedKeyParty.class)
                        .also(GateEntities.SharedKeyItem.class);
    }

    /** {@code list}, {@code count} and a page of each count mode are {@code MQ4016} before any statement. */
    private static <P, C extends P> void assertCountsRefused(TckDatabase db, SoftAssertions soft,
            Mapping<P, C> mapping, Map<String, ? extends TableField<?, ?>> tables) {
        try (SessionFactory schema = mapping.schema(db)) {
            tables.forEach((path, table) -> mapping.labels(table).forEach((read, query) -> {
                String shape = mapping.name + " " + path + " " + read;
                soft.assertThat(statements(db, ds -> mapping.serving(ds, executor -> {
                    soft.check(() -> assertRefused(() -> executor.list(query, Limit.of(5)), shape + " list"));
                    soft.check(() -> assertRefused(() -> executor.count(query), shape + " count"));
                    for (CountMode mode : CountMode.values()) {
                        soft.check(() -> assertRefused(() -> executor.page(query, PageSpec.of(0, 5), mode),
                                shape + " page " + mode));
                    }
                }))).as(shape).isEmpty();
            }));
        }
    }

    private static <P> void assertCounts(ModelQueryExecutor<P> executor, ModelQuery<P, ?, String> query, int rows,
            String shape) {
        assertThat(executor.list(query, Limit.unlimited())).as(shape).hasSize(rows);
        assertThat(executor.count(query)).as(shape).isEqualTo(rows);
        for (CountMode mode : List.of(CountMode.COUNT, CountMode.INLINE_COUNT, CountMode.ONLY_COUNT)) {
            assertThat(executor.page(query, PageSpec.of(0, 1), mode).total()).as(shape + " " + mode).hasValue(rows);
        }
    }

    private static void assertUnknown(Runnable action) {
        assertThatThrownBy(action::run).isExactlyInstanceOf(ModelQueryDefinitionException.class)
                .satisfies(failure -> assertThat(((ModelQueryDefinitionException) failure).code())
                        .isEqualTo(MqCode.MQ1002));
    }

    @TckTest
    void ac_vnd_18_a_subtype_sql_restriction_is_refused_on_6_6_and_fails_bootstrap_on_7_4(TckDatabase db) {
        var mapping = new Mapping<>("subtype-restriction", GateEntities.SubtypeRestrictedPayment.class,
                GateEntities.SubtypeRestrictedCard.class);
        if (Version.getVersionString().startsWith("7.")) {
            assertThatThrownBy(() -> mapping.schema(db).close()).isInstanceOf(AnnotationException.class);
            return;
        }
        assertGated(db, mapping);
    }

    private static <P, C extends P> void assertGated(TckDatabase db, Mapping<P, C> mapping) {
        try (SessionFactory schema = mapping.schema(db)) {
            // A count of a query that only selects the treated column has no treated site, so it filters on one.
            assertThat(statements(db, ds -> mapping.serving(ds, executor -> {
                assertRefused(() -> executor.list(mapping.numbers(), Limit.of(5)), mapping.name);
                assertRefused(() -> executor.count(mapping.numbers(f -> f.eq(mapping.number, "1111"))),
                        mapping.name);
            }))).as(mapping.name).isEmpty();
        }
    }

    @TckTest
    void ac_vnd_18_a_root_sql_restriction_keeps_only_its_visible_rows_through_treat_on_each_strategy(TckDatabase db) {
        for (var mapping : List.of(
                new Mapping<>("root-restriction-single-table", GateEntities.RootStPayment.class,
                        GateEntities.RootStCard.class),
                new Mapping<>("root-restriction-joined", GateEntities.RootJdPayment.class,
                        GateEntities.RootJdCard.class),
                new Mapping<>("root-restriction-table-per-class", GateEntities.RootTpPayment.class,
                        GateEntities.RootTpCard.class))) {
            rootRestriction(db, mapping);
        }
    }

    private static <P, C extends P> void rootRestriction(TckDatabase db, Mapping<P, C> mapping) {
        try (SessionFactory schema = mapping.schema(db)) {
            schema.inTransaction(em -> {
                em.persist(mapping.row(mapping.payment, 1, "s1", null));
                em.persist(mapping.row(mapping.card, 2, "s2", "1111"));
                em.persist(mapping.row(mapping.card, 3, "hidden", "3333"));
                em.persist(mapping.row(mapping.card, 4, "s4", null));
            });
            mapping.serving(db, executor -> {
                assertThat(executor.list(mapping.numbers(), Limit.of(5))).as(mapping.name)
                        .containsExactly("1:null", "2:1111", "4:null");
                assertThat(executor.count(mapping.numbers())).as(mapping.name).isEqualTo(3);
                assertThat(executor.count(mapping.numbers(f -> f.eq(mapping.number, "3333")))).isZero();
                assertThat(executor.count(mapping.numbers(f -> f.isNull(mapping.number)))).as(mapping.name)
                        .isEqualTo(2);
            });
        }
    }

    @TckTest
    void ac_vnd_18_each_mapping_variant_runs_its_measured_cells_and_refuses_the_rest(TckDatabase db) {
        for (var mapping : List.of(
                new Mapping<>("force", VariantEntities.ForcePayment.class, VariantEntities.ForceCard.class,
                        VariantEntities.ForceBank.class).also(VariantEntities.ForceHolder.class),
                new Mapping<>("formula", VariantEntities.FormulaPayment.class, VariantEntities.FormulaCard.class,
                        VariantEntities.FormulaBank.class).also(VariantEntities.FormulaHolder.class),
                new Mapping<>("optional-secondary", VariantEntities.OptionalPayment.class,
                        VariantEntities.OptionalCard.class, VariantEntities.OptionalBank.class)
                                .also(VariantEntities.OptionalHolder.class),
                new Mapping<>("required-secondary", VariantEntities.RequiredPayment.class,
                        VariantEntities.RequiredCard.class, VariantEntities.RequiredBank.class)
                                .also(VariantEntities.RequiredHolder.class),
                new Mapping<>("joined-explicit", VariantEntities.JoinedPayment.class,
                        VariantEntities.JoinedCard.class, VariantEntities.JoinedBank.class)
                                .also(VariantEntities.JoinedHolder.class),
                new Mapping<>("joined-explicit-ignored", VariantEntities.JoinedPayment.class,
                        VariantEntities.JoinedCard.class, VariantEntities.JoinedBank.class)
                                .also(VariantEntities.JoinedHolder.class)
                                .with("hibernate.discriminator.ignore_explicit_for_joined"),
                new Mapping<>("joined-implicit", CellEntities.JdPayment.class, CellEntities.JdCard.class,
                        CellEntities.JdBank.class).also(CellEntities.JdHolder.class)
                        .with("hibernate.discriminator.implicit_for_joined"))) {
            variant(db, mapping, true);
        }
        // The core mapping, the control: its root-id count of a null test is admitted.
        variant(db, new Mapping<>("single-table", CellEntities.StPayment.class, CellEntities.StCard.class,
                CellEntities.StBank.class).also(CellEntities.StHolder.class), false);
    }

    private static <P, C extends P> void variant(TckDatabase db, Mapping<P, C> mapping, boolean variant) {
        try (SessionFactory schema = mapping.schema(db)) {
            schema.inTransaction(em -> {
                em.persist(mapping.row(mapping.payment, 1, "s1", null));
                em.persist(mapping.row(mapping.card, 2, "s2", "1111"));
                em.persist(mapping.row(mapping.card, 3, "s3", null));
                em.persist(mapping.row(mapping.others.get(0), 4, "s4", null));
            });
            var nulls = mapping.numbers(f -> f.isNull(mapping.number));
            mapping.serving(db, executor -> {
                assertThat(executor.list(mapping.numbers(), Limit.of(5))).as(mapping.name)
                        .containsExactly("1:null", "2:1111", "3:null", "4:null");
                assertThat(executor.count(mapping.numbers())).as(mapping.name).isEqualTo(4);
                assertThat(executor.list(nulls, Limit.of(5))).as(mapping.name)
                        .containsExactly("1:null", "3:null", "4:null");
                assertThat(executor.count(mapping.numbers(f -> f.eq(mapping.number, "1111")))).as(mapping.name)
                        .isEqualTo(1);
                assertThat(executor.count(mapping.numbers(f -> f.or(a -> a.eq(mapping.number, "1111"),
                        b -> b.isNull(mapping.number))))).as(mapping.name).isEqualTo(4);
                if (!variant) {
                    assertThat(executor.count(nulls)).as(mapping.name).isEqualTo(3);
                }
            });
            if (variant) {
                // A standalone null test's count was not measured on a variant: refused before any statement.
                assertThat(statements(db, ds -> mapping.serving(ds, executor ->
                        assertThatThrownBy(() -> executor.count(nulls))
                                .isExactlyInstanceOf(ModelQueryConfigurationException.class)
                                .hasMessageContaining("an unmeasured use set for this mapping variant")
                                .satisfies(failure -> assertThat(((ModelQueryConfigurationException) failure).code())
                                        .isEqualTo(MqCode.MQ4016))))).as(mapping.name).isEmpty();
            }
        }
    }

    /** The statements {@code work} runs, without the temporary tables a factory over a hierarchy creates. */
    private static List<String> statements(TckDatabase db, SqlSnapshots.SqlWork work) {
        return SqlSnapshots.capture(db, work).stream()
                .filter(sql -> !sql.startsWith("create ") && !sql.startsWith("drop ")).toList();
    }

    private static void assertRefused(Runnable action, String mapping) {
        assertThatThrownBy(action::run).as(mapping).isExactlyInstanceOf(ModelQueryConfigurationException.class)
                .satisfies(failure -> assertThat(((ModelQueryConfigurationException) failure).code())
                        .isEqualTo(MqCode.MQ4016));
    }

    /** One mapped hierarchy: a root with {@code id} and {@code status}, a card subtype with {@code number}. */
    private static final class Mapping<P, C extends P> {
        final String name;
        final Class<P> payment;
        final Class<C> card;
        final List<Class<? extends P>> others;
        final List<String> settings = new ArrayList<>();
        /** Entities outside the hierarchy its mapping references. */
        final List<Class<?>> extras = new ArrayList<>();
        private InheritanceType strategy;
        final TableField<P, P> root;
        final ColumnField<String, P, Long> id;
        final ColumnField<String, P, String> status;
        final ColumnField<String, C, String> number;

        @SafeVarargs
        Mapping(String name, Class<P> payment, Class<C> card, Class<? extends P>... others) {
            this.name = name;
            this.payment = payment;
            this.card = card;
            this.others = List.of(others);
            this.root = TableField.root(payment);
            this.id = ColumnField.of(String.class, root, "id", Long.class);
            this.status = ColumnField.of(String.class, root, "status", String.class);
            this.number = ColumnField.of(String.class, root.treat(card), "number", String.class);
        }

        Mapping<P, C> with(String setting) {
            settings.add(setting);
            return this;
        }

        /** {@code strategy} in place of the root's own, by a mapping file. */
        Mapping<P, C> as(InheritanceType strategy) {
            this.strategy = strategy;
            return this;
        }

        Mapping<P, C> also(Class<?> entity) {
            extras.add(entity);
            return this;
        }

        ModelQuery<P, ?, String> numbers() {
            return numbers(f -> f);
        }

        ModelQuery<P, ?, String> numbers(UnaryOperator<Filters<String>> where) {
            return ModelQuery.builder(root, row -> row.get(id) + ":" + row.get(number))
                    .select(SelectSet.of(id, number)).where(where).orderBy(id.asc()).build();
        }

        /** Queries that select, or order by, the {@code label} of {@code table}. */
        Map<String, ModelQuery<P, ?, String>> labels(TableField<?, ?> table) {
            var label = ColumnField.of(String.class, table, "label", String.class);
            return Map.of(
                    "selected", ModelQuery.builder(root, row -> row.get(label)).select(SelectSet.of(id, label))
                            .primaryKey(PrimaryKey.of(id)).build(),
                    "ordered", ModelQuery.builder(root, row -> "" + row.get(id)).select(SelectSet.of(id))
                            .primaryKey(PrimaryKey.of(id)).orderBy(label.asc()).build());
        }

        Object row(Class<?> type, long rowId, String status, String value) {
            try {
                Object row = type.getDeclaredConstructor().newInstance();
                type.getField("id").set(row, rowId);
                type.getField("status").set(row, status);
                if (value != null) {
                    type.getField("number").set(row, value);
                }
                return row;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        private Configuration configuration() {
            Configuration cfg = new Configuration().addAnnotatedClass(payment).addAnnotatedClass(card);
            others.forEach(cfg::addAnnotatedClass);
            extras.forEach(cfg::addAnnotatedClass);
            settings.forEach(setting -> cfg.setProperty(setting, "true"));
            if (strategy != null) {
                cfg.addInputStream(new ByteArrayInputStream("""
                        <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                            <entity class="%s"><inheritance strategy="%s"/></entity>
                        </entity-mappings>""".formatted(payment.getName(), strategy).getBytes(StandardCharsets.UTF_8)));
            }
            return cfg;
        }

        SessionFactory schema(TckDatabase db) {
            return configuration().setProperty(AvailableSettings.JAKARTA_JDBC_URL, db.jdbcUrl())
                    .setProperty(AvailableSettings.JAKARTA_JDBC_USER, db.username())
                    .setProperty(AvailableSettings.JAKARTA_JDBC_PASSWORD, db.password())
                    .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop").buildSessionFactory();
        }

        /** {@code work} on an executor over the database, through the provider's own treat renderer. */
        void serving(TckDatabase db, Consumer<ModelQueryExecutor<P>> work) {
            Configuration cfg = configuration().setProperty(AvailableSettings.JAKARTA_JDBC_URL, db.jdbcUrl())
                    .setProperty(AvailableSettings.JAKARTA_JDBC_USER, db.username())
                    .setProperty(AvailableSettings.JAKARTA_JDBC_PASSWORD, db.password())
                    .setProperty(AvailableSettings.HBM2DDL_AUTO, "none");
            try (SessionFactory factory = cfg.buildSessionFactory()) {
                inSession(factory, work);
            }
        }

        /** {@code work} over {@code ds}, for a capture that must see no statement. */
        void serving(DataSource ds, Consumer<ModelQueryExecutor<P>> work) {
            Configuration cfg = configuration();
            cfg.getProperties().put(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, ds);
            cfg.setProperty(AvailableSettings.HBM2DDL_AUTO, "none");
            try (SessionFactory factory = cfg.buildSessionFactory()) {
                inSession(factory, work);
            }
        }

        private void inSession(SessionFactory factory, Consumer<ModelQueryExecutor<P>> work) {
            factory.inSession(em -> work.accept(ModelQueryExecutor.create((EntityManager) em, payment,
                    ModelQueryConfig.defaults())));
        }
    }
}
