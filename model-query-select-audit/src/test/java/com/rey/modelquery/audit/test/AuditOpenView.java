package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;

/** A class model with a getter-less public column another class reads directly, and a getter-less private one. */
@QueryModel(root = AuditOrderEntity.class)
public class AuditOpenView {
    @PrimaryKey private Long id;
    public Long total;
    private String notes;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public void setTotal(Long total) { this.total = total; }
    public void setNotes(String notes) { this.notes = notes; }

    public String getLabel() { return "total " + total; }
}
