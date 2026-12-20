package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.NullOrdering;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.spi.SourceFeature;
import com.rey.modelquery.jpa.spi.VendorProfile;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.differential.GeneratedEntities.Sale;
import com.rey.modelquery.tck.fch.FetchTestSupport;
import jakarta.persistence.Query;
import java.time.Duration;
import java.util.List;
import java.util.Map;

enum FirstPerParentRefusals {
    OPTIONAL(MqCode.MQ1715), RENDERER(MqCode.MQ4014), WINDOWS(MqCode.MQ4015);

    private final MqCode code;

    FirstPerParentRefusals(MqCode code) {
        this.code = code;
    }

    DifferentialRunner.Case test(GeneratedFixture fixture) {
        return new DifferentialRunner.Case("empty capped page " + name(), code.name(),
                path(fixture, true), List.of(path(fixture, false)));
    }

    private DifferentialRunner.Path path(GeneratedFixture fixture, boolean reference) {
        return new DifferentialRunner.Path(reference ? "per parent" : "ranked rounds",
                DifferentialRunner.Expected.REFUSAL, this == OPTIONAL ? ModelQueryDefinitionException.class
                        : ModelQueryConfigurationException.class, () -> {
                    try (var observation = new DifferentialObservation()) {
                        observation.capturePage(0);
                        Runnable work = () -> check(fixture, reference, observation);
                        if (this == RENDERER) JoinTestSupport.withoutServices(work);
                        else work.run();
                        assertThat(observation.finishPage()).isEmpty();
                        return new DifferentialRunner.Result(observation.snapshot(), List.of());
                    }
                });
    }

    private void check(GeneratedFixture fixture, boolean reference, DifferentialObservation observation) {
        var config = ModelQueryConfig.defaults();
        if (this == WINDOWS) config = config.vendorProfiles(List.of(
                new NoWindows(FetchTestSupport.profile(fixture.database()))));
        var source = DifferentialObservation.dataSource(
                JoinTestSupport.dataSource(fixture.database()), () -> observation);
        // Discovery is cached by factory. Neither leg can share the other's provider or first-run check.
        try (var factory = fixture.sessionFactory(source, Map.of()); var session = factory.openSession()) {
            var executor = ModelQueryExecutor.create(session, Sale.class, config);
            if (reference) executor = DifferentialHooks.reference(executor,
                    DifferentialHooks.Reference.FIRST_PER_PARENT);
            try {
                var field = this == OPTIONAL ? QCorrelatedSale.SINGLE : QCorrelatedSale.PROMOTIONS;
                var plan = FetchPlan.of(QCorrelatedSale.ALL).child(field, FetchPlan.of(QPromotionView.ALL),
                        (f, outer) -> f.compare(QPromotionView.STORE_ID, Op.EQ, outer.column(QCorrelatedSale.STORE_ID)),
                        c -> c.firstPerParent(1));
                var query = QCorrelatedSale.query().where(f -> f.eq(QCorrelatedSale.ALTERNATE, -1L))
                        .orderBy(QCorrelatedSale.ALTERNATE.asc()).fetch(plan).build();
                executor.page(query, PageSpec.of(0, 6), CountMode.NO_COUNT);
                throw new AssertionError("expected " + code);
            } catch (ModelQueryException e) {
                assertThat(e.code()).isEqualTo(code);
                observation.failed(e);
            }
        }
    }

    private record NoWindows(VendorProfile base) implements VendorProfile {
        @Override public DatabaseVendor vendor() { return base.vendor(); }
        @Override public int maxInListSize() { return base.maxInListSize(); }
        @Override public int maxBindParameters() { return base.maxBindParameters(); }
        @Override public void applyTimeout(Query query, Duration timeout) { base.applyTimeout(query, timeout); }
        @Override public NullOrdering defaultAscendingNullOrdering() { return base.defaultAscendingNullOrdering(); }
        @Override public boolean sources(SourceFeature feature) {
            return feature != SourceFeature.WINDOW && base.sources(feature);
        }
    }
}
