package shop;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.Row;
import com.rey.modelquery.core.RowMapper;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import javax.annotation.processing.Generated;

@Generated("com.rey.modelquery.processor.ModelQueryProcessor")
public final class QOrderSummary {
    public static final TableField<OrderEntity, OrderEntity> ROOT = TableField.root(OrderEntity.class);

    public static final OrderedColumnField<OrderSummary, OrderEntity, Long> ID = ColumnField.of(OrderSummary.class,
            ROOT, "id", Long.class).named("id");

    public static final OrderedColumnField<OrderSummary, OrderEntity, String> STATUS = ColumnField.of(OrderSummary.class,
            ROOT, "status", String.class).named("status");

    public static final OrderedColumnField<OrderSummary, OrderEntity, String> CITY = ColumnField.of(OrderSummary.class,
            ROOT, "address.city", String.class).named("city");

    public static final OrderedColumnField<OrderSummary, OrderEntity, String> NOTES = ColumnField.of(OrderSummary.class,
            ROOT, "notes", String.class).named("notes");

    public static final SelectSet<OrderSummary> ALL = SelectSet.of(ID, STATUS, CITY, NOTES);

    public static final SelectSet<OrderSummary> DEFAULT = ALL.without(NOTES);

    public static final PrimaryKey<OrderSummary, Long> KEY = PrimaryKey.of(ID);

    public static final RowMapper<OrderSummary> MAPPER = QOrderSummary::map;

    private QOrderSummary() {
    }

    public static ModelQuery.Builder<OrderEntity, Long, OrderSummary> query() {
        return ModelQuery.builder(ROOT, MAPPER).primaryKey(KEY);
    }

    private static OrderSummary map(Row row) {
        return new OrderSummary(row.required(ID, "OrderSummary.id"), row.get(STATUS), row.get(CITY),
                row.get(NOTES), null);
    }

    /**
     * This model's fields by name, built on the first call ({@code R-GEN-32}); incubating.
     */
    @Incubating
    public static FieldIndex<OrderSummary> fields() {
        return Index.INSTANCE;
    }

    @Incubating
    public static ModelDelete.Builder<OrderEntity, Long, OrderSummary> delete() {
        return ModelDelete.builder(ROOT).primaryKey(KEY);
    }

    private static final class Index {
        static final FieldIndex<OrderSummary> INSTANCE = FieldIndex.builder(OrderSummary.class)
                .select(ID, STATUS, CITY, NOTES)
                .set("ALL", ALL)
                .set("DEFAULT", DEFAULT)
                .build();
    }
}
