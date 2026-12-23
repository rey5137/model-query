package com.rey.modelquery.core;

import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Definition-time treated-node contracts (R-COL-34). */
class TreatDefinitionTest {

    static class Payment {}
    static class CardPayment extends Payment {}
    static class PremiumCardPayment extends CardPayment {}
    static class Model {}

    private static final TableField<Payment, Payment> ROOT = TableField.root(Payment.class);

    @Test
    void ac_col_48_count_names_treated_roots_and_joins_from_the_subtype() {
        assertThat(Agg.count(ROOT.treat(CardPayment.class)).name()).isEqualTo("count(cardPayment)");
        TableField<Payment, Payment> join = TableField.join(ROOT, "other", LEFT);
        assertThat(Agg.count(join.treat(CardPayment.class)).name()).isEqualTo("count(cardPayment)");
        assertThat(Agg.count(ROOT).name()).isEqualTo("count(Payment)");
        assertThat(Agg.count(join).name()).isEqualTo("count(other)");
    }

    @Test
    void ac_col_48_improper_root_subtype_treat_of_treat_and_source_root_are_mq1106() {
        assertMq(MqCode.MQ1106, () -> ROOT.treat(Payment.class));
        assertMq(MqCode.MQ1106, () -> ROOT.treat(CardPayment.class).treat(PremiumCardPayment.class));
        assertMq(MqCode.MQ1106, () -> TableField.source(Payment.class).treat(CardPayment.class));
        assertMq(MqCode.MQ1106, () -> TableField.source(Payment.class).named("payments").treat(CardPayment.class));
    }

    @Test
    void ac_col_48_all_treated_root_modifiers_are_mq1104() {
        var treated = ROOT.treat(CardPayment.class);
        var id = ColumnField.of(Model.class, TableField.root(CardPayment.class), "id", Long.class);
        assertMq(MqCode.MQ1104, () -> treated.as("card"));
        assertMq(MqCode.MQ1104, () -> treated.on((from, cb) -> cb.conjunction()));
        assertMq(MqCode.MQ1104, () -> treated.presentBy(PrimaryKey.of(id)));
    }

    @Test
    void ac_col_48_join_modifiers_precede_treat_and_presence_metadata_survives_copies() {
        TableField<Payment, Payment> join = TableField.join(ROOT, "other", LEFT);
        var id = ColumnField.of(Model.class, TableField.root(CardPayment.class), "id", Long.class);
        var key = PrimaryKey.of(id);
        var treated = join.as("card").on((from, cb) -> cb.conjunction()).treat(CardPayment.class);
        assertMq(MqCode.MQ1106, () -> treated.as("again"));
        assertMq(MqCode.MQ1106, () -> treated.on((from, cb) -> cb.conjunction()));
        var present = treated.presentBy(key);
        assertThat(present).isEqualTo(treated);
        assertMq(MqCode.MQ1106, () -> present.named("card"));
        assertThat(join.named("card").treat(CardPayment.class).presentBy(key).presenceKey()).isSameAs(key);
        assertThat(present.withParent(join).presenceKey()).isSameAs(key);
        assertThat(join.presentBy(key).treat(CardPayment.class).presenceKey()).isSameAs(key);
    }

    @Test
    void ac_col_48_a_treated_root_is_named_before_its_treat() {
        assertMq(MqCode.MQ1106, () -> ROOT.treat(CardPayment.class).named("card"));
        assertThat(ROOT.named("card").treat(CardPayment.class)).isNotNull();
    }

    @Test
    void ac_col_77_a_treat_of_an_entity_joins_root_is_mq1106_and_says_why() {
        var root = ColumnField.of(Model.class, TableField.root(Model.class), "paymentId", Long.class);
        for (JoinKind kind : JoinKind.values()) {
            var paid = EntityJoin.of("paid", Payment.class, kind, List.of(EntityJoin.on(root, "id")));
            for (TableField<?, Payment> joined : List.of(paid.root(), paid.root().named("payment"))) {
                assertThatThrownBy(() -> joined.treat(CardPayment.class))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1106))
                        .hasMessageContaining("treat(CardPayment.class) on the root of the entity join 'paid'")
                        .hasMessageContaining("join CardPayment itself");
            }
            // A to-one below the join's root is an association join, which a treat may narrow (R-COL-34).
            assertThat(TableField.<Payment, Payment>join(paid.root(), "other", LEFT).treat(CardPayment.class))
                    .isNotNull();
        }
    }

    @Test
    void ac_col_77_a_treat_moved_onto_an_entity_joins_root_is_mq1106_and_says_why() {
        var paid = EntityJoin.of("paid", Payment.class, JoinKind.LEFT, List.of(EntityJoin.on(
                ColumnField.of(Model.class, TableField.root(Model.class), "paymentId", Long.class), "id")));
        var treat = ROOT.treat(CardPayment.class);
        // As a generated class re-roots a nested model's treat, and as the engine re-roots a filter's path.
        for (Runnable moved : List.<Runnable>of(() -> treat.withParent(paid.root()),
                () -> treat.withParent(paid.root().named("payment")), () -> treat.under(paid.root()),
                () -> TableField.<CardPayment, Payment>join(treat, "other", LEFT).under(paid.root()))) {
            assertThatThrownBy(moved::run)
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1106))
                    .hasMessageContaining("treat(CardPayment.class) on the root of the entity join 'paid'")
                    .hasMessageContaining("join CardPayment itself");
        }
        // A treat of a to-one moves below the join's root with it.
        var other = TableField.<Payment, Payment>join(ROOT, "other", LEFT);
        assertThat(other.treat(CardPayment.class).under(paid.root()).parent().parent()).isEqualTo(paid.root());
        assertThat(treat.withParent(other).parent()).isEqualTo(other);
    }

    private static void assertMq(MqCode code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(code));
    }
}
