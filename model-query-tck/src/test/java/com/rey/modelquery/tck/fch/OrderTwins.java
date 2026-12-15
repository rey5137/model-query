package com.rey.modelquery.tck.fch;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.col.OrderEntity;
import java.util.List;

/** An order with a keyed and a correlated child of its own model, for a lift read in a nested child (R-FCH-25). */
@QueryModel(root = OrderEntity.class)
public record OrderTwins(@PrimaryKey Long id, @Child(key = "id", foreignKey = "id") List<OrderTwins> same,
        @Child(correlated = true) List<OrderTwins> later) {}
