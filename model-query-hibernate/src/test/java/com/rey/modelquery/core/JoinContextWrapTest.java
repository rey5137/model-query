package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.hibernate.HibernateProviderSupport;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.query.sqm.tree.predicate.SqmPredicate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Core wrap guards against a real Criteria metamodel (R-SPR-19, R-SPR-20, R-QA-01). */
class JoinContextWrapTest {

    @Entity
    static class Account {
        @Id long id;
        @ManyToOne Account parent;
    }

    @Entity
    static class Premium extends Account {
        @ManyToOne Account sponsor;
    }

    private static final TableField<Account, Account> ACCOUNT = TableField.root(Account.class);
    private static final TableField<Account, Account> PARENT = TableField.join(ACCOUNT, "parent", JoinType.LEFT);
    private static final String LABEL = "account scope";
    private static SessionFactory factory;
    private CriteriaBuilder cb;
    private CriteriaQuery<Long> query;
    private Root<Account> root;
    private JoinContext ctx;
    private RenderOptions options;

    @BeforeAll
    static void start() {
        factory = new Configuration().setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:wrap")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop")
                .addAnnotatedClass(Account.class).addAnnotatedClass(Premium.class).buildSessionFactory();
    }

    @AfterAll
    static void stop() {
        factory.close();
    }

    @BeforeEach
    void statement() {
        cb = factory.getCriteriaBuilder();
        query = cb.createQuery(Long.class);
        root = query.from(Account.class);
        var renderer = new HibernateProviderSupport().treats(factory).orElseThrow();
        options = RenderOptions.portable().withTreatRenderer(renderer);
        ctx = JoinContext.of(root, cb, query, options);
    }

    private static List<Filter> term(BiFunction<Root<Account>, CriteriaBuilder, Predicate> render) {
        return FilterGroup.collect(f -> f.add(LABEL, (joins, builder) -> joins.wrap(ACCOUNT, render)));
    }

    private static List<Predicate> wrapped(JoinContext joins) {
        return ConditionGroup.toPredicates(term((inner, builder) -> builder.conjunction()), joins);
    }

    private static void refused(Runnable action, MqCode code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                failure -> assertThat(failure.code()).isEqualTo(code)).hasMessageContaining(LABEL);
    }

    @Test
    void ac_spr_28_no_statement_including_the_conflict_where() {
        refused(() -> wrapped(JoinContext.of(root, cb)), MqCode.MQ1316);
        Root<Account> target = cb.createCriteriaUpdate(Account.class).from(Account.class);
        refused(() -> wrapped(JoinContext.of(target, cb, null, options)), MqCode.MQ1316);
    }

    @Test
    void ac_spr_28_wrong_entity_join_and_source_roots() {
        refusedTable(PARENT);
        refusedTable(TableField.joinedEntity("other", Account.class));
        refusedTable(TableField.root(Premium.class));
        refusedTable(TableField.source(Account.class));
        refused(() -> wrapped(ctx.rootedAt(root.join("parent"), Account.class)), MqCode.MQ1316);
        var id = ColumnField.of(Account.class, TableField.root(Account.class), "id", Long.class).named("id");
        var source = SourceQuery.builder(Account.class, TableField.root(Account.class), SelectSet.of(id),
                PrimaryKey.of(id)).build();
        refused(() -> wrapped(JoinContext.sourceOf(root, Account.class, source, cb, query, options)),
                MqCode.MQ1316);
    }

    /** A child's joined root and any other root with no key of its own: there is nothing to break ties by. */
    @Test
    void ac_agg_33_a_first_by_over_a_root_that_is_no_entity_or_source_is_mq1412() {
        var id = ColumnField.of(Account.class, ACCOUNT, "id", Long.class);
        var gate = AggregateGate.of("H2", Set.of(AggregateFeature.FIRST_BY));
        var parent = JoinContext.of(root, cb, query, options.withAggregateGate(gate))
                .rootedAt(root.join("parent"), Account.class);
        assertThatThrownBy(() -> Agg.firstBy(id, id.asc()).expression(parent))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1412))
                .hasMessageContaining("firstBy(id)").hasMessageContaining("neither an entity's nor a source's");
    }

    private <E> void refusedTable(TableField<E, E> table) {
        List<Filter> filters = FilterGroup.collect(f -> f.add(LABEL,
                (joins, builder) -> joins.wrap(table, (inner, criteria) -> criteria.conjunction())));
        refused(() -> ConditionGroup.toPredicates(filters, ctx), MqCode.MQ1316);
    }

    @Test
    void ac_spr_28_correlated_root_exists_and_both_child_correlations() {
        var sub = query.subquery(Long.class);
        refused(() -> wrapped(JoinContext.of(sub.correlate(root), cb, sub, options)), MqCode.MQ1316);
        refused(() -> ctx.exists(PARENT, true, false, JoinContextWrapTest::wrapped), MqCode.MQ1316);
        var owner = new Outer<Account, Account>(Account.class, true);
        var parent = ctx.correlationParent(query.from(Account.class), query, null, Map.of());
        var filters = term((inner, builder) -> builder.conjunction());
        refused(() -> ctx.childCorrelation(owner, parent, filters), MqCode.MQ1316);
        refused(() -> ctx.referenceCorrelation(owner, parent, filters), MqCode.MQ1316);
        assertThat(wrapped(ctx)).hasSize(1);
    }

    @Test
    void ac_spr_28_case_and_aggregate_scopes_are_local_to_the_render() {
        refused(() -> ctx.inCase(() -> wrapped(ctx)), MqCode.MQ1316);
        refused(() -> ctx.aggregating(() -> wrapped(ctx)), MqCode.MQ1316);
        assertThat(wrapped(ctx)).hasSize(1);
    }

    @Test
    void ac_spr_28_fetch_on_the_root_a_join_and_a_treated_branch() {
        refusedFetch((inner, builder) -> inner.fetch("parent"));
        refusedFetch((inner, builder) -> inner.join("parent").fetch("parent"));
        refusedFetch((inner, builder) -> builder.treat(inner, Premium.class).fetch("sponsor"));
    }

    private void refusedFetch(BiConsumer<Root<Account>, CriteriaBuilder> fetch) {
        var filters = term((inner, builder) -> {
            fetch.accept(inner, builder);
            return builder.conjunction();
        });
        refused(() -> ConditionGroup.toPredicates(filters, ctx), MqCode.MQ1317);
    }

    @Test
    void ac_vnd_20_only_an_isolated_write_refuses_an_uninspectable_predicate() {
        Predicate plain = cb.conjunction();
        var opaque = (Predicate) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {SqmPredicate.class}, (proxy, method, args) -> {
                    if (method.getName().equals("accept")) {
                        throw new UnsupportedOperationException();
                    }
                    return method.invoke(plain, args);
                });
        var isolated = FilterGroup.collect(f -> f.isolated(LABEL, ACCOUNT, (r, builder) -> opaque));
        var direct = FilterGroup.collect(f -> f.add(LABEL, (joins, builder) -> opaque));
        assertThatThrownBy(() -> ctx.writeWhere(isolated))
                .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                        failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ4016)).hasMessageContaining(LABEL);
        assertThat(ConditionGroup.toPredicates(isolated, ctx)).hasSize(1);
        assertThat(ctx.writeWhere(direct)).singleElement().isSameAs(opaque);
    }

    @Test
    void ac_spr_28_null_predicate_reaches_the_custom_filter_guard() {
        assertThatThrownBy(() -> ConditionGroup.toPredicates(term((inner, builder) -> null), ctx))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1305));
    }

    @Test
    void ac_spr_23_each_render_joins_a_fresh_root_and_correlates_to_the_current_account() {
        var roots = new ArrayList<Root<Account>>();
        var filters = term((inner, builder) -> {
            roots.add(inner);
            assertThat(inner.getJoins()).isEmpty();
            return builder.equal(inner.join("parent").get("id"), 1L);
        });
        Predicate first = ConditionGroup.toPredicates(filters, ctx).get(0);
        Predicate second = ConditionGroup.toPredicates(filters, ctx).get(0);
        assertThat(roots).hasSize(2);
        assertThat(roots.get(0)).isNotSameAs(roots.get(1));
        assertThat(first).isNotSameAs(second);
        query.select(root.get("id")).where(second);
        assertThat(root.getJoins()).isEmpty();
        try (var session = factory.openSession()) {
            var transaction = session.beginTransaction();
            var parent = new Account();
            parent.id = 1;
            var child = new Account();
            child.id = 2;
            child.parent = parent;
            session.persist(parent);
            session.persist(child);
            assertThat(session.createQuery(query).getResultList()).containsExactly(2L);
            transaction.rollback();
        }
    }
}
