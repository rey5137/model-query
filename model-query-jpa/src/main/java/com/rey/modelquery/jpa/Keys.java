package com.rey.modelquery.jpa;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.Row;
import java.util.List;
import java.util.OptionalInt;

/**
 * What key-based reads and writes share: a row's key, the {@code IN} predicate over keys, and the most keys one
 * statement takes within the profile's limits. Immutable.
 *
 * @implSpec R-PAG-03, R-PAG-07, R-WRT-08, D-32, D-63
 */
final class Keys {

    private final int maxInListSize;
    private final int maxBindParameters;

    /** Clamps to the profile's IN-list and bind-parameter limits (R-VND-06). */
    Keys(int maxInListSize, int maxBindParameters) {
        this.maxInListSize = maxInListSize;
        this.maxBindParameters = maxBindParameters;
    }

    /**
     * The most keys one statement takes: {@code configured}, if any, within the largest power of two that fits the
     * IN-list limit and the bind-parameter limit once the statement's {@code ownBinds} are bound, at one bind per key
     * column (R-PAG-07, R-WRT-08, D-32, D-80). A provider that pads an IN list to the next power of two so stays
     * within the limits, a configured size below the clamp included. At least one, so a statement that alone passes
     * the bind limit is refused with {@code MQ1307} as it would be unsplit.
     */
    int clamp(int ownBinds, int keyColumns, OptionalInt configured) {
        int clamp = Math.max(1, Math.min(maxInListSize, (maxBindParameters - ownBinds) / keyColumns));
        return Math.max(1, Math.min(configured.orElse(Integer.MAX_VALUE), Integer.highestOneBit(clamp)));
    }

    /**
     * The row's primary key, read from the {@code Row} so it works for any model (R-PAG-03): the value of a
     * single-column key, the list of values of a composite one. Each is the attribute's value, before any converter,
     * so two keys a converter maps to one model value stay two keys (R-COL-11).
     *
     * @param label what the key belongs to, for the message
     * @throws ModelQueryExecutionException {@code MQ2201} when a key column is {@code null}
     */
    static <M> Object keyOf(Object label, PrimaryKey<M, ?> key, Row row) {
        List<ColumnField<M, ?, ?>> columns = key.columns();
        if (columns.size() == 1) {
            return keyValue(label, columns.get(0), row);
        }
        Object[] values = new Object[columns.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = keyValue(label, columns.get(i), row);
        }
        return List.of(values);
    }

    private static Object keyValue(Object label, ColumnField<?, ?, ?> column, Row row) {
        return keyValue(label, column, row.raw(column));
    }

    static Object keyValue(Object label, ColumnField<?, ?, ?> column, Object value) {
        if (value == null) {
            // A null key cannot identify a row for dedupe or for step 2 of primary-key-first paging.
            throw new ModelQueryExecutionException(MqCode.MQ2201, label + ": primary-key column "
                    + column.name() + " is null in a row; export and primary-key-first paging need a key "
                    + "that identifies every row");
        }
        return value;
    }
}
