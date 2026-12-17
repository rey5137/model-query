package com.rey.modelquery.jpa.vendor;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.jpa.spi.SourceFeature;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class RecursiveSourceVersionTest {

    @Test
    void ac_src_70_h2_requires_a_known_version_at_least_2_3() {
        assertVersionGate(SourceFeature.RECURSIVE_DERIVED_READ);
        assertVersionGate(SourceFeature.CHECKED_TREE_READ);
    }

    private static void assertVersionGate(SourceFeature feature) {
        for (String version : new String[] {"1.4.200", "2.2.224", "2.2", "unknown", "2"}) {
            assertThat(BuiltInProfile.H2.sources(feature, Optional.of(version))).as(version).isFalse();
        }
        assertThat(BuiltInProfile.H2.sources(feature, Optional.empty())).isFalse();
        for (String version : new String[] {"2.3.0", "2.3.232", "2.5.252", "3.0"}) {
            assertThat(BuiltInProfile.H2.sources(feature, Optional.of(version))).as(version).isTrue();
        }
        assertThat(BuiltInProfile.POSTGRESQL.sources(feature, Optional.empty())).isTrue();
        assertThat(BuiltInProfile.MYSQL.sources(feature, Optional.empty())).isTrue();
        assertThat(BuiltInProfile.MYSQL_CURSOR_FETCH.sources(feature, Optional.empty())).isTrue();
        assertThat(BuiltInProfile.OTHER.sources(feature, Optional.empty())).isFalse();
    }
}
