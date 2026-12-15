package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import java.util.Optional;

@QueryModel(root = AuditOrderEntity.class)
public record AuditJoinedCustomerOrderView(@PrimaryKey Long id, @Join Optional<AuditChildCustomerView> customer) {}
