package com.rey.modelquery.tck.gql;

import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import java.util.Optional;

@QueryModel(root = GqlNodeEntity.class)
public record GqlParent(@PrimaryKey Integer tenantId, @PrimaryKey Long id, 
        @com.rey.modelquery.annotations.Column(attribute = "parentId") Long payload,
        @Join Optional<GqlAncestor> parent) {}
