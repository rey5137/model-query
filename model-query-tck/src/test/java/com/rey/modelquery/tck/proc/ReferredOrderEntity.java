package com.rey.modelquery.tck.proc;

import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * {@code orders} mapped as if every order had a referrer, which two of three do not: a NULL that no mapping shows
 * (R-GEN-09).
 */
@Entity
@Table(name = "orders")
public class ReferredOrderEntity {
    @Id
    Long id;

    @Basic(optional = false)
    @Column(name = "referrer_id", insertable = false, updatable = false)
    Long referrerId;
}
