package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;

/** A record whose overridden accessor reads another component. */
@QueryModel(root = AuditOrderEntity.class)
public record AuditDisplayRecord(@PrimaryKey Long id, Long total, String notes) {
    @Override
    public String notes() {
        return notes + " " + total;
    }
}
