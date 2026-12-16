package com.rey.modelquery.tck.pag;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.NullPrecedence;
import com.rey.modelquery.core.OrderField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.col.NullableKeyEntity;
import java.util.List;

/** The same order and key combinations for pages and export (AC-PAG-34). */
record NullableKeyCase(PrimaryKey<Row, ?> key, OrderField<Row, ?> order) {
    record Row(Long id, Integer k, Integer bucket) {}

    static final TableField<NullableKeyEntity, NullableKeyEntity> ROOT = TableField.root(NullableKeyEntity.class);
    static final ColumnField<Row, NullableKeyEntity, Long> ID = ColumnField.of(Row.class, ROOT, "id", Long.class);
    static final ColumnField<Row, NullableKeyEntity, Integer> K =
            ColumnField.of(Row.class, ROOT, "k", Integer.class);
    private static final ColumnField<Row, NullableKeyEntity, Integer> BUCKET =
            ColumnField.of(Row.class, ROOT, "bucket", Integer.class);

    static List<NullableKeyCase> cases() {
        var single = PrimaryKey.of(K);
        var composite = PrimaryKey.composite(BUCKET, K);
        return List.of(new NullableKeyCase(single, K.asc()), new NullableKeyCase(single, K.desc()),
                new NullableKeyCase(single, BUCKET.asc()), new NullableKeyCase(single, BUCKET.desc()),
                new NullableKeyCase(composite, BUCKET.asc()), new NullableKeyCase(composite, K.desc()),
                new NullableKeyCase(single, K.asc().nullsFirst()), new NullableKeyCase(single, K.asc().nullsLast()),
                new NullableKeyCase(composite, K.desc().nullsFirst()),
                new NullableKeyCase(composite, K.desc().nullsLast()));
    }

    MqCode expected() {
        return order.nulls() == NullPrecedence.DEFAULT ? MqCode.MQ2202 : MqCode.MQ2201;
    }

    ModelQuery<NullableKeyEntity, ?, Row> query(Long... ids) {
        return ModelQuery.builder(ROOT, row -> new Row(row.get(ID), row.get(K), row.get(BUCKET)))
                .select(SelectSet.of(ID, K, BUCKET)).primaryKey(key).where(f -> f.in(ID, List.of(ids)))
                .orderBy(order).keyset().build();
    }
}
