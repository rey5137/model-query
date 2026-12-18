package com.rey.modelquery.tck.gql;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.proc.CustomerView;
import java.util.List;
import java.util.Optional;

@QueryModel(root = OrderEntity.class)
public record GqlOrder(@PrimaryKey Long id, String status,
        @Join(attribute = "referrer") Optional<CustomerView> customer,
        @Child(foreignKey = "order.id") List<GqlLine> lines,
        @Child(through = "tags") List<String> tags) {}
