package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.Selected;
import com.rey.modelquery.core.SelectSet;
import java.util.List;
import java.util.Map;

/** A customer joined under an order, with a keyed and a correlated child the join plan loads (AC-INS-20). */
@QueryModel(root = AuditCustomerEntity.class)
public record AuditChildCustomerView(@PrimaryKey Long id, String name,
        @Child(key = "id", foreignKey = "orderId") List<AuditLineView> lines,
        @Child(correlated = true) List<AuditLineView> recent,
        @Child(through = "tags") List<String> tags,
        @Child(through = "labels") Map<String, String> labels,
        @Selected SelectSet<AuditChildCustomerView> selected) {}
