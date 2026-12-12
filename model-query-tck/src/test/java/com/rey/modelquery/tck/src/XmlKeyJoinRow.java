package com.rey.modelquery.tck.src;

import com.rey.modelquery.annotations.Column;
import com.rey.modelquery.annotations.FilterColumn;
import com.rey.modelquery.annotations.JoinEntity;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.tck.src.KeyJoinFixture.OrderLine;
import com.rey.modelquery.tck.src.KeyJoinFixture.XmlKeys;

@QueryModel(root = OrderLine.class)
@FilterColumn(name = "skuCode", path = "skuCode")
@JoinEntity(name = "xmlKey", entity = XmlKeys.class,
        on = @JoinEntity.On(column = "skuCode", attribute = "ignoredAnnotation"),
        keyValidation = KeyJoinValidation.CHECK)
public record XmlKeyJoinRow(@PrimaryKey Long id, @Column(entityJoin = "xmlKey", attribute = "id") Long targetId) {
}
