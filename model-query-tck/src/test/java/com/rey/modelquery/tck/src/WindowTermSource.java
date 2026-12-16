package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.SourceModel;
import com.rey.modelquery.annotations.Window;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.tck.col.OrderEntity;

/** Even identical converters on both operands rule out a term fallback. */
@SourceModel(root = OrderEntity.class)
public record WindowTermSource(
        @PrimaryKey Long id,
        @Window(function = WindowFunction.LAG, argument = "status", fallback = "status", orderBy = "id")
        String previous) {}
