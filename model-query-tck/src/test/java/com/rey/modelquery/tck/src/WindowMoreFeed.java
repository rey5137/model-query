package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import java.math.BigDecimal;

/** The CTE columns in the order of the JDBC comparison. */
@QueryModel(root = WindowMoreSource.class)
public record WindowMoreFeed(
        @PrimaryKey Long id, Long bucketNumber, Double peerRank, Double distribution, Long secondId,
        Long lagId, Long leadId, Long lagRef, Long leadRef, BigDecimal lagAmount, String leadStatus) {}
