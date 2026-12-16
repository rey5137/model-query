package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.Selected;
import com.rey.modelquery.core.SelectSet;
import java.util.List;

@QueryModel(root = AuditOrderEntity.class)
public record AuditTaggedOrderView(@PrimaryKey Long id,
        @Child(through = "tags") List<String> tags,
        @Selected SelectSet<AuditTaggedOrderView> selected) {}
