package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.col.OrderItemEntity;
import java.util.Optional;

/** The order's optional referrer exposes both flat joins two levels below the item (AC-GEN-53). */
@QueryModel(root = OrderItemEntity.class)
public record JoinBuyerOrderItem(@PrimaryKey Long id, @Join Optional<JoinBuyerOrder> order) {}
