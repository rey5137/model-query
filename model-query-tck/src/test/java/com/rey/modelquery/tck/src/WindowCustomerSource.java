package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.SourceModel;
import com.rey.modelquery.annotations.Window;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.tck.col.CustomerEntity;

@SourceModel(root = CustomerEntity.class)
public record WindowCustomerSource(
        @PrimaryKey Long id,
        @Window(function = WindowFunction.LAG, argument = "vip", orderBy = "id",
                fallbackValue = "true") Boolean previousVip,
        @Window(function = WindowFunction.LEAD, argument = "vip", orderBy = "id",
                fallbackValue = "false") Boolean nextVip) {}
