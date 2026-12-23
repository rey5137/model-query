package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.Discriminator;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.SourceModel;
import com.rey.modelquery.annotations.Window;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.tck.col.OrderEntity;

/** A source whose discriminator has the name of the entity attribute its windows read (AC-SRC-91). */
@SourceModel(root = OrderEntity.class)
public record StatusRankedOrder(
        @PrimaryKey @Discriminator("ORDER") String status,
        @PrimaryKey Long id,
        @Window(function = WindowFunction.RANK, orderBy = "status") Long rank,
        @Window(function = WindowFunction.RANK, partitionBy = "status", orderBy = "id") Long position,
        @Window(function = WindowFunction.LAG, argument = "status", fallback = "status", orderBy = "id")
        String previous) {}
