package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.tck.differential.CorrelatedChildCatalogue.SALES;
import static com.rey.modelquery.tck.differential.CorrelatedChildCatalogue.STORE;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.NullPrecedence;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.differential.GeneratedEntities.Sale;
import jakarta.persistence.criteria.JoinType;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

enum CorrelatedChildRefusals {
    ENTITY, SOURCE, TREATED, PARAMETER, WHERE, ORDER, SELECTION, CUSTOMIZER, IMPLICIT, GROUPS,
    NO_LIFT, ESCAPED, TO_MANY;

    private static final class Subtype extends Sale {}

    MqCode code() {
        return switch (this) {
            case NO_LIFT -> MqCode.MQ1309;
            case ESCAPED -> MqCode.MQ1310;
            case TO_MANY -> MqCode.MQ1311;
            default -> MqCode.MQ1711;
        };
    }

    /** Each refusal on an empty parent page: refused before any statement, whatever the page would have held. */
    void page(ModelQueryExecutor<Sale> executor) {
        var id = QCorrelatedSale.ALTERNATE;
        var parent = QCorrelatedSale.query().where(f -> f.lt(id, 0L)).orderBy(id.asc());
        var plan = FetchPlan.of(QCorrelatedSale.ALL);
        var child = FetchPlan.of(QPromotionView.ALL);
        var field = QCorrelatedSale.PROMOTIONS;
        var captured = new AtomicReference<ColumnField<PromotionView, Sale, Long>>();
        ColumnField<CorrelatedSale, ?, Long> lift = id;
        switch (this) {
            case ENTITY -> {
                var peer = EntityJoin.of("peer", Sale.class, JoinKind.LEFT, List.of(EntityJoin.on(id, "id")));
                parent = parent.joinEntity(peer);
                lift = ColumnField.of(CorrelatedSale.class, peer.root(), "id", Long.class);
            }
            case SOURCE -> {
                var source = SourceQuery.builder(CorrelatedSale.class, SALES, SelectSet.of(id), PrimaryKey.of(id))
                        .build();
                var join = SourceJoin.of("peer", CorrelatedSale.class, JoinKind.LEFT, List.of(SourceJoin.on(id, id)));
                parent = parent.joinSource(join, source);
                lift = ColumnField.over(CorrelatedSale.class, join.root(), id);
            }
            case TREATED -> lift = ColumnField.of(CorrelatedSale.class, SALES.treat(Subtype.class), "id", Long.class);
            case PARAMETER -> {
                var key = ColumnField.of(CorrelatedSale.class, STORE, "id", Long.class);
                var param = QueryParam.of("store", Long.class);
                parent = parent.where(f -> f.lt(id, 0L).isNotNull(key))
                        .joinFilter(STORE, f -> f.compare(key, Op.EQ, Expr.param(param))).bind(param, 1L);
                lift = key;
            }
            case TO_MANY -> {
                var members = TableField.<GeneratedEntities.Store, Sale>join(STORE, "sales", JoinType.LEFT);
                lift = ColumnField.of(CorrelatedSale.class, members, "id", Long.class);
            }
            case CUSTOMIZER -> field = CorrelatedChildCatalogue.field(field.key(), () ->
                    QPromotionView.query().customize((spec, joins, query, cb, phase) -> captured.get().path(joins)));
            case ESCAPED -> {
                var escaped = new AtomicReference<ColumnField<SaleRef, Sale, Long>>();
                plan.child(QCorrelatedSale.EARLIER, FetchPlan.of(QSaleRef.ALL), (f, outer) -> {
                    escaped.set(outer.column(id));
                    return f.compare(QSaleRef.ID, Op.EQ, escaped.get());
                }, q -> q.unbounded());
                var standalone = QSaleRef.query().select(QSaleRef.ALL).orderBy(QSaleRef.ID.asc())
                        .where(f -> f.lt(QSaleRef.ID, 0L).compare(QSaleRef.ID, Op.EQ, escaped.get())).build();
                executor.page(standalone, PageSpec.of(0, 1), CountMode.NO_COUNT);
                return;
            }
            case SELECTION -> {
                plan.child(field, child, (f, outer) -> {
                    captured.set(outer.column(id));
                    return f.compare(QPromotionView.ID, Op.EQ, captured.get());
                }, q -> q.unbounded());
                child = FetchPlan.of(SelectSet.of(QPromotionView.ID, captured.get()));
            }
            default -> { }
        }
        var column = lift;
        var fetch = plan.child(field, child, (f, outer) -> {
            if (this == NO_LIFT) return f.gt(QPromotionView.ID, 0L);
            if (this == WHERE || this == ORDER || this == CUSTOMIZER) captured.set(outer.column(id));
            return f.compare(QPromotionView.ID, Op.EQ, outer.column(column));
        }, q -> switch (this) {
            case IMPLICIT -> q;
            case GROUPS -> q.unbounded().keyGroups(KeyGroups.by(Long.class, key -> key).assumeInRange());
            case WHERE -> q.unbounded().where(f -> f.compare(QPromotionView.ID, Op.EQ, captured.get()));
            case ORDER -> q.unbounded().orderBy(new OrderField<>(captured.get(), true, NullPrecedence.DEFAULT));
            default -> q.unbounded();
        });
        executor.page(parent.fetch(fetch).build(), PageSpec.of(0, 1), CountMode.NO_COUNT);
    }
}
