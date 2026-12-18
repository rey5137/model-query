package com.rey.modelquery.tck.gql;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.col.OrderEntity;
import java.util.List;

@QueryModel(root = OrderEntity.class)
public record GqlTotalsOrder(@PrimaryKey Long id,
        @Child(foreignKey = "order.id") List<GqlSkuTotal> skuTotals,
        @Child(foreignKey = "id") List<GqlTotalsOrder> same) {}
