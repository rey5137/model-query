package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;

/** Reads the term fallback in isolation from the literal fallback. */
@QueryModel(root = WindowTermSource.class)
public record WindowTermFeed(@PrimaryKey Long id, String previous) {}
