package com.rey.modelquery.jpa.vendor;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.jpa.spi.ProviderSupport.PhysicalKey;
import java.sql.SQLException;
import java.util.Set;
import org.junit.jupiter.api.Test;

class KeyCatalogsTest {

    @Test
    void ac_vnd_26_catalog_hooks_are_available_only_on_postgres_and_mysql() {
        for (BuiltInProfile profile : BuiltInProfile.values()) {
            boolean supported = switch (profile) {
                case POSTGRESQL, MYSQL, MYSQL_CURSOR_FETCH -> true;
                default -> false;
            };
            assertThat(profile.keyCatalog().isPresent()).as("%s", profile).isEqualTo(supported);
        }
    }

    @Test
    void ac_vnd_26_ambiguous_or_non_identifier_mappings_keep_the_check() throws SQLException {
        for (PhysicalKey key : Set.of(new PhysicalKey("skus", Set.of("Äcode")),
                new PhysicalKey("Äskus", Set.of("code")), new PhysicalKey("(select code from skus)", Set.of("code")),
                new PhysicalKey("skus", Set.of("code", "CODE")), new PhysicalKey("skus", Set.of()))) {
            assertThat(KeyCatalogs.postgres(null, key)).isEmpty();
            assertThat(KeyCatalogs.mysql(null, key)).isEmpty();
        }
    }
}
