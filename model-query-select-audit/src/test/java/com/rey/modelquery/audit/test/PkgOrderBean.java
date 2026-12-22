package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import java.util.Optional;

/** A package-private class model with a join behind a public getter. */
@QueryModel(root = AuditOrderEntity.class)
class PkgOrderBean {
    @PrimaryKey private Long id;
    @Join private Optional<PkgCustomerRecord> customer;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Optional<PkgCustomerRecord> getCustomer() { return customer; }
    public void setCustomer(Optional<PkgCustomerRecord> customer) { this.customer = customer; }
}
