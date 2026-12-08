package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.Row;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.benchmarks.PosEntities.Cashier;
import com.rey.modelquery.tck.benchmarks.PosEntities.Sale;
import com.rey.modelquery.tck.benchmarks.PosEntities.SaleLine;
import com.rey.modelquery.tck.benchmarks.PosEntities.SaleStatus;
import com.rey.modelquery.tck.benchmarks.PosEntities.Store;
import com.rey.modelquery.tck.benchmarks.PosEntities.Terminal;
import jakarta.persistence.criteria.JoinType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** A parent (the 12-column flat sale) with one to-many child (its 3-6 sale lines). */
public final class FetchPlanQueries {

    private FetchPlanQueries() {}

    public record SaleWithLines(
            Long id, String receiptNumber, Instant saleTime, SaleStatus status, BigDecimal totalAmount,
            BigDecimal taxAmount, BigDecimal discountAmount, String note, Long storeId, Long terminalId,
            Long cashierId, Long itemCount, List<LineModel> lines) {

        public SaleWithLines withLines(List<LineModel> children) {
            return new SaleWithLines(id, receiptNumber, saleTime, status, totalAmount, taxAmount, discountAmount,
                    note, storeId, terminalId, cashierId, itemCount, List.copyOf(children));
        }
    }

    public record LineModel(Long id, Integer lineNumber, String productSku, BigDecimal quantity,
                            BigDecimal unitPrice, BigDecimal lineTotal) {}

    /** The hand-composed route's line row: the model plus the parent key it groups by. */
    public record KeyedLine(Long saleId, LineModel line) {}

    // ---- parent

    public static final TableField<Sale, Sale> ROOT = TableField.root(Sale.class);
    static final TableField<Sale, Store> STORE = TableField.join(ROOT, "store", JoinType.INNER);
    static final TableField<Sale, Terminal> TERMINAL = TableField.join(ROOT, "terminal", JoinType.INNER);
    static final TableField<Sale, Cashier> CASHIER = TableField.join(ROOT, "cashier", JoinType.INNER);

    public static final OrderedColumnField<SaleWithLines, Sale, Long> ID =
            ColumnField.of(SaleWithLines.class, ROOT, "id", Long.class);
    static final OrderedColumnField<SaleWithLines, Sale, String> RECEIPT =
            ColumnField.of(SaleWithLines.class, ROOT, "receiptNumber", String.class);
    static final OrderedColumnField<SaleWithLines, Sale, Instant> TIME =
            ColumnField.of(SaleWithLines.class, ROOT, "saleTime", Instant.class);
    static final ColumnField<SaleWithLines, Sale, SaleStatus> STATUS =
            ColumnField.of(SaleWithLines.class, ROOT, "status", SaleStatus.class);
    static final OrderedColumnField<SaleWithLines, Sale, BigDecimal> TOTAL =
            ColumnField.of(SaleWithLines.class, ROOT, "totalAmount", BigDecimal.class);
    static final OrderedColumnField<SaleWithLines, Sale, BigDecimal> TAX =
            ColumnField.of(SaleWithLines.class, ROOT, "taxAmount", BigDecimal.class);
    static final OrderedColumnField<SaleWithLines, Sale, BigDecimal> DISCOUNT =
            ColumnField.of(SaleWithLines.class, ROOT, "discountAmount", BigDecimal.class);
    static final OrderedColumnField<SaleWithLines, Sale, String> NOTE =
            ColumnField.of(SaleWithLines.class, ROOT, "note", String.class);
    static final OrderedColumnField<SaleWithLines, Store, Long> STORE_ID =
            ColumnField.of(SaleWithLines.class, STORE, "id", Long.class);
    static final OrderedColumnField<SaleWithLines, Terminal, Long> TERMINAL_ID =
            ColumnField.of(SaleWithLines.class, TERMINAL, "id", Long.class);
    static final OrderedColumnField<SaleWithLines, Cashier, Long> CASHIER_ID =
            ColumnField.of(SaleWithLines.class, CASHIER, "id", Long.class);
    static final OrderedColumnField<SaleWithLines, Sale, Long> ITEM_COUNT =
            ColumnField.of(SaleWithLines.class, ROOT, "itemCount", Long.class);

    static final SelectSet<SaleWithLines> PARENT_ALL = SelectSet.of(
            ID, RECEIPT, TIME, STATUS, TOTAL, TAX, DISCOUNT, NOTE, STORE_ID, TERMINAL_ID, CASHIER_ID, ITEM_COUNT);

    // ---- child

    static final TableField<SaleLine, SaleLine> LINE_ROOT = TableField.root(SaleLine.class);
    static final TableField<SaleLine, Sale> LINE_SALE = TableField.join(LINE_ROOT, "sale", JoinType.LEFT);

    static final OrderedColumnField<LineModel, SaleLine, Long> LINE_ID =
            ColumnField.of(LineModel.class, LINE_ROOT, "id", Long.class);
    static final OrderedColumnField<LineModel, SaleLine, Integer> LINE_NUMBER =
            ColumnField.of(LineModel.class, LINE_ROOT, "lineNumber", Integer.class);
    static final OrderedColumnField<LineModel, SaleLine, String> LINE_SKU =
            ColumnField.of(LineModel.class, LINE_ROOT, "productSku", String.class);
    static final OrderedColumnField<LineModel, SaleLine, BigDecimal> LINE_QTY =
            ColumnField.of(LineModel.class, LINE_ROOT, "quantity", BigDecimal.class);
    static final OrderedColumnField<LineModel, SaleLine, BigDecimal> LINE_PRICE =
            ColumnField.of(LineModel.class, LINE_ROOT, "unitPrice", BigDecimal.class);
    static final OrderedColumnField<LineModel, SaleLine, BigDecimal> LINE_TOTAL =
            ColumnField.of(LineModel.class, LINE_ROOT, "lineTotal", BigDecimal.class);
    static final OrderedColumnField<LineModel, Sale, Long> LINE_SALE_ID =
            ColumnField.of(LineModel.class, LINE_SALE, "id", Long.class);

    static final SelectSet<LineModel> LINE_ALL =
            SelectSet.of(LINE_ID, LINE_NUMBER, LINE_SKU, LINE_QTY, LINE_PRICE, LINE_TOTAL);

    static ModelQuery.Builder<SaleLine, Long, LineModel> lineBuilder() {
        return ModelQuery.builder(LINE_ROOT, row -> new LineModel(row.get(LINE_ID), row.get(LINE_NUMBER),
                        row.get(LINE_SKU), row.get(LINE_QTY), row.get(LINE_PRICE), row.get(LINE_TOTAL)))
                .select(LINE_ALL)
                .primaryKey(PrimaryKey.of(LINE_ID));
    }

    public static final ChildField<SaleWithLines, LineModel> LINES = new ChildField<>() {
        @Override public String name() { return "lines"; }
        @Override public ColumnField<SaleWithLines, ?, ?> key() { return ID; }
        @Override public Optional<ColumnField<LineModel, ?, ?>> foreignKey() { return Optional.of(LINE_SALE_ID); }
        @Override public Optional<TableField<?, ?>> through() { return Optional.empty(); }
        @Override public boolean isToMany() { return true; }
        @Override public ModelQuery.Builder<?, ?, LineModel> query() { return lineBuilder(); }
        @Override public SaleWithLines with(SaleWithLines parent, List<LineModel> children) {
            return parent.withLines(children);
        }
    };

    // ---- queries

    private static SaleWithLines parentRow(Row row) {
        return new SaleWithLines(row.get(ID), row.get(RECEIPT), row.get(TIME), row.get(STATUS), row.get(TOTAL),
                row.get(TAX), row.get(DISCOUNT), row.get(NOTE), row.get(STORE_ID), row.get(TERMINAL_ID),
                row.get(CASHIER_ID), row.get(ITEM_COUNT), List.of());
    }

    static ModelQuery.Builder<Sale, Long, SaleWithLines> parentBuilder(Runnable observeMapping) {
        return ModelQuery.builder(ROOT, observeMapping == null ? FetchPlanQueries::parentRow : row -> {
                    observeMapping.run();
                    return parentRow(row);
                })
                .select(PARENT_ALL)
                .primaryKey(PrimaryKey.of(ID))
                .orderBy(ID.asc());
    }

    /** Parent only, no plan: the flat (fast) path. */
    public static final ModelQuery<Sale, Long, SaleWithLines> PARENT_FLAT = parentBuilder(null).build();

    /** Parent with a plan that loads no child: the general path with zero child statements. */
    public static final ModelQuery<Sale, Long, SaleWithLines> PARENT_PLAN_NO_CHILD =
            parentWithoutChildren(null);

    /** Parent with one to-many child. */
    public static final ModelQuery<Sale, Long, SaleWithLines> PARENT_WITH_LINES =
            parentWithLines(null);

    static ModelQuery<Sale, Long, SaleWithLines> parentWithoutChildren(Runnable observeMapping) {
        return parentBuilder(observeMapping).fetch(FetchPlan.of(PARENT_ALL)).build();
    }

    static ModelQuery<Sale, Long, SaleWithLines> parentWithLines(Runnable observeMapping) {
        return parentBuilder(observeMapping)
                .fetch(FetchPlan.of(PARENT_ALL).child(LINES, FetchPlan.of(LINE_ALL))).build();
    }

    /** The hand-composed route's child read: lines of the given sales, each with its sale id (flat path). */
    public static ModelQuery<SaleLine, Long, KeyedLine> keyedLines(Collection<Long> saleIds) {
        return ModelQuery.builder(LINE_ROOT, row -> new KeyedLine(
                        row.get(KEYED_SALE_ID),
                        new LineModel(row.get(K_ID), row.get(K_NUMBER), row.get(K_SKU), row.get(K_QTY),
                                row.get(K_PRICE), row.get(K_TOTAL))))
                .select(SelectSet.of(K_ID, K_NUMBER, K_SKU, K_QTY, K_PRICE, K_TOTAL, KEYED_SALE_ID))
                .primaryKey(PrimaryKey.of(K_ID))
                .where(f -> f.in(KEYED_SALE_ID, saleIds))
                .build();
    }

    static final OrderedColumnField<KeyedLine, SaleLine, Long> K_ID =
            ColumnField.of(KeyedLine.class, LINE_ROOT, "id", Long.class);
    static final OrderedColumnField<KeyedLine, SaleLine, Integer> K_NUMBER =
            ColumnField.of(KeyedLine.class, LINE_ROOT, "lineNumber", Integer.class);
    static final OrderedColumnField<KeyedLine, SaleLine, String> K_SKU =
            ColumnField.of(KeyedLine.class, LINE_ROOT, "productSku", String.class);
    static final OrderedColumnField<KeyedLine, SaleLine, BigDecimal> K_QTY =
            ColumnField.of(KeyedLine.class, LINE_ROOT, "quantity", BigDecimal.class);
    static final OrderedColumnField<KeyedLine, SaleLine, BigDecimal> K_PRICE =
            ColumnField.of(KeyedLine.class, LINE_ROOT, "unitPrice", BigDecimal.class);
    static final OrderedColumnField<KeyedLine, SaleLine, BigDecimal> K_TOTAL =
            ColumnField.of(KeyedLine.class, LINE_ROOT, "lineTotal", BigDecimal.class);
    static final OrderedColumnField<KeyedLine, Sale, Long> KEYED_SALE_ID =
            ColumnField.of(KeyedLine.class, LINE_SALE, "id", Long.class);
}
