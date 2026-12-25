package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The conflict-clause checks an insert makes against the vendor's profile facts (R-WRT-52, R-VND-14). */
class InsertChecksTest {

    @Test
    void ac_wrt_45_a_vendor_whose_profile_lacks_the_fact_refuses_on_constraint_and_the_arbiter() {
        assertThatCode(() -> InsertChecks.checkConstraint("Insert", "uq_item_sku", true)).doesNotThrowAnyException();
        assertThatThrownBy(() -> InsertChecks.checkConstraint("Insert", "uq_item_sku", false))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(MqCode.MQ1804);
                    assertThat(e.getMessage()).contains("VendorProfile#conflictOnConstraint()");
                });

        assertThatCode(() -> InsertChecks.checkArbiter("Insert", true)).doesNotThrowAnyException();
        assertThatThrownBy(() -> InsertChecks.checkArbiter("Insert", false))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(MqCode.MQ1804);
                    assertThat(e.getMessage()).contains("VendorProfile#conflictArbiterPredicate()");
                });
    }

    /** A partial unique index has no JPA mapping, so an arbiter's key is not checked against the declared keys. */
    @Test
    void ac_wrt_45_an_arbiter_target_skips_the_check_against_the_mappings_declared_unique_keys() {
        List<Set<String>> declared = List.of(Set.of("id"));
        assertThatCode(() -> InsertChecks.checkConflict("Insert", List.of("sku"), declared, true, false))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> InsertChecks.checkConflict("Insert", List.of("sku"), declared, true, true))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(MqCode.MQ1804);
                    assertThat(e.getMessage()).contains("onConflict[sku] names no unique key of the mapping");
                });
    }

    @Test
    void ac_wrt_53_a_where_reading_one_assignment_of_several_columns_names_it_and_the_way_out() {
        Map<String, List<String>> spot = Map.of("spot", List.of("spot.x", "spot.y"));
        assertThatCode(() -> InsertChecks.checkConflictWhere("Insert", spot, true, false)).doesNotThrowAnyException();
        assertThatThrownBy(() -> InsertChecks.checkConflictWhere("Insert", spot, false, false))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1804: Insert: the doUpdate(...) assigns spot as a whole, which writes several columns, "
                        + "[spot.x, spot.y], and its where reads spot or part of it; some databases would filter on "
                        + "the values already written to the earlier columns. Assign those columns one by one and "
                        + "filter on at most one of them, or filter on another column, or set "
                        + "ModelQueryConfig.conflictUpdateWhereOnAssignedColumns(true) "
                        + "(modelquery.bulk-write.conflict-update-where-on-assigned-columns) where the database reads "
                        + "the stored row");
        assertThatThrownBy(() -> InsertChecks.checkConflictWhere("Insert", spot, true, true))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1804: Insert: the doUpdate(...) assigns spot as a whole, which writes several columns, "
                        + "[spot.x, spot.y], and its where reads spot or part of it; this database would filter on "
                        + "the values already written to the earlier columns. Assign those columns one by one and "
                        + "filter on at most one of them, or filter on another column");
    }

    @Test
    void ac_wrt_56_a_where_reading_a_to_one_whose_columns_have_no_path_says_to_filter_on_another_column() {
        Map<String, List<String>> pair = Map.of("hold.pair", List.of("pair_x", "pair_y"));
        assertThatCode(() -> InsertChecks.checkConflictWhere("Insert", pair, true, false)).doesNotThrowAnyException();
        assertThatThrownBy(() -> InsertChecks.checkConflictWhere("Insert", pair, true, true))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1804: Insert: the doUpdate(...) assigns hold.pair as a whole, which writes several "
                        + "columns, [pair_x, pair_y], and its where reads hold.pair or part of it; this database "
                        + "would filter on the values already written to the earlier columns. Filter on another "
                        + "column");
    }

    @Test
    void ac_wrt_25_a_where_reading_two_separate_assignments_lists_them_and_one_assigned_column_runs() {
        var two = new LinkedHashMap<String, List<String>>();
        two.put("code", List.of("code"));
        assertThatCode(() -> InsertChecks.checkConflictWhere("Insert", two, false, true)).doesNotThrowAnyException();
        two.put("name", List.of("name"));
        assertThatCode(() -> InsertChecks.checkConflictWhere("Insert", two, true, false)).doesNotThrowAnyException();
        assertThatThrownBy(() -> InsertChecks.checkConflictWhere("Insert", two, false, false))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1804: Insert: the doUpdate(...) where reads [code, name], which the update also "
                        + "assigns; on some databases it would filter on the values the earlier assignments wrote. "
                        + "Filter on at most one of them, or set "
                        + "ModelQueryConfig.conflictUpdateWhereOnAssignedColumns(true) "
                        + "(modelquery.bulk-write.conflict-update-where-on-assigned-columns) where the database reads "
                        + "the stored row");
        assertThatThrownBy(() -> InsertChecks.checkConflictWhere("Insert", two, true, true))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessage("MQ1804: Insert: the doUpdate(...) where reads [code, name], which the update also "
                        + "assigns, and this database evaluates it per assignment, after the earlier assignments, so "
                        + "it would filter on the values they wrote; filter on at most one of them");
    }
}
