package com.rey.modelquery.core;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.metamodel.ListAttribute;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.function.UnaryOperator;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which joins a path exists makes or refuses while building Criteria, before SQL (R-FLT-11, D-429). */
class ExistsJoinTest {

    @Entity
    @Table(name = "mq_scope_account")
    static class Account {
        @Id long id;
        @ElementCollection List<Entry> entries;
        @Embedded Contact contact;
    }

    @Embeddable
    static class Entry {
        long number;
        @ManyToOne Account owner;
        @ManyToOne Account agent;
        @Embedded Contact contact;
    }

    @Embeddable
    static class Contact {
        String name;
        @ManyToOne Account delegate;
    }

    private static final TableField<Account, Account> ROOT = TableField.root(Account.class);
    private static final TableField<Account, Entry> ENTRIES = TableField.join(ROOT, "entries", INNER);
    private static final TableField<Entry, Account> OWNER = TableField.join(ENTRIES, "owner", INNER);
    private static final TableField<Entry, Account> AGENT = TableField.join(ENTRIES, "agent", LEFT);
    private static final TableField<Account, Contact> CONTACT = TableField.join(ROOT, "contact", INNER);
    private static final ColumnField<Object, Account, Long> ID = ColumnField.of(Object.class, ROOT, "id", Long.class);
    private static final ColumnField<Object, Account, Long> OWNER_ID =
            ColumnField.of(Object.class, OWNER, "id", Long.class);

    private static SessionFactory factory;
    private JoinContext ctx;

    @BeforeAll
    static void start() {
        factory = new Configuration().setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:existsJoin")
                .addAnnotatedClass(Account.class).buildSessionFactory();
    }

    @AfterAll
    static void stop() {
        factory.close();
    }

    @BeforeEach
    void statement() {
        var cb = factory.getCriteriaBuilder();
        var query = cb.createQuery(Long.class);
        ctx = JoinContext.of(query.from(Account.class), cb, query, RenderOptions.portable());
    }

    private void render(UnaryOperator<Filters<Object>> where) {
        ConditionGroup.toPredicates(FilterGroup.collect(where), ctx);
    }

    private void refused(UnaryOperator<Filters<Object>> where, MqCode code, String... details) {
        assertThatThrownBy(() -> render(where)).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                failure -> assertThat(failure.code()).isEqualTo(code)).hasMessageContainingAll(details);
    }

    @Test
    void ac_flt_53_a_custom_term_under_boolean_groups_reads_the_write_target_again() {
        render(f -> f.exists(ENTRIES, i -> i.not(n -> n.or(a -> a.isNull(OWNER_ID),
                b -> b.isNotNull(OWNER_ID).add((joins, cb) -> {
                    assertThat(joins.root().isCorrelated()).isFalse();
                    return cb.conjunction();
                })))));
        assertThat(ctx.existsJoined()).contains(Account.class);
    }

    @Test
    void ac_flt_53_a_custom_operator_alone_reads_the_write_target_again() {
        var eq = FilterOperator.<Long>of("sameId", (op, x, y) -> op.cb().equal(x, y));
        var number = ColumnField.of(Object.class, ENTRIES, "number", Long.class);
        render(f -> f.notExists(ENTRIES, i -> i.op(eq, number, 1L)));
        assertThat(ctx.existsJoined()).contains(Account.class);
    }

    @Test
    void ac_flt_53_a_nested_callback_does_not_change_the_enclosing_typed_path() {
        var entries = ENTRIES.as("typed").on((entry, cb) -> {
            assertThat(((Join<?, ?>) entry).getParent().isCorrelated()).isTrue();
            return cb.conjunction();
        });
        var owner = TableField.<Entry, Account>join(entries, "owner", INNER);
        render(f -> f.exists(entries, i -> i.exists(owner, j -> j.add((joins, cb) -> {
            assertThat(joins.root().isCorrelated()).isTrue();
            return cb.conjunction();
        }))));
    }

    @Test
    void ac_flt_54_an_element_can_read_a_component_and_an_inner_to_one_beside_the_path() {
        var contact = TableField.<Entry, Contact>join(ENTRIES, "contact", LEFT);
        var agent = TableField.<Entry, Account>join(ENTRIES, "agent", INNER);
        render(f -> f.exists(ENTRIES, i -> i.exists(OWNER, j -> j.add((joins, cb) ->
                cb.and(cb.isNull(contact.resolve(joins).get("name")), cb.isNotNull(agent.resolve(joins)))))));
    }

    @Test
    void ac_flt_54_an_element_side_read_needs_an_inner_to_one() {
        refused(f -> f.exists(ENTRIES, i -> i.exists(OWNER, j -> j.add((joins, cb) ->
                cb.isNull(AGENT.resolve(joins))))), MqCode.MQ1325, "agent", "INNER");
    }

    @Test
    void ac_flt_54_an_existing_failure_in_a_later_term_wins() {
        refused(f -> f.exists(ENTRIES, i -> i.exists(OWNER, j -> j.add((joins, cb) -> cb.isNull(AGENT.resolve(joins)))
                .add((joins, cb) -> cb.isNull(ID.path(joins))))), MqCode.MQ1003, "Account");
    }

    @Test
    void ac_flt_55_a_to_many_below_a_repeated_element_names_the_direct_path() {
        var children = TableField.<Account, Entry>join(OWNER, "entries", INNER);
        refused(f -> f.exists(ENTRIES, i -> i.exists(ENTRIES, j -> j.exists(children))),
                MqCode.MQ1325, "repeated", "exists(entries.owner.entries, ...)");
    }

    @Test
    void ac_flt_56_a_raw_join_in_on_below_the_path_table_is_local() {
        var path = ENTRIES.as("qualified").on((entry, cb) -> cb.isNotNull(entry.join("agent", LEFT)));
        render(f -> f.exists(path));
    }

    @Test
    void ac_flt_56_a_raw_join_on_the_correlated_parent_is_refused() {
        var path = ENTRIES.as("qualified").on((entry, cb) ->
                cb.isNotNull(((Join<?, ?>) entry).getParent().join("entries")));
        refused(f -> f.exists(path), MqCode.MQ1325, "entries");
    }

    @Test
    void ac_flt_56_an_existing_failure_in_a_sibling_filter_wins_and_clears_the_pending_refusal() {
        var path = ENTRIES.as("qualified").on((entry, cb) ->
                cb.isNotNull(((Join<?, ?>) entry).getParent().join("entries")));
        refused(f -> f.exists(path).add((joins, cb) -> null), MqCode.MQ1305, "returned null");
        render(f -> f.exists(ENTRIES));
    }

    @Test
    void ac_flt_54_a_group_can_make_a_declared_inner_join_optional() {
        var agent = TableField.<Entry, Account>join(ENTRIES, "agent", INNER);
        refused(f -> f.exists(ENTRIES, i -> i.exists(OWNER, j -> j.not(n -> n.add((joins, cb) ->
                cb.isNull(agent.resolve(joins)))))), MqCode.MQ1325, "agent", "INNER", "LEFT", "outside");
    }

    @Test
    void ac_col_78_an_embeddable_with_on_cannot_be_left_joined_under_not() {
        var named = CONTACT.as("named").on((contact, cb) -> cb.isNotNull(contact.get("name")));
        var name = ColumnField.of(Object.class, named, "name", String.class);
        refused(f -> f.not(n -> n.isNull(name)), MqCode.MQ1108, "contact", "LEFT", "filter");
    }

    @Test
    void ac_flt_61_a_list_without_a_readable_member_cannot_prove_a_route() {
        for (boolean missing : List.of(true, false)) {
            var list = (ListAttribute<?, ?>) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {ListAttribute.class}, (proxy, method, args) -> {
                        assertThat(method.getName()).isEqualTo("getJavaMember");
                        if (missing) {
                            return null;
                        }
                        throw new IllegalStateException("No member available");
                    });
            assertThat(JoinContext.plainList(list)).isFalse();
        }
    }
}
