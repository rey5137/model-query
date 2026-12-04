package com.rey.modelquery.tck.fch;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.col.OrderEntity;
import java.util.List;

/** An order's key and items. */
@QueryModel(root = OrderEntity.class)
public record OrderRef(@PrimaryKey Long id, @Child(foreignKey = "order.id") List<Line> items) {}
