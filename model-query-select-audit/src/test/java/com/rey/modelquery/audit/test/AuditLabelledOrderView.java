package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.Selected;
import com.rey.modelquery.core.SelectSet;
import java.util.Map;

@QueryModel(root = AuditOrderEntity.class)
public record AuditLabelledOrderView(@PrimaryKey Long id,
        @Child(through = "labels") Map<String, String> labels,
        @Selected SelectSet<AuditLabelledOrderView> selected) {}
