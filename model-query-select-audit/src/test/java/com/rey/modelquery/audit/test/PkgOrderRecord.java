package com.rey.modelquery.audit.test;

import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import java.util.Optional;

/** A package-private record with a join. */
@QueryModel(root = AuditOrderEntity.class)
record PkgOrderRecord(@PrimaryKey Long id, @Join Optional<PkgCustomerRecord> customer) {}
