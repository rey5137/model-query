package com.rey.modelquery.tck.inheritance;

import jakarta.persistence.ConstraintMode;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrimaryKeyJoinColumn;
import java.io.Serializable;
import java.util.List;
import java.util.Objects;
import org.hibernate.annotations.DiscriminatorOptions;
import org.hibernate.annotations.Formula;
import org.hibernate.annotations.SQLRestriction;

/**
 * The mapping gates of AC-VND-18, each a payment with a card subtype: an {@code @IdClass} and an {@code @EmbeddedId}
 * hierarchy, a {@code null} and a {@code not null} discriminator value, a discriminator that is not forced, a subtype
 * {@code @SQLRestriction} (7.4 refuses it at bootstrap, so a test maps it only where it runs), and a root
 * {@code @SQLRestriction} on each strategy that hides the {@code hidden} rows.
 */
public final class GateEntities {

    private GateEntities() {}

    public static final class Key implements Serializable {
        public Long id;
        public String region;

        @Override
        public boolean equals(Object other) {
            return other instanceof Key key && Objects.equals(id, key.id) && Objects.equals(region, key.region);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, region);
        }
    }

    @Entity(name = "GateIdClassPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    @IdClass(Key.class)
    public static class IdClassPayment {
        @Id public Long id;
        @Id public String region;
        public String status;
    }

    @Entity(name = "GateIdClassCard")
    public static class IdClassCard extends IdClassPayment {
        public String number;
    }

    @Embeddable
    public static class EmbeddedKey implements Serializable {
        public Long id;
        public String region;

        @Override
        public boolean equals(Object other) {
            return other instanceof EmbeddedKey key && Objects.equals(id, key.id) && Objects.equals(region, key.region);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, region);
        }
    }

    @Entity(name = "GateEmbeddedPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    public static class EmbeddedPayment {
        @EmbeddedId public EmbeddedKey key;
        public String status;
    }

    @Entity(name = "GateEmbeddedCard")
    public static class EmbeddedCard extends EmbeddedPayment {
        public String number;
    }

    @Entity(name = "GateNullPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    public static class NullPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateNullCard")
    @DiscriminatorValue("null")
    public static class NullCard extends NullPayment {
        public String number;
    }

    @Entity(name = "GateNotNullPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    public static class NotNullPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateNotNullCard")
    @DiscriminatorValue("not null")
    public static class NotNullCard extends NotNullPayment {
        public String number;
        @ManyToOne public NotNullItem owner;
        @OneToMany(mappedBy = "card") public List<NotNullItem> items;
    }

    @Entity(name = "GateNotNullItem")
    public static class NotNullItem {
        @Id public Long id;
        public String label;
        /** Declared as the supertype, so {@code items} below it is a subtype's attribute, which only 6.6 joins. */
        @ManyToOne public NotNullPayment payment;
        @ManyToOne public NotNullCard card;
    }

    @Entity(name = "GateUnforcedPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    @DiscriminatorOptions(force = false)
    public static class UnforcedPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateUnforcedCard")
    public static class UnforcedCard extends UnforcedPayment {
        public String number;
        @OneToMany(mappedBy = "card") public List<UnforcedItem> items;
    }

    @Entity(name = "GateUnforcedItem")
    public static class UnforcedItem {
        @Id public Long id;
        public String label;
        @ManyToOne public UnforcedCard card;
    }

    /** Two subtypes map one foreign key, {@code party_id}, beside one that a single subtype maps. */
    @Entity(name = "GateSharedKeyPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    public static class SharedKeyPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateSharedKeyCard")
    public static class SharedKeyCard extends SharedKeyPayment {
        public String number;
        @ManyToOne @JoinColumn(name = "party_id") public SharedKeyParty owner;
        @ManyToOne @JoinColumn(name = "issuer_id") public SharedKeyParty issuer;
    }

    @Entity(name = "GateSharedKeyBank")
    public static class SharedKeyBank extends SharedKeyPayment {
        @ManyToOne @JoinColumn(name = "party_id") public SharedKeyParty holder;
    }

    @Entity(name = "GateSharedKeyParty")
    public static class SharedKeyParty {
        @Id public Long id;
        public String label;
        @OneToMany(mappedBy = "party") public List<SharedKeyItem> items;
    }

    @Entity(name = "GateSharedKeyItem")
    public static class SharedKeyItem {
        @Id public Long id;
        public String label;
        @ManyToOne public SharedKeyParty party;
    }

    /**
     * Two subtypes each declare one-to-ones that map no column of their table: the inverse side of a foreign key to
     * the subtype itself, of one to the root ({@code guest}), and one that shares the id ({@code twin}). The first
     * has the inverse sides in an embeddable too, and {@code InverseSilver} two that share the id.
     */
    @Entity(name = "GateInversePayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    public static class InversePayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateInverseCard")
    public static class InverseCard extends InversePayment {
        public String number;
        @OneToOne(mappedBy = "card") public InverseHolder holder;
        @OneToOne(mappedBy = "payment") public InverseHolder guest;
        @OneToOne
        @PrimaryKeyJoinColumn(foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        public InverseHolder twin;
        @Embedded public InverseLinks links;
    }

    @Entity(name = "GateInverseGold")
    public static class InverseGold extends InverseCard {}

    @Embeddable
    public static class InverseLinks {
        @OneToOne(mappedBy = "card") public InverseHolder holder;
        @OneToOne(mappedBy = "payment") public InverseHolder guest;
    }

    /** Hibernate 6.6 maps an embeddable that shares the id on {@code SINGLE_TABLE} only: elsewhere it fails to boot. */
    @Entity(name = "GateInverseSilver")
    public static class InverseSilver extends InversePayment {
        @Embedded public InverseKeys keys;
    }

    @Embeddable
    public static class InverseKeys {
        @OneToOne
        @PrimaryKeyJoinColumn(foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        public InverseHolder twin;
        @OneToOne
        @JoinColumn(name = "id", insertable = false, updatable = false,
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        public InverseHolder self;
    }

    @Entity(name = "GateInverseBank")
    public static class InverseBank extends InversePayment {
        @OneToOne(mappedBy = "bank") public InverseHolder holder;
        @OneToOne(mappedBy = "payment") public InverseHolder guest;
        @OneToOne
        @PrimaryKeyJoinColumn(foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        public InverseHolder twin;
    }

    @Entity(name = "GateInverseHolder")
    public static class InverseHolder {
        @Id public Long id;
        public String label;
        @OneToOne public InverseCard card;
        @OneToOne public InverseBank bank;
        @OneToOne public InversePayment payment;
        @OneToMany(mappedBy = "holder") public List<InverseItem> items;
    }

    @Entity(name = "GateInverseItem")
    public static class InverseItem {
        @Id public Long id;
        public String label;
        @ManyToOne public InverseHolder holder;
    }

    /** Two subtypes of a subtype each declare an {@code owner} of another entity, on one foreign key. */
    @Entity(name = "GateConflictPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    public static class ConflictPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateConflictCard")
    public static class ConflictCard extends ConflictPayment {
        public String number;
    }

    @Entity(name = "GateConflictMid")
    public static class ConflictMid extends ConflictCard {}

    @Entity(name = "GateConflictGold")
    public static class ConflictGold extends ConflictMid {
        @ManyToOne @JoinColumn(name = "owner_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        public ConflictParty owner;
    }

    @Entity(name = "GateConflictSilver")
    public static class ConflictSilver extends ConflictMid {
        @ManyToOne @JoinColumn(name = "owner_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        public ConflictFirm owner;
    }

    @Entity(name = "GateConflictParty")
    public static class ConflictParty {
        @Id public Long id;
        public String label;
        @OneToMany(mappedBy = "party") public List<ConflictItem> items;
    }

    @Entity(name = "GateConflictFirm")
    public static class ConflictFirm {
        @Id public Long id;
        public String label;
        @OneToMany(mappedBy = "firm") public List<ConflictItem> items;
    }

    @Entity(name = "GateConflictItem")
    public static class ConflictItem {
        @Id public Long id;
        public String label;
        @ManyToOne public ConflictParty party;
        @ManyToOne public ConflictFirm firm;
    }

    /**
     * A subtype's embeddable, whose subtype {@code AddressGold} inherits it, and one of the root. Another subtype maps
     * the columns of its {@code city} and {@code region} too, and no other those of its {@code zip} and
     * {@code country}. Its {@code items} join on the id, which a row of any type has.
     */
    @Entity(name = "GateAddressPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    public static class AddressPayment {
        @Id public Long id;
        public String status;
        @Embedded public Place place;
    }

    /** An embeddable of the root. */
    @Embeddable
    public static class Place {
        public String street;
        @ManyToOne @JoinColumn(name = "land_id") public AddressCountry land;
    }

    @Entity(name = "GateAddressCard")
    public static class AddressCard extends AddressPayment {
        public String number;
        @Embedded public Address address;
    }

    @Entity(name = "GateAddressGold")
    public static class AddressGold extends AddressCard {}

    @Embeddable
    public static class Address {
        public String city;
        public String zip;
        @ManyToOne @JoinColumn(name = "country_id") public AddressCountry country;
        @ManyToOne @JoinColumn(name = "region_id") public AddressCountry region;
        @OneToMany(mappedBy = "payment") public List<AddressItem> items;
    }

    /** A subtype's embeddable that holds a formula beside a to-one, and a to-one only a deeper subtype declares. */
    @Entity(name = "GateLoudPayment")
    public static class LoudPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateLoudCard")
    public static class LoudCard extends LoudPayment {
        @Embedded public LoudAddress address;
    }

    @Entity(name = "GateLoudGold")
    public static class LoudGold extends LoudCard {
        @ManyToOne public AddressCountry issuer;
    }

    @Embeddable
    public static class LoudAddress {
        public String zip;
        @Formula("upper(zip)") public String loud;
        @ManyToOne public AddressCountry country;
    }

    @Entity(name = "GateAddressBank")
    public static class AddressBank extends AddressPayment {
        public String city;
        @ManyToOne @JoinColumn(name = "region_id") public AddressCountry region;
    }

    @Entity(name = "GateAddressCountry")
    public static class AddressCountry {
        @Id public Long id;
        public String label;
        @OneToMany(mappedBy = "country") public List<AddressItem> items;
    }

    @Entity(name = "GateAddressItem")
    public static class AddressItem {
        @Id public Long id;
        public String label;
        @ManyToOne public AddressCountry country;
        @ManyToOne public AddressPayment payment;
    }

    /**
     * Two subtypes of a subtype each declare an {@code owner} of one entity on a foreign key of their own, and the
     * inverse sides {@code guest} and {@code guests} of one foreign key, and inherit an {@code agent} and the inverse
     * side {@code host} from an entity. The {@code broker} of one has the column of the other's {@code seller}.
     */
    @Entity(name = "GateOwnerPayment")
    @Inheritance(strategy = InheritanceType.JOINED)
    public static class OwnerPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateOwnerCard")
    public static class OwnerCard extends OwnerPayment {
        public String number;
    }

    @Entity(name = "GateOwnerMid")
    public static class OwnerMid extends OwnerCard {
        @ManyToOne @JoinColumn(name = "agent_id") public OwnerParty agent;
        @OneToOne(mappedBy = "payment") public OwnerParty host;
    }

    @Entity(name = "GateOwnerGold")
    public static class OwnerGold extends OwnerMid {
        @ManyToOne @JoinColumn(name = "gold_owner_id") public OwnerParty owner;
        @ManyToOne @JoinColumn(name = "broker_id") public OwnerParty broker;
        @OneToOne(mappedBy = "payment") public OwnerParty guest;
        @OneToMany(mappedBy = "payer") public List<OwnerParty> guests;
    }

    @Entity(name = "GateOwnerSilver")
    public static class OwnerSilver extends OwnerMid {
        @ManyToOne @JoinColumn(name = "silver_owner_id") public OwnerParty owner;
        @ManyToOne @JoinColumn(name = "broker_id") public OwnerParty seller;
        @OneToOne(mappedBy = "payment") public OwnerParty guest;
        @OneToMany(mappedBy = "payer") public List<OwnerParty> guests;
    }

    /** As {@code OwnerPayment}, with an {@code owner} two subtypes inherit from one mapped superclass. */
    @Entity(name = "GateHeldPayment")
    @Inheritance(strategy = InheritanceType.JOINED)
    public static class HeldPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateHeldCard")
    public static class HeldCard extends HeldPayment {
        public String number;
    }

    @Entity(name = "GateHeldMid")
    public static class HeldMid extends HeldCard {}

    @MappedSuperclass
    public static class Held extends HeldMid {
        @ManyToOne @JoinColumn(name = "owner_id") public HeldParty owner;
    }

    @Entity(name = "GateHeldParty")
    public static class HeldParty {
        @Id public Long id;
        public String label;
    }

    @Entity(name = "GateHeldGold")
    public static class HeldGold extends Held {}

    @Entity(name = "GateHeldSilver")
    public static class HeldSilver extends Held {}

    @Entity(name = "GateOwnerParty")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    public static class OwnerParty {
        @Id public Long id;
        public String label;
        @OneToOne public OwnerPayment payment;
        @ManyToOne public OwnerPayment payer;
    }

    @Entity(name = "GateOwnerVip")
    public static class OwnerVip extends OwnerParty {
        public String number;
    }

    @Entity(name = "GateSubtypeRestrictedPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    public static class SubtypeRestrictedPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateSubtypeRestrictedCard")
    @SQLRestriction("status <> 'hidden'")
    public static class SubtypeRestrictedCard extends SubtypeRestrictedPayment {
        public String number;
    }

    @Entity(name = "GateRootStPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    @SQLRestriction("status <> 'hidden'")
    public static class RootStPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateRootStCard")
    public static class RootStCard extends RootStPayment {
        public String number;
    }

    @Entity(name = "GateRootJdPayment")
    @Inheritance(strategy = InheritanceType.JOINED)
    @SQLRestriction("status <> 'hidden'")
    public static class RootJdPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateRootJdCard")
    public static class RootJdCard extends RootJdPayment {
        public String number;
    }

    @Entity(name = "GateRootTpPayment")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    @SQLRestriction("status <> 'hidden'")
    public static class RootTpPayment {
        @Id public Long id;
        public String status;
    }

    @Entity(name = "GateRootTpCard")
    public static class RootTpCard extends RootTpPayment {
        public String number;
    }
}
