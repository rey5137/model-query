package com.rey.modelquery.tck.fch;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.col.CustomerEntity;
import java.time.LocalDateTime;
import java.util.List;

/** A customer and when it was created: a key-grouped child bounded on {@code createdAt} (R-FCH-18). */
@QueryModel(root = CustomerEntity.class)
public record StampedBuyer(@PrimaryKey Long id, LocalDateTime createdAt,
        @Child(foreignKey = "customer.id") List<OrderRef> orders) {

    public StampedBuyer(Long id, LocalDateTime createdAt) {
        this(id, createdAt, List.of());
    }
}
