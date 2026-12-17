package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;

/** The complete row compared by each set operation (AC-SRC-07). */
@QueryModel(root = NullableBranch.class)
public record NullableFeed(@PrimaryKey Long id, String sortText) {}
