package com.rey.modelquery.tck.col;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Four tied rows whose declared query key k is 1, 2, NULL or 3 (D-298). */
@Entity
@Table(name = "nullable_key_rows")
public class NullableKeyEntity {
    @Id
    Long id;

    Integer k;

    Integer bucket;
}
