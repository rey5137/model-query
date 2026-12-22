package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import java.util.List;
import java.util.Optional;

/** A package-private class model whose join and child have no public getter. */
@QueryModel(root = AuditOrderEntity.class)
class PkgOrderPlainBean {
    @PrimaryKey private Long id;
    @Join private Optional<PkgCustomerRecord> customer;
    @Child(key = "id", foreignKey = "orderId") private List<AuditLineView> lines;

    public Long getId() { return id; }
    void setId(Long id) { this.id = id; }
    void setCustomer(Optional<PkgCustomerRecord> customer) { this.customer = customer; }
    void setLines(List<AuditLineView> lines) { this.lines = lines; }

    Optional<PkgCustomerRecord> getCustomer() { return customer; }

    int lineCount() { return lines.size(); }
}
