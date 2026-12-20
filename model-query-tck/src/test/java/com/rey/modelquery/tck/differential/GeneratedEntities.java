package com.rey.modelquery.tck.differential;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ConstraintMode;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.DiscriminatorColumn;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;
import org.hibernate.annotations.SQLRestriction;

/** Mappings owned solely by the differential fixture (R-QA-13). */
public final class GeneratedEntities {
    private GeneratedEntities() {}

    /** A customer that may be hidden by Hibernate (R-QA-13). */
    @Entity(name = "DifferentialCustomer")
    @Table(name = "diff_customer")
    @SQLRestriction("visible = true")
    @FilterDef(name = "customerSegment", parameters = @ParamDef(name = "segment", type = Integer.class))
    @Filter(name = "customerSegment", condition = "segment = :segment")
    public static class Customer {
        @Id public Long id;
        public String code;
        public Integer segment;
        public boolean visible;
    }

    /** An order with two optional customer associations (R-QA-13). */
    @Entity(name = "DifferentialOrder")
    @Table(name = "diff_order")
    public static class Order {
        @Id public Long id;
        @Column(name = "sort_key") public Integer sortKey;
        public String status;
        public BigDecimal amount;
        @Column(name = "placed_at") public LocalDateTime placedAt;
        @Column(name = "group_key") public Integer groupKey;
        @ManyToOne
        @JoinColumn(name = "customer_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        public Customer customer;
        @ManyToOne
        @JoinColumn(name = "second_customer_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        public Customer secondCustomer;
        @ElementCollection
        @CollectionTable(name = "diff_order_tags", joinColumns = @JoinColumn(name = "order_id"))
        @Column(name = "tag") public List<String> tags;
        @ElementCollection
        @CollectionTable(name = "diff_order_labels", joinColumns = @JoinColumn(name = "order_id"))
        @MapKeyColumn(name = "label_key") @Column(name = "label_value") public Map<String, String> labels;
    }

    /** An order item with its own group column (R-QA-13). */
    @Entity(name = "DifferentialItem")
    @Table(name = "diff_item")
    public static class Item {
        @Id public Long id;
        @ManyToOne
        @JoinColumn(name = "order_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        public Order order;
        @Column(name = "order_id", insertable = false, updatable = false) public Long parentId;
        @Column(name = "group_key") public Integer groupKey;
        @Column(name = "product_code") public String productCode;
        @Column(name = "key_tenant") public Long keyTenant;
        public BigDecimal amount;
    }

    /** Identifies a row by tenant and code (R-QA-13). */
    public record CompositeKey(Long tenant, String code) implements Serializable {}

    /** A row with a composite primary key (R-QA-13). */
    @Entity(name = "DifferentialKey")
    @Table(name = "diff_key")
    @IdClass(CompositeKey.class)
    public static class Key {
        @Id public Long tenant;
        @Id public String code;
        public String label;
    }

    /** The root of the single-table product hierarchy (R-QA-13). */
    @Entity(name = "DifferentialProduct")
    @Table(name = "diff_product")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    @DiscriminatorColumn(name = "kind")
    public abstract static class Product {
        @Id public Long id;
        public String label;
    }

    /** A populated product subtype (R-QA-13). */
    @Entity(name = "DifferentialPhysical")
    @DiscriminatorValue("physical")
    public static class Physical extends Product {}

    /** A populated product subtype (R-QA-13). */
    @Entity(name = "DifferentialDigital")
    @DiscriminatorValue("digital")
    public static class Digital extends Product {}

    /** A mapped product subtype with no generated rows (R-QA-13). */
    @Entity(name = "DifferentialAbsent")
    @DiscriminatorValue("absent")
    public static class Absent extends Product {}

    @Entity(name = "DifferentialStore")
    @Table(name = "diff_store")
    public static class Store {
        @OneToMany(mappedBy = "store")
        public List<Sale> sales;
        @Id public Long id;
    }

    @Entity(name = "DifferentialSale")
    @Table(name = "diff_sale")
    public static class Sale {
        @Id public Long id;
        @Column(name = "store_id") public Long storeId;
        public Integer sold;
        public Long alternate;
        @ManyToOne
        @JoinColumn(name = "store_id", insertable = false, updatable = false)
        public Store store;
        @ManyToOne
        @JoinColumn(name = "promotion_id")
        public Promotion promotion;
    }

    @Entity(name = "DifferentialPromotion")
    @Table(name = "diff_promotion")
    public static class Promotion {
        @Id public Long id;
        @Column(name = "store_id") public Long storeId;
        @OneToMany(mappedBy = "promotion")
        public List<Sale> sales;
        public Integer starts;
        public Integer ends;
    }

    static Class<?>[] mappings() {
        return new Class<?>[] {Customer.class, Order.class, Item.class, Key.class,
                Product.class, Physical.class, Digital.class, Absent.class, Store.class, Sale.class, Promotion.class};
    }
}
