package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;

/** Outer query model over {@link PeerRankedFolder} (AC-SRC-29, AC-SRC-70, AC-SRC-88). */
@QueryModel(root = PeerRankedFolder.class)
public record PeerRankedFolderRow(@PrimaryKey Long id, Long parentId, String name, Integer level, Long rank) {}
