package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.SourceModel;
import com.rey.modelquery.annotations.Window;
import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.tck.col.OrderEntity;
import java.math.BigDecimal;

/** Order by status so the positional windows need a tie-breaker. */
@SourceModel(root = OrderEntity.class)
public record WindowMoreSource(
        @PrimaryKey Long id,
        @Window(function = WindowFunction.NTILE, buckets = 7, orderBy = "status") Long bucketNumber,
        @Window(function = WindowFunction.PERCENT_RANK, orderBy = "status") Double peerRank,
        @Window(function = WindowFunction.CUME_DIST, orderBy = "status") Double distribution,
        @Window(function = WindowFunction.NTH_VALUE, argument = "id", nth = 2, orderBy = "status",
                frame = WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_UNBOUNDED_FOLLOWING) Long secondId,
        @Window(function = WindowFunction.LAG, argument = "id", offset = 4, orderBy = "status") Long lagId,
        @Window(function = WindowFunction.LEAD, argument = "id", offset = 3, orderBy = "status") Long leadId,
        @Window(function = WindowFunction.LAG, argument = "referrerId", offset = 2, fallback = "id",
                orderBy = "status") Long lagRef,
        @Window(function = WindowFunction.LEAD, argument = "referrerId", offset = 2, fallback = "id",
                orderBy = "status") Long leadRef,
        @Window(function = WindowFunction.LAG, argument = "total", offset = 4, fallbackValue = "-7",
                orderBy = "status") BigDecimal lagAmount,
        @Window(function = WindowFunction.LEAD, argument = "status", fallbackValue = "end",
                orderBy = "status") String leadStatus) {}
