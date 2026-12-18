package com.rey.modelquery.tck.gql;

import com.rey.modelquery.tck.col.CompositeNodeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/** The composite tree with a navigable parent, including a root with a null payload. */
@Entity
@Table(name = "composite_nodes")
@IdClass(CompositeNodeEntity.Key.class)
public class GqlNodeEntity {
    @Id
    @Column(name = "tenant_id")
    Integer tenantId;

    @Id
    Long id;

    @Column(name = "parent_id")
    Long parentId;

    @ManyToOne
    @JoinColumn(name = "tenant_id", referencedColumnName = "tenant_id", insertable = false, updatable = false)
    @JoinColumn(name = "parent_id", referencedColumnName = "id", insertable = false, updatable = false)
    GqlNodeEntity parent;
}
