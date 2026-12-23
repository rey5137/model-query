package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.col.OrderEntity;
import java.util.List;

/** An order and the orders a fetch plan's correlation matches to it, each with its entity join (AC-EXE-35). */
@QueryModel(root = OrderEntity.class)
public record OrderCopyPeers(@PrimaryKey Long id, @Child(correlated = true) List<OrderCopy> peers) {}
