package com.rey.modelquery.tck.gql;

import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import java.util.Optional;

@QueryModel(root = GqlNodeEntity.class, generateSelectSets = false)
public record GqlNode(@PrimaryKey Integer tenantId, @PrimaryKey Long id, @Join Optional<GqlParent> parent) {}
