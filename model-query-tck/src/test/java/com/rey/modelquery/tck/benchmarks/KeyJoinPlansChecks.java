package com.rey.modelquery.tck.benchmarks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Route;
import com.rey.modelquery.tck.harness.TckTarget;
import org.junit.jupiter.api.Test;

class KeyJoinPlansChecks {
    @Test
    void captures_both_versions_on_each_server() {
        assertThat(KeyJoinPlans.targets()).containsExactly(TckTarget.postgresql("14"), TckTarget.postgresql("17"),
                TckTarget.mysql("8.0.31"), TckTarget.mysql("8.4"));
    }

    @Test
    void uses_the_page_probe_and_export_page_size_as_plan_binds() {
        assertThat(KeyJoinPlans.binds(Route.PAGE, "select id from example fetch first ? rows only", 50))
                .containsExactly(KeyJoinRoutes.PAGE_SIZE + 1);
        assertThat(KeyJoinPlans.binds(Route.PAGE, "select id from example offset ? rows fetch first ? rows only", 50))
                .containsExactly(0, KeyJoinRoutes.PAGE_SIZE + 1);
        assertThat(KeyJoinPlans.binds(Route.PAGE, "select id from example limit ?,?", 50))
                .containsExactly(0, KeyJoinRoutes.PAGE_SIZE + 1);
        assertThat(KeyJoinPlans.binds(Route.INLINE_TOTAL,
                "select id from (select id from example fetch first 50 rows only) rows", 50)).isEmpty();
        assertThat(KeyJoinPlans.binds(Route.EXPORT, "select id from example limit ?", 50))
                .containsExactly(26);
        assertThat(KeyJoinPlans.binds(Route.EXPORT, "select id from example limit ?,?", 100_000, 1))
                .containsExactly(50_001, 50_001);
        assertThat(KeyJoinPlans.binds(Route.EXPORT,
                "select rows.id from (select id from example limit 50001) rows order by 1", 100_000)).isEmpty();
        assertThat(KeyJoinPlans.binds(Route.EXPORT,
                "select rows.id from (select id from example limit 50001,50001) rows order by 1",
                100_000, 1)).isEmpty();
        assertThatThrownBy(() -> KeyJoinPlans.binds(Route.EXPORT,
                "select rows.id from (select id from example fetch first 2000 rows only) rows", 100_000))
                .hasMessageContaining("unexpected bind shape");
        assertThat(KeyJoinPlans.binds(Route.COUNT, "select count(*) from example", 50)).isEmpty();
    }

    @Test
    void binds_the_duplicate_flag_before_the_payload_parameters() {
        String flag = "(select case when count(distinct s.code)<>count(s.code) "
                + "then cast(? as signed) else cast(? as signed) end from " + KeyJoinDatabase.SKU_TABLE + " s)";
        assertThat(KeyJoinPlans.binds(Route.COUNT, "select " + flag + ", count(*) from example", 50))
                .containsExactly(1, 0);
        assertThat(KeyJoinPlans.binds(Route.EXPORT, "select " + flag + ", id from example limit ?,?", 50, 1))
                .containsExactly(1, 0, 26, 26);
    }

    @Test
    void explains_both_grouped_count_shapes() {
        assertThat(KeyJoinPlans.binds(Route.GROUPED_COUNT,
                "select count(*) from (select s.code from sku s group by s.code) g(c0)", 50)).isEmpty();
        assertThat(KeyJoinPlans.binds(Route.GROUPED_COUNT,
                "select g.total from (select s.code from sku s group by s.code fetch first 1 rows only) g", 50))
                .isEmpty();
        assertThatThrownBy(() -> KeyJoinPlans.binds(Route.GROUPED_COUNT,
                "select count(*) from (select s.code from sku s) g", 50))
                .hasMessageContaining("unexpected bind shape");
    }

    @Test
    void rejects_a_changed_bind_shape_instead_of_explaining_a_different_query() {
        assertThatThrownBy(() -> KeyJoinPlans.binds(Route.PAGE, "select id from example where id = ? limit ?", 50))
                .hasMessageContaining("unexpected bind shape");
        assertThatThrownBy(() -> KeyJoinPlans.binds(Route.COUNT, "select count(*) from example where id = ?", 50))
                .hasMessageContaining("unexpected bind shape");
    }
}
