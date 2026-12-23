package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.SourceModel;
import com.rey.modelquery.annotations.Window;
import com.rey.modelquery.annotations.WindowFunction;

/**
 * Ungrouped windowed source over {@link FolderNode} whose window ties peers, so a plain walk may be ranked by it: where
 * {@link RankedFolderNode} numbers rows and is refused over one (AC-SRC-29, AC-SRC-88).
 */
@SourceModel(root = FolderNode.class)
public record PeerRankedFolder(
        @PrimaryKey Long id,
        Long parentId,
        String name,
        Integer level,
        @Window(function = WindowFunction.RANK, orderBy = "level desc") Long rank) {}
