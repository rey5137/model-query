package com.rey.modelquery.tck.proc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import java.util.ArrayList;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** NULL read into a primitive field of a generated model (R-GEN-09). It does not depend on the vendor: H2 alone. */
class PrimitiveReadTest {

    @Test
    void ac_gen_56_null_into_a_primitive_field_is_mq2216_from_list_page_one_and_export() {
        // Orders 3 and 6 have a referrer, order 7 has none.
        var referred = query(List.of(3L, 6L));
        var mixed = query(List.of(3L, 6L, 7L));
        List<OrderNullView> exported = new ArrayList<>();
        try (var sf = JoinTestSupport.sessionFactory(
                JoinTestSupport.dataSource(TckDatabases.get(TckTarget.h2())), ReferredOrderEntity.class)) {
            sf.inSession(em -> {
                var executor = ModelQueryExecutor.create(em, ReferredOrderEntity.class, ModelQueryConfig.defaults());

                assertThat(executor.list(referred, Limit.unlimited()))
                        .extracting(OrderNullView::getId).containsExactly(3L, 6L);
                refused(() -> executor.list(mixed, Limit.unlimited()));
                refused(() -> executor.page(mixed, PageSpec.of(0, 5), CountMode.COUNT));
                refused(() -> executor.one(query(List.of(7L))));
                // The first page of two rows is delivered; the second holds order 7.
                refused(() -> executor.export(mixed, ExportOptions.of(2), page -> page, exported::add));
            });
        }
        assertThat(exported).extracting(OrderNullView::getId).containsExactly(3L, 6L);
    }

    private static ModelQuery<ReferredOrderEntity, Long, OrderNullView> query(List<Long> ids) {
        return QOrderNullView.query().select(QOrderNullView.ALL).orderBy(QOrderNullView.ID.asc())
                .where(f -> f.in(QOrderNullView.ID, ids)).build();
    }

    private static void refused(ThrowingCallable read) {
        assertThatThrownBy(read)
                .isExactlyInstanceOf(ModelQueryExecutionException.class)
                .hasMessage("MQ2216: OrderNullView.referrerId: column " + QOrderNullView.REFERRER_ID.name()
                        + " is NULL, and a primitive field can't hold it; use Long")
                .extracting(failure -> ((ModelQueryExecutionException) failure).code())
                .isEqualTo(MqCode.MQ2216);
    }
}
