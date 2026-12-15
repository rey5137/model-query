package com.rey.modelquery.tck.fch;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.col.OrderEntity;
import java.util.List;
import java.util.Optional;

/** An order and other orders matched to it by a correlation the fetch plan supplies, not by a key (R-FCH-25). */
@QueryModel(root = OrderEntity.class)
public record OrderPeers(@PrimaryKey Long id, @Child(correlated = true) List<OrderRef> later,
        @Child(correlated = true) Optional<OrderRef> next) {}
