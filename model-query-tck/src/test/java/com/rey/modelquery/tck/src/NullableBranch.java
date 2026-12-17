package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.SourceModel;
import com.rey.modelquery.tck.col.NullableSortEntity;

/** Overlapping branches without a discriminator (AC-SRC-07). */
@SourceModel(root = NullableSortEntity.class)
public record NullableBranch(@PrimaryKey Long id, String sortText) {}
