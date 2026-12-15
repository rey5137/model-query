package com.rey.modelquery.tck.differential;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.differential.GeneratedEntities.Promotion;
import com.rey.modelquery.tck.differential.GeneratedEntities.Sale;
import com.rey.modelquery.tck.differential.GeneratedEntities.Store;
import java.util.List;
import java.util.Optional;

@QueryModel(root = Sale.class)
record CorrelatedSale(@PrimaryKey Long alternate, Long storeId, Integer sold,
        @Child(correlated = true) List<PromotionView> promotions,
        @Child(correlated = true) Optional<PromotionView> single,
        @Child(correlated = true) List<SaleRef> earlier,
        // Never selected, so the parent reads every sale; the MODEL_* shapes lift through each (RFC 0032 Part E).
        @Join(attribute = "store", type = JoinKind.INNER, alias = "innerStore") Optional<StoreRef> innerStore,
        @Join(attribute = "store", alias = "leftStore") Optional<StoreRef> leftStore) {}

@QueryModel(root = Promotion.class)
record PromotionView(@PrimaryKey Long id, Long storeId, Integer starts, Integer ends,
        @Child(correlated = true) List<SaleRef> sales) {}

@QueryModel(root = Sale.class)
record SaleRef(@PrimaryKey Long id, Long storeId, Integer sold) {}

@QueryModel(root = Store.class)
record StoreRef(@PrimaryKey Long id) {}

@QueryModel(root = Store.class)
record StoreView(@PrimaryKey Long id, @Child(correlated = true) List<PromotionView> promotions) {}

@QueryModel(root = Sale.class)
record JoinedSale(@PrimaryKey Long id, @Join Optional<StoreView> store) {}
