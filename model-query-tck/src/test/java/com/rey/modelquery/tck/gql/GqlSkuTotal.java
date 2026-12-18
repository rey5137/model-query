package com.rey.modelquery.tck.gql;

import com.rey.modelquery.annotations.Aggregate;
import com.rey.modelquery.annotations.AggregateFunction;
import com.rey.modelquery.annotations.Column;
import com.rey.modelquery.annotations.GroupBy;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.proc.OrderView;
import java.util.Optional;

@QueryModel(root = OrderItemEntity.class)
public record GqlSkuTotal(@PrimaryKey Long id,
        @GroupBy @Column(attribute = "productCode") String sku,
        @Aggregate(fn = AggregateFunction.COUNT) Long items,
        @Join(type = JoinKind.INNER) Optional<OrderView> order) {}
