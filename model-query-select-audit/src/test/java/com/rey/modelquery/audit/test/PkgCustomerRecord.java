package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;

/** A package-private joined model. */
@QueryModel(root = AuditCustomerEntity.class)
record PkgCustomerRecord(@PrimaryKey Long id, String name) {}
