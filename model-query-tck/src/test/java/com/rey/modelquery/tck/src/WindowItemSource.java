package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.SourceModel;
import com.rey.modelquery.annotations.Window;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.tck.col.OrderItemEntity;

@SourceModel(root = OrderItemEntity.class)
public record WindowItemSource(
        @PrimaryKey Long id,
        @Window(function = WindowFunction.LAG, argument = "quantity", orderBy = "id",
                fallbackValue = "-8") Integer previousQuantity,
        @Window(function = WindowFunction.LEAD, argument = "quantity", orderBy = "id",
                fallbackValue = "-9") Integer nextQuantity,
        @Window(function = WindowFunction.LAG, argument = "id", orderBy = "id",
                fallbackValue = "-5000000000") Long previousId,
        @Window(function = WindowFunction.LEAD, argument = "id", orderBy = "id",
                fallbackValue = "5000000000") Long nextId) {}
