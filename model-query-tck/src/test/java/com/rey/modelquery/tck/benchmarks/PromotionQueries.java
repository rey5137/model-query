package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.benchmarks.PosEntities.Promotion;
import com.rey.modelquery.tck.benchmarks.PosEntities.Sale;
import com.rey.modelquery.tck.benchmarks.PosEntities.Store;
import java.time.Instant;
import java.util.List;

/** The {@code page_p} route's query: sales with the ids of their store's promotions running at the sale's time. */
final class PromotionQueries {
    /** A store runs at most three promotions at once, so the bound holds for every sale (MQ2603 otherwise). */
    static final int MAX_PER_SALE = 3;

    record SaleOffers(Long id, Long storeId, Instant saleTime, List<Long> promotions) {
        SaleOffers withPromotions(List<Long> ids) {
            return new SaleOffers(id, storeId, saleTime, List.copyOf(ids));
        }
    }

    private static final OrderedColumnField<SaleOffers, Sale, Long> ID =
            ColumnField.of(SaleOffers.class, FetchPlanQueries.ROOT, "id", Long.class);
    private static final OrderedColumnField<SaleOffers, Store, Long> STORE_ID =
            ColumnField.of(SaleOffers.class, FetchPlanQueries.STORE, "id", Long.class);
    private static final OrderedColumnField<SaleOffers, Sale, Instant> SALE_TIME =
            ColumnField.of(SaleOffers.class, FetchPlanQueries.ROOT, "saleTime", Instant.class);

    private static final TableField<Promotion, Promotion> PROMOTION = TableField.root(Promotion.class);
    private static final OrderedColumnField<Long, Promotion, Long> PROMOTION_ID =
            ColumnField.of(Long.class, PROMOTION, "id", Long.class);
    private static final OrderedColumnField<Long, Promotion, Long> PROMOTION_STORE =
            ColumnField.of(Long.class, PROMOTION, "storeId", Long.class);
    private static final OrderedColumnField<Long, Promotion, Instant> STARTS =
            ColumnField.of(Long.class, PROMOTION, "startsAt", Instant.class);
    private static final OrderedColumnField<Long, Promotion, Instant> ENDS =
            ColumnField.of(Long.class, PROMOTION, "endsAt", Instant.class);

    static final CorrelatedChildField<SaleOffers, Long> PROMOTIONS = new CorrelatedChildField<>() {
        @Override public String name() { return "promotions"; }
        @Override public ColumnField<SaleOffers, ?, ?> key() { return ID; }
        @Override public boolean isToMany() { return true; }
        @Override public ModelQuery.Builder<?, ?, Long> query() {
            return ModelQuery.builder(PROMOTION, row -> row.get(PROMOTION_ID)).primaryKey(PrimaryKey.of(PROMOTION_ID));
        }
        @Override public SaleOffers with(SaleOffers parent, List<Long> children) {
            return parent.withPromotions(children);
        }
    };

    /** Each sale's promotions by id; the store lift reads the sale's to-one {@code store}. */
    static final ModelQuery<Sale, Long, SaleOffers> SALES_WITH_PROMOTIONS = ModelQuery.builder(FetchPlanQueries.ROOT,
                    row -> new SaleOffers(row.get(ID), row.get(STORE_ID), row.get(SALE_TIME), List.of()))
            .primaryKey(PrimaryKey.of(ID))
            .orderBy(ID.asc())
            .fetch(FetchPlan.of(SelectSet.of(ID, STORE_ID, SALE_TIME)).child(PROMOTIONS,
                    FetchPlan.of(SelectSet.of(PROMOTION_ID)),
                    (f, outer) -> f.compare(PROMOTION_STORE, Op.EQ, outer.column(STORE_ID))
                            .compare(STARTS, Op.LTE, outer.column(SALE_TIME))
                            .compare(ENDS, Op.GT, outer.column(SALE_TIME)),
                    q -> q.maxPerParent(MAX_PER_SALE).orderBy(PROMOTION_ID.asc())))
            .build();

    private PromotionQueries() {}
}
