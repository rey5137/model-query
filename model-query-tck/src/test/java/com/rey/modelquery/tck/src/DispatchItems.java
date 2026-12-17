package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import java.util.List;

/** Dispatch rows with order lines for the keyed fetch (AC-SRC-81). */
@QueryModel(root = DispatchFeed.class)
public record DispatchItems(@PrimaryKey String branch, @PrimaryKey Long id, String label,
        @Child(key = "id", foreignKey = "order.id") List<OrderItemLine> items) {}
