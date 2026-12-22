package com.rey.modelquery.tck.proc;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;

/** A class model with a primitive field over a column that is NULL despite its mapping (R-GEN-09). */
@QueryModel(root = ReferredOrderEntity.class)
public class OrderNullView {

    @PrimaryKey
    private Long id;

    private long referrerId;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public long getReferrerId() {
        return referrerId;
    }

    public void setReferrerId(long referrerId) {
        this.referrerId = referrerId;
    }
}
