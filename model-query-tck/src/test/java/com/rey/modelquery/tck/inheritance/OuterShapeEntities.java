package com.rey.modelquery.tck.inheritance;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import java.util.ArrayList;
import java.util.List;

/**
 * One payment hierarchy per strategy and a holder that reaches it through each kind of association: a to-one
 * ({@code main}), an inverse one-to-many ({@code owned}), a many-to-many ({@code linked}), a one-to-many over a join
 * table ({@code listed}) and one over a foreign key it owns ({@code keyed}), next to a to-one and a many-to-many of a
 * subtype ({@code card}, {@code cards}) and an element collection ({@code tags}). The holder also reaches an entity
 * without inheritance ({@code notes}, {@code listedNotes}, {@code linkedNotes}) and embeddables, one of them with a
 * to-one ({@code places}, {@code visits}). They are the untreated outer shapes the preflight reads beside a treated
 * joined source (AC-VND-29). The {@code Jt} hierarchy is the {@code JOINED} one with a join table for the to-one of
 * its root and of its subtype (AC-VND-30).
 */
public final class OuterShapeEntities {

    private OuterShapeEntities() {}

    @Entity(name = "OuterNote")
    public static class Note {
        @Id public Long id;
        public String status;
    }

    @Embeddable
    public static class Place {
        public String city;
    }

    @Entity(name = "OuterStPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    public static class StPayment {
        @Id public Long id;
        public String status;
        @ManyToOne public StHolder owner;
    }

    @Entity(name = "OuterStCard")
    public static class StCard extends StPayment {
        public String number;
    }

    @Entity(name = "OuterStBank")
    public static class StBank extends StPayment {
        public String iban;
    }

    @Entity(name = "OuterStPremium")
    public static class StPremium extends StCard {
        public String tier;
    }

    @Embeddable
    public static class StVisit {
        public String city;
        @ManyToOne public StPayment payment;
    }

    @Entity(name = "OuterStHolder")
    public static class StHolder {
        @Id public Long id;
        @ManyToOne public StPayment main;
        @ManyToOne public StCard card;
        @OneToMany(mappedBy = "owner") public List<StPayment> owned = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_st_linked") public List<StPayment> linked = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_st_cards") public List<StCard> cards = new ArrayList<>();
        @OneToMany @JoinTable(name = "outer_st_listed") public List<StPayment> listed = new ArrayList<>();
        @OneToMany @JoinColumn(name = "keyed_id") public List<StPayment> keyed = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_st_tags") @Column(name = "tag")
        public List<String> tags = new ArrayList<>();
        @OneToMany @JoinColumn(name = "noted_id") public List<Note> notes = new ArrayList<>();
        @OneToMany @JoinTable(name = "outer_st_listed_notes") public List<Note> listedNotes = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_st_linked_notes") public List<Note> linkedNotes = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_st_places") public List<Place> places = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_st_visits")
        public List<StVisit> visits = new ArrayList<>();
    }

    @Entity(name = "OuterJdPayment")
    @Inheritance(strategy = InheritanceType.JOINED)
    public static class JdPayment {
        @Id public Long id;
        public String status;
        @ManyToOne public JdHolder owner;
    }

    @Entity(name = "OuterJdCard")
    public static class JdCard extends JdPayment {
        public String number;
    }

    @Entity(name = "OuterJdBank")
    public static class JdBank extends JdPayment {
        public String iban;
    }

    @Entity(name = "OuterJdPremium")
    public static class JdPremium extends JdCard {
        public String tier;
    }

    @Embeddable
    public static class JdVisit {
        public String city;
        @ManyToOne public JdPayment payment;
    }

    @Entity(name = "OuterJdHolder")
    public static class JdHolder {
        @Id public Long id;
        @ManyToOne public JdPayment main;
        @ManyToOne public JdCard card;
        @OneToMany(mappedBy = "owner") public List<JdPayment> owned = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_jd_linked") public List<JdPayment> linked = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_jd_cards") public List<JdCard> cards = new ArrayList<>();
        @OneToMany @JoinTable(name = "outer_jd_listed") public List<JdPayment> listed = new ArrayList<>();
        @OneToMany @JoinColumn(name = "keyed_id") public List<JdPayment> keyed = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_jd_tags") @Column(name = "tag")
        public List<String> tags = new ArrayList<>();
        @OneToMany @JoinColumn(name = "noted_id") public List<Note> notes = new ArrayList<>();
        @OneToMany @JoinTable(name = "outer_jd_listed_notes") public List<Note> listedNotes = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_jd_linked_notes") public List<Note> linkedNotes = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_jd_places") public List<Place> places = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_jd_visits")
        public List<JdVisit> visits = new ArrayList<>();
    }

    @Entity(name = "OuterTpPayment")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    public static class TpPayment {
        @Id public Long id;
        public String status;
        @ManyToOne public TpHolder owner;
    }

    @Entity(name = "OuterTpCard")
    public static class TpCard extends TpPayment {
        public String number;
    }

    @Entity(name = "OuterTpBank")
    public static class TpBank extends TpPayment {
        public String iban;
    }

    @Entity(name = "OuterTpPremium")
    public static class TpPremium extends TpCard {
        public String tier;
    }

    @Embeddable
    public static class TpVisit {
        public String city;
        @ManyToOne public TpPayment payment;
    }

    @Entity(name = "OuterTpHolder")
    public static class TpHolder {
        @Id public Long id;
        @ManyToOne public TpPayment main;
        @ManyToOne public TpCard card;
        @OneToMany(mappedBy = "owner") public List<TpPayment> owned = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_tp_linked") public List<TpPayment> linked = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_tp_cards") public List<TpCard> cards = new ArrayList<>();
        @OneToMany @JoinTable(name = "outer_tp_listed") public List<TpPayment> listed = new ArrayList<>();
        @OneToMany @JoinColumn(name = "keyed_id") public List<TpPayment> keyed = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_tp_tags") @Column(name = "tag")
        public List<String> tags = new ArrayList<>();
        @OneToMany @JoinColumn(name = "noted_id") public List<Note> notes = new ArrayList<>();
        @OneToMany @JoinTable(name = "outer_tp_listed_notes") public List<Note> listedNotes = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_tp_linked_notes") public List<Note> linkedNotes = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_tp_places") public List<Place> places = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_tp_visits")
        public List<TpVisit> visits = new ArrayList<>();
    }

    @Entity(name = "OuterJtPayment")
    @Inheritance(strategy = InheritanceType.JOINED)
    public static class JtPayment {
        @Id public Long id;
        public String status;
        @ManyToOne @JoinTable(name = "outer_jt_owner") public JtHolder owner;
    }

    @Entity(name = "OuterJtCard")
    public static class JtCard extends JtPayment {
        public String number;
        @ManyToOne @JoinTable(name = "outer_jt_issuer") public JtHolder issuer;
    }

    @Entity(name = "OuterJtBank")
    public static class JtBank extends JtPayment {
        public String iban;
    }

    @Entity(name = "OuterJtPremium")
    public static class JtPremium extends JtCard {
        public String tier;
    }

    @Embeddable
    public static class JtVisit {
        public String city;
        @ManyToOne public JtPayment payment;
    }

    @Entity(name = "OuterJtHolder")
    public static class JtHolder {
        @Id public Long id;
        @ManyToOne public JtPayment main;
        @ManyToOne public JtCard card;
        @OneToMany(mappedBy = "owner") public List<JtPayment> owned = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_jt_linked") public List<JtPayment> linked = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_jt_cards") public List<JtCard> cards = new ArrayList<>();
        @OneToMany @JoinTable(name = "outer_jt_listed") public List<JtPayment> listed = new ArrayList<>();
        @OneToMany @JoinColumn(name = "keyed_id") public List<JtPayment> keyed = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_jt_tags") @Column(name = "tag")
        public List<String> tags = new ArrayList<>();
        @OneToMany @JoinColumn(name = "noted_id") public List<Note> notes = new ArrayList<>();
        @OneToMany @JoinTable(name = "outer_jt_listed_notes") public List<Note> listedNotes = new ArrayList<>();
        @ManyToMany @JoinTable(name = "outer_jt_linked_notes") public List<Note> linkedNotes = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_jt_places") public List<Place> places = new ArrayList<>();
        @ElementCollection @CollectionTable(name = "outer_jt_visits")
        public List<JtVisit> visits = new ArrayList<>();
    }
}
