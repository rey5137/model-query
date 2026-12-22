package com.rey.modelquery.tck.gql;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.col.LabelEntity;
import java.util.List;

/** A label and its orders across the many-to-many. */
@QueryModel(root = LabelEntity.class)
public record GqlLabel(@PrimaryKey Long id, @Child(through = "orders") List<GqlOrder> orders) {}
