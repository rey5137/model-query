package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.JoinEntity;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.col.OrderEntity;

/** An order and a copy of itself joined on its id, whose to-one paths only a filter reads (AC-EXE-35). */
@QueryModel(root = OrderEntity.class)
@JoinEntity(name = "copy", entity = OrderEntity.class, on = @JoinEntity.On(column = "id"))
public record OrderCopy(@PrimaryKey Long id) {}
