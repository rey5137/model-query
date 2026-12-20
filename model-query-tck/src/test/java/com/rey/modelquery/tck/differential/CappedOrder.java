package com.rey.modelquery.tck.differential;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Column;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.SourceModel;
import com.rey.modelquery.annotations.Window;
import com.rey.modelquery.annotations.WindowFunction;
import java.util.List;

@QueryModel(root = GeneratedEntities.Order.class)
record CappedOrder(@PrimaryKey Long id, @Child(foreignKey = "order.id") List<CappedItem> items) {}

@QueryModel(root = GeneratedEntities.Item.class)
record CappedItem(@PrimaryKey Long id, Integer groupKey) {}

@SourceModel(root = GeneratedEntities.Item.class)
record NumberedItem(@PrimaryKey Long id, Long parentId, Integer groupKey,
        @Window(function = WindowFunction.ROW_NUMBER, partitionBy = "parentId", orderBy = "id") Long positionInOrder) {}

@QueryModel(root = NumberedItem.class)
record ItemFeed(@PrimaryKey Long id, Long parentId, Integer groupKey, Long positionInOrder) {}
