package com.rey.modelquery.tck.gql;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;

@QueryModel(root = GqlNodeEntity.class)
public record GqlAncestor(@PrimaryKey Integer tenantId, @PrimaryKey Long id, Long parentId) {}
