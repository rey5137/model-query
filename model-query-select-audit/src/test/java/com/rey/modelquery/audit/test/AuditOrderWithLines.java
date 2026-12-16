package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import java.util.List;

@QueryModel(root = AuditOrderEntity.class)
public class AuditOrderWithLines {
    @PrimaryKey private Long id;
    @Child(key = "id", foreignKey = "orderId") private List<AuditLineView> lines;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public List<AuditLineView> getLines() { return lines; }
    public void setLines(List<AuditLineView> lines) { this.lines = lines; }
}
