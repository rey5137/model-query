package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;

/** A class model whose computed getters read fields with and without getters of their own. */
@QueryModel(root = AuditOrderEntity.class)
public class AuditDisplayView {
    @PrimaryKey private Long id;
    private Long total;
    private String notes;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public void setTotal(Long total) { this.total = total; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }

    public String getDisplay() { return notes + " " + total; }

    public boolean isFlagged() { return total != null && total > 0; }

    @Override
    public boolean equals(Object other) {
        return other instanceof AuditDisplayView view && getDisplay().equals(view.getDisplay());
    }

    @Override
    public int hashCode() {
        return getDisplay().hashCode();
    }

    @Override
    public String toString() {
        return getDisplay();
    }
}
