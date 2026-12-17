package com.rey.modelquery.tck.portability;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Correlated;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.NullOrdering;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.spi.SourceFeature;
import com.rey.modelquery.jpa.spi.VendorProfile;
import com.rey.modelquery.portability.PortabilityCheck;
import com.rey.modelquery.portability.Target;
import com.rey.modelquery.tck.col.CompositeNodeEntity;
import com.rey.modelquery.tck.col.FolderNodeEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.src.CompositeNode;
import com.rey.modelquery.tck.src.CompositeNodeRow;
import com.rey.modelquery.tck.src.DispatchFeed;
import com.rey.modelquery.tck.src.FolderNode;
import com.rey.modelquery.tck.src.FolderRow;
import com.rey.modelquery.tck.src.OrderFeed;
import com.rey.modelquery.tck.src.OrderSource;
import com.rey.modelquery.tck.src.QCompositeNode;
import com.rey.modelquery.tck.src.QCompositeNodeRow;
import com.rey.modelquery.tck.src.QDispatchFeed;
import com.rey.modelquery.tck.src.QDispatchRow;
import com.rey.modelquery.tck.src.QFolderNode;
import com.rey.modelquery.tck.src.QFolderRow;
import com.rey.modelquery.tck.src.QOrderFeed;
import com.rey.modelquery.tck.src.QOrderSource;
import com.rey.modelquery.tck.src.QShelvedDispatchFeed;
import com.rey.modelquery.tck.src.QWindowFeed;
import com.rey.modelquery.tck.src.QWindowSource;
import com.rey.modelquery.tck.src.WindowSource;
import jakarta.persistence.Query;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * AC-SRC-16 and AC-COL-40: {@code MQ4014} and {@code MQ4015} are reported per target without a database.
 * Each check runs
 * one call over a source on each target's offline factory (spec api/17 R-SRC-11).
 */
class SourcePortabilityTest {

    record FirstValue(Long value) {}

    record JoinedStatus(Long id, String status) {}

    record JoinedLevel(Long id, Integer level) {}

    record JoinedNode(Long id, Integer level) {}

    record ChainedNode(Long id) {}

    static final class FirstRows {}

    private static final Target H2 = Target.of(DatabaseVendor.H2, "2.3.232");
    private static final Target POSTGRESQL = Target.of(DatabaseVendor.POSTGRESQL, "15.4");
    private static final Target MYSQL = Target.of(DatabaseVendor.MYSQL, "8.0.36");
    /** Tier 2, whose vendor has no profile of its own, so it takes the conservative {@code OTHER} one (R-VND-21). */
    private static final Target MARIADB = Target.of(DatabaseVendor.MARIADB, "10.11.6");

    private static final ModelQuery<OrderSource, ?, OrderFeed> FEED = QOrderFeed
            .query(QOrderSource.source().build()).select(QOrderFeed.ALL).orderBy(QOrderFeed.ID.asc()).build();

    @Test
    void ac_src_70_recursive_source_read_reports_old_h2_and_reaches_supported_targets() {
        var walk = QFolderNode.source().where(f -> f.eq(QFolderNode.ID, 1L))
                .tree(step -> step.childKey(QFolderNode.PARENT_ID).parentKey(QFolderNode.ID), 3).build();
        var inner = TableField.source(FolderNode.class);
        var id = ColumnField.over(ChainedNode.class, inner, QFolderNode.ID).named("id");
        var source = SourceQuery.builder(ChainedNode.class, inner, SelectSet.of(id), PrimaryKey.of(id), walk).build();
        var root = TableField.source(ChainedNode.class);
        var outerId = ColumnField.over(ChainedNode.class, root, id);
        var query = ModelQuery.builder(root, row -> new ChainedNode(row.get(outerId)), source)
                .select(SelectSet.of(outerId)).build();
        var oldH2 = Target.of(DatabaseVendor.H2, "2.2.224");
        List<String> lines = report(check(ModelQueryConfig.defaults()).targets(oldH2, H2, POSTGRESQL, MYSQL, MARIADB)
                .call("CHAINED", ChainedNode.class, x -> x.list(query, Limit.of(10))));
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("CHAINED on " + oldH2 + ": REFUSED MQ4018").contains("RECURSIVE_DERIVED_READ"));
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("CHAINED on " + MARIADB + ": REFUSED MQ4015"));
        for (Target target : List.of(H2, POSTGRESQL, MYSQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line).startsWith("CHAINED on " + target + ": REACHED"));
        }
    }

    @Test
    void ac_src_16_a_provider_without_source_support_reports_mq4014_on_every_declared_target() {
        List<String> lines = new ArrayList<>();
        // The boot's provider support is Hibernate's, found only inside serving(...), so every target's factory boots
        // and its queries are refused for the missing hook (R-SRC-11).
        NoSourceProviderSupport.serving(() -> lines.addAll(report(check(ModelQueryConfig.defaults())
                .targets(H2, POSTGRESQL, MYSQL).call("FEED", OrderSource.class, x -> x.list(FEED, Limit.of(10))))));

        assertThat(lines).hasSize(4);
        for (Target target : List.of(H2, POSTGRESQL, MYSQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("FEED on " + target + ": REFUSED MQ4014")
                    .contains("SourceRenderer"));
        }
    }

    @Test
    void ac_col_40_a_provider_without_subqueries_reports_mq4014_per_target_without_a_database() {
        var root = TableField.root(OrderEntity.class);
        var id = ColumnField.of(FirstRows.class, root, "id", Long.class);
        var status = ColumnField.of(FirstRows.class, root, "status", String.class);
        var outerStatus = ColumnField.of(FirstValue.class, root, "status", String.class);
        var first = Correlated.first(FirstValue.class, SubSelect.of(id),
                (f, outer) -> f.compare(status, Op.EQ, outer.column(outerStatus)), id.asc());
        var query = ModelQuery.builder(root, row -> new FirstValue(row.get(first))).select(SelectSet.of(first)).build();
        check(ModelQueryConfig.defaults()).targets(H2, POSTGRESQL, MYSQL)
                .call("FIRST", OrderEntity.class, executor -> executor.list(query, Limit.of(10))).assertPortable();

        List<String> lines = new ArrayList<>();
        // This provider still boots offline; its inherited subqueries() default alone refuses the scalar value.
        NoSourceProviderSupport.serving(() -> lines.addAll(report(check(ModelQueryConfig.defaults())
                .targets(H2, POSTGRESQL, MYSQL)
                .call("FIRST", OrderEntity.class, executor -> executor.list(query, Limit.of(10))))));
        assertThat(lines).hasSize(4);
        for (Target target : List.of(H2, POSTGRESQL, MYSQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("FIRST on " + target + ": REFUSED MQ4014").contains("SubqueryRenderer"));
        }
    }

    @Test
    void ac_src_16_a_vendor_without_the_cte_feature_reports_mq4015_on_its_target_alone() {
        List<String> lines = report(check(ModelQueryConfig.defaults()).targets(H2, POSTGRESQL, MYSQL, MARIADB)
                .call("FEED", OrderSource.class, x -> x.list(FEED, Limit.of(10))));

        assertThat(lines).hasSize(5);
        for (Target target : List.of(H2, POSTGRESQL, MYSQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("FEED on " + target + ": REACHED")
                    .contains("orders"));
        }
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("FEED on " + MARIADB + ": REFUSED MQ4015")
                .contains("SourceFeature.CTE"));
    }

    @Test
    void ac_src_47_a_query_that_joins_a_source_reports_mq4015_on_an_other_target_alone() {
        var root = TableField.root(OrderEntity.class);
        var id = ColumnField.of(JoinedStatus.class, root, "id", Long.class);
        var join = SourceJoin.of("feed", OrderSource.class, JoinKind.LEFT, List.of(SourceJoin.on(id, QOrderSource.ID)));
        var status = ColumnField.over(JoinedStatus.class, join.root(), QOrderSource.STATUS);
        var query = ModelQuery.builder(root, row -> new JoinedStatus(row.get(id), row.get(status)))
                .joinSource(join, QOrderSource.source().build()).select(SelectSet.of(id, status))
                .orderBy(id.asc()).build();
        List<String> lines = report(check(ModelQueryConfig.defaults()).targets(H2, POSTGRESQL, MYSQL, MARIADB)
                .call("JOINED", OrderEntity.class, x -> x.list(query, Limit.of(10))));

        assertThat(lines).hasSize(5);
        for (Target target : List.of(H2, POSTGRESQL, MYSQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("JOINED on " + target + ": REACHED")
                    .contains("orders"));
        }
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("JOINED on " + MARIADB + ": REFUSED MQ4015")
                .contains("SourceFeature.CTE"));
    }

    @Test
    void ac_src_50_a_joined_tree_past_the_recursion_ceiling_reports_mq4015_on_mysql_alone() {
        var root = TableField.root(FolderNodeEntity.class);
        var id = ColumnField.of(JoinedLevel.class, root, "id", Long.class);
        var join = SourceJoin.of("walk", FolderNode.class, JoinKind.LEFT, List.of(SourceJoin.on(id, QFolderNode.ID)));
        var level = ColumnField.over(JoinedLevel.class, join.root(), QFolderNode.LEVEL);
        SourceQuery<FolderNode> walk = QFolderNode.source().where(f -> f.eq(QFolderNode.ID, 1L))
                .tree(step -> step.childKey(QFolderNode.PARENT_ID).parentKey(QFolderNode.ID), 999).build();
        var query = ModelQuery.builder(root, row -> new JoinedLevel(row.get(id), row.get(level)))
                .joinSource(join, walk).select(SelectSet.of(id, level)).orderBy(id.asc()).build();
        List<String> lines = report(check(ModelQueryConfig.defaults()).targets(H2, POSTGRESQL, MYSQL)
                .call("JOINED-999", FolderNodeEntity.class, x -> x.list(query, Limit.of(10))));

        assertThat(lines).hasSize(4);
        for (Target target : List.of(H2, POSTGRESQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("JOINED-999 on " + target + ": REACHED")
                    .contains("with recursive"));
        }
        // The joined chain's walk goes through the checking renderer's registerRecursive, as a root source's does.
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("JOINED-999 on " + MYSQL + ": REFUSED MQ4015")
                .contains("maxRecursionDepth"));
    }

    private static ModelQuery<CompositeNodeEntity, ?, JoinedNode> joinedComposite(SourceQuery<CompositeNode> walk) {
        var root = TableField.root(CompositeNodeEntity.class);
        var tenant = ColumnField.of(JoinedNode.class, root, "tenantId", Integer.class);
        var id = ColumnField.of(JoinedNode.class, root, "id", Long.class);
        var join = SourceJoin.of("walk", CompositeNode.class, JoinKind.LEFT,
                List.of(SourceJoin.on(tenant, QCompositeNode.TENANT_ID), SourceJoin.on(id, QCompositeNode.ID)));
        var level = ColumnField.over(JoinedNode.class, join.root(), QCompositeNode.LEVEL);
        return ModelQuery.builder(root, row -> new JoinedNode(row.get(id), row.get(level)))
                .joinSource(join, walk).select(SelectSet.of(tenant, id, level)).orderBy(id.asc()).build();
    }

    @Test
    void ac_src_50_h2_reports_mq4015_for_a_joined_tree_over_a_composite_node_key() {
        var query = joinedComposite(compositeTree());
        List<String> lines = report(check(ModelQueryConfig.defaults()).targets(H2, POSTGRESQL, MYSQL)
                .call("JOINED-COMPOSITE", CompositeNodeEntity.class, x -> x.list(query, Limit.of(10))));

        assertThat(lines).hasSize(4);
        // The joined walk's node key is two columns: H2's profile refuses it, as for a source-rooted walk (AC-SRC-21).
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("JOINED-COMPOSITE on " + H2 + ": REFUSED MQ4015")
                .contains("SourceFeature.RECURSIVE_COMPOSITE_KEY"));
        for (Target target : List.of(POSTGRESQL, MYSQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("JOINED-COMPOSITE on " + target + ": REACHED")
                    .contains("with recursive"));
        }
    }

    @Test
    void ac_src_16_a_vendor_without_the_window_feature_reports_mq4015_on_its_target_alone() {
        var feed = QWindowFeed.query(QWindowSource.source().build()).select(QWindowFeed.ALL)
                .orderBy(QWindowFeed.ID.asc()).build();
        ModelQueryConfig config = ModelQueryConfig.defaults()
                .vendorProfiles(List.of(mysqlWithout(SourceFeature.WINDOW)));
        List<String> lines = report(check(config).targets(H2, POSTGRESQL, MYSQL)
                .call("WINDOWS", WindowSource.class, x -> x.list(feed, Limit.of(10))));

        assertThat(lines).hasSize(4);
        for (Target target : List.of(H2, POSTGRESQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("WINDOWS on " + target + ": REACHED")
                    .contains("over"));
        }
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("WINDOWS on " + MYSQL + ": REFUSED MQ4015")
                .contains("SourceFeature.WINDOW"));
    }

    @Test
    void ac_src_07_intersect_and_except_report_mq4015_offline_only_on_the_refusing_target() {
        var live = QDispatchFeed.source().build();
        var shelved = QShelvedDispatchFeed.source().build();
        for (var feature : List.of(SourceFeature.INTERSECT, SourceFeature.EXCEPT)) {
            var source = feature == SourceFeature.INTERSECT ? live.intersect(shelved) : live.except(shelved);
            var feed = QDispatchRow.query(source).select(QDispatchRow.ALL).orderBy(QDispatchRow.BRANCH.asc()).build();
            var config = ModelQueryConfig.defaults().vendorProfiles(List.of(mysqlWithout(feature)));
            var lines = report(check(config).targets(H2, POSTGRESQL, MYSQL)
                    .call("DISPATCH", DispatchFeed.class, x -> x.list(feed, Limit.of(10))));
            assertThat(lines).hasSize(4);
            for (Target target : List.of(H2, POSTGRESQL)) {
                assertThat(lines).anySatisfy(line -> assertThat(line)
                        .startsWith("DISPATCH on " + target + ": REACHED"));
            }
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("DISPATCH on " + MYSQL + ": REFUSED MQ4015")
                    .contains("SourceFeature." + feature));
        }
    }

    @Test
    void ac_src_16_a_vendor_without_the_union_feature_reports_mq4015_on_its_target_alone() {
        var feed = QDispatchRow.query(QDispatchFeed.source().build().union(QShelvedDispatchFeed.source().build()))
                .select(QDispatchRow.ALL).orderBy(QDispatchRow.BRANCH.asc()).build();
        ModelQueryConfig config = ModelQueryConfig.defaults()
                .vendorProfiles(List.of(mysqlWithout(SourceFeature.UNION)));
        List<String> lines = report(check(config).targets(H2, POSTGRESQL, MYSQL)
                .call("DISPATCH", DispatchFeed.class, x -> x.list(feed, Limit.of(10))));

        assertThat(lines).hasSize(4);
        for (Target target : List.of(H2, POSTGRESQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("DISPATCH on " + target + ": REACHED")
                    .contains("union"));
        }
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("DISPATCH on " + MYSQL + ": REFUSED MQ4015")
                .contains("SourceFeature.UNION"));
    }

    @Test
    void ac_src_14_the_recursion_ceiling_is_the_targets_own() {
        ModelQuery<FolderNode, ?, FolderRow> served = tree(998);
        ModelQuery<FolderNode, ?, FolderRow> refused = tree(999);
        List<String> lines = report(check(ModelQueryConfig.defaults()).targets(H2, POSTGRESQL, MYSQL)
                .call("DEPTH-998", FolderNode.class, x -> x.list(served, Limit.of(10)))
                .call("DEPTH-999", FolderNode.class, x -> x.list(refused, Limit.of(10))));

        assertThat(lines).hasSize(7);
        for (Target target : List.of(H2, POSTGRESQL, MYSQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("DEPTH-998 on " + target + ": REACHED")
                    .contains("with recursive"));
        }
        // H2 and PostgreSQL set no ceiling of their own, so 999 is a level nothing refuses before the statement.
        for (Target target : List.of(H2, POSTGRESQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("DEPTH-999 on " + target + ": REACHED"));
        }
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("DEPTH-999 on " + MYSQL + ": REFUSED MQ4015")
                .contains("maxRecursionDepth"));
    }

    @ParameterizedTest
    @CsvSource({"2.2.224, MQ4019, MQ4018", "unknown, MQ4019, MQ4018", "2.3.232, MQ4015, MQ4015"})
    void ac_src_21_ac_src_50_h2_checks_versions_before_composite_keys(String version, String direct, String derived) {
        var tree = compositeTree();
        var query = QCompositeNodeRow.query(tree).select(QCompositeNodeRow.ALL).build();
        var joined = joinedComposite(tree);
        var inner = SourceQuery.builder(CompositeNodeRow.class, QCompositeNodeRow.ROOT, QCompositeNodeRow.ALL,
                QCompositeNodeRow.KEY, tree).build();
        var root = TableField.source(CompositeNodeRow.class);
        var id = ColumnField.over(ChainedNode.class, root, QCompositeNodeRow.ID);
        var chained = ModelQuery.builder(root, row -> new ChainedNode(row.get(id)), inner)
                .select(SelectSet.of(id)).build();
        boolean unknown = version.equals("unknown");
        var target = unknown ? H2 : Target.of(DatabaseVendor.H2, version);
        List<String> lines = new ArrayList<>();
        Runnable checkReads = () -> lines.addAll(report(check(ModelQueryConfig.defaults()).targets(target)
                .call("DIRECT", CompositeNode.class, x -> x.list(query, Limit.of(10)))
                .call("JOINED", CompositeNodeEntity.class, x -> x.list(joined, Limit.of(10)))
                .call("DERIVED", CompositeNodeRow.class, x -> x.list(chained, Limit.of(10)))
                .call("WALK", CompositeNode.class, x -> x.list(compositeWalk(), Limit.of(10)))));
        if (unknown) {
            // This provider supplies Hibernate's source renderer but no dialect version (D-303).
            NoEntityJoinProviderSupport.serving(checkReads);
        } else {
            checkReads.run();
        }
        for (var label : List.of("DIRECT", "JOINED")) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith(label + " on " + target + ": REFUSED " + direct)
                    .contains(unknown ? "version unknown" : version));
        }
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("DERIVED on " + target + ": REFUSED " + derived)
                .contains(unknown ? "version unknown" : version));
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("WALK on " + target + ": REFUSED MQ4015").contains("RECURSIVE_COMPOSITE_KEY"));
    }

    @Test
    void ac_src_21_h2_reports_mq4015_for_a_composite_node_key_with_no_database() {
        List<String> lines = report(check(ModelQueryConfig.defaults()).targets(H2, POSTGRESQL, MYSQL)
                .call("COMPOSITE", CompositeNode.class, x -> x.list(compositeWalk(), Limit.of(10))));

        assertThat(lines).hasSize(4);
        // H2's own profile answers RECURSIVE_COMPOSITE_KEY false; PostgreSQL's and MySQL's answer true (R-VND-21).
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("COMPOSITE on " + H2 + ": REFUSED MQ4015")
                .contains("SourceFeature.RECURSIVE_COMPOSITE_KEY"));
        for (Target target : List.of(POSTGRESQL, MYSQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("COMPOSITE on " + target + ": REACHED")
                    .contains("with recursive"));
        }
    }

    @Test
    void ac_src_21_a_profile_without_the_composite_key_feature_reports_mq4015_on_its_target_too() {
        ModelQueryConfig config = ModelQueryConfig.defaults()
                .vendorProfiles(List.of(mysqlWithout(SourceFeature.RECURSIVE_COMPOSITE_KEY)));
        List<String> lines = report(check(config).targets(H2, POSTGRESQL, MYSQL)
                .call("COMPOSITE", CompositeNode.class, x -> x.list(compositeWalk(), Limit.of(10))));

        assertThat(lines).hasSize(4);
        // The refusal is the profile's answer, not the vendor's name (R-VND-21, INV-6): a MySQL profile that answers
        // false is refused as H2's is, and PostgreSQL's built-in profile still reaches the statement.
        for (Target target : List.of(H2, MYSQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("COMPOSITE on " + target + ": REFUSED MQ4015")
                    .contains("SourceFeature.RECURSIVE_COMPOSITE_KEY"));
        }
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("COMPOSITE on " + POSTGRESQL + ": REACHED")
                .contains("with recursive"));
    }

    @Test
    void ac_src_70_checked_tree_refusal_is_specific_to_old_h2() {
        var tree = QFolderNode.source().where(f -> f.eq(QFolderNode.ID, 1L))
                .tree(step -> step.childKey(QFolderNode.PARENT_ID).parentKey(QFolderNode.ID), 3).build();
        var query = QFolderRow.query(tree).select(QFolderRow.ALL).orderBy(QFolderRow.ID.asc()).build();
        var oldH2 = Target.of(DatabaseVendor.H2, "2.2.224");
        var lines = report(check(ModelQueryConfig.defaults()).targets(oldH2, H2, POSTGRESQL, MYSQL)
                .call("TREE", FolderNode.class, x -> x.list(query, Limit.of(10))));
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("TREE on " + oldH2 + ": REFUSED MQ4019").contains("CHECKED_TREE_READ"));
        for (var target : List.of(H2, POSTGRESQL, MYSQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line).startsWith("TREE on " + target + ": REACHED"));
        }
    }

    @Test
    void ac_src_24_a_renderer_without_the_tree_check_reports_the_reason_per_target_without_a_database() {
        SourceQuery<FolderNode> source = QFolderNode.source().where(f -> f.eq(QFolderNode.ID, 1L))
                .tree(step -> step.childKey(QFolderNode.PARENT_ID).parentKey(QFolderNode.ID), 3).build();
        ModelQuery<FolderNode, ?, FolderRow> query = QFolderRow.query(source).select(QFolderRow.ALL)
                .orderBy(QFolderRow.ID.asc()).build();
        List<String> lines = new ArrayList<>();
        LegacyRecursiveProviderSupport.serving(false, () -> lines.addAll(report(check(ModelQueryConfig.defaults())
                .targets(H2, POSTGRESQL, MYSQL)
                .call("TREE", FolderNode.class, x -> x.list(query, Limit.of(10)))
                .call("RECURSIVE", FolderNode.class, x -> x.list(tree(3), Limit.of(10))))));

        assertThat(lines).hasSize(7);
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("TREE on " + H2 + ": REFUSED MQ4019").contains("version unknown"));
        assertThat(lines).anySatisfy(line -> assertThat(line)
                .startsWith("RECURSIVE on " + H2 + ": REACHED").contains("with recursive"));
        for (Target target : List.of(POSTGRESQL, MYSQL)) {
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("TREE on " + target + ": REFUSED MQ4014")
                    .contains("SourceRenderer returned no duplicate-key check for a tree(...) source"));
            assertThat(lines).anySatisfy(line -> assertThat(line)
                    .startsWith("RECURSIVE on " + target + ": REACHED").contains("with recursive"));
        }
    }

    private static SourceQuery<CompositeNode> compositeTree() {
        return QCompositeNode.source().where(f -> f.eq(QCompositeNode.ID, 1L))
                .tree(step -> step.childKey(QCompositeNode.PARENT_ID).parentKey(QCompositeNode.ID), 3).build();
    }

    /** A plain recursive walk to level 3 (api/17 AC-SRC-21, R-SRC-07). */
    private static ModelQuery<CompositeNode, ?, CompositeNodeRow> compositeWalk() {
        SourceQuery<CompositeNode> source = QCompositeNode.source().where(f -> f.eq(QCompositeNode.ID, 1L))
                .recursive(step -> step.childKey(QCompositeNode.PARENT_ID).parentKey(QCompositeNode.ID), 3).build();
        return QCompositeNodeRow.query(source).select(QCompositeNodeRow.ALL)
                .orderBy(QCompositeNodeRow.ID.asc()).build();
    }

    /** A recursive read of the folder tree to level {@code maxDepth} (api/17 R-SRC-07). */
    private static ModelQuery<FolderNode, ?, FolderRow> tree(int maxDepth) {
        SourceQuery<FolderNode> source = QFolderNode.source().where(f -> f.eq(QFolderNode.ID, 1L))
                .recursive(step -> step.childKey(QFolderNode.PARENT_ID).parentKey(QFolderNode.ID), maxDepth).build();
        return QFolderRow.query(source).select(QFolderRow.ALL).orderBy(QFolderRow.ID.asc()).build();
    }

    /** MySQL's profile answering every source feature but {@code refused}, as one written before it existed. */
    private static VendorProfile mysqlWithout(SourceFeature refused) {
        return new VendorProfile() {
            @Override
            public DatabaseVendor vendor() {
                return DatabaseVendor.MYSQL;
            }

            @Override
            public int maxInListSize() {
                return 1000;
            }

            @Override
            public int maxBindParameters() {
                return 60_000;
            }

            @Override
            public void applyTimeout(Query query, Duration timeout) {
            }

            @Override
            public NullOrdering defaultAscendingNullOrdering() {
                return NullOrdering.NULLS_FIRST;
            }

            @Override
            public boolean sources(SourceFeature feature) {
                return feature != refused;
            }
        };
    }

    private static PortabilityCheck check(ModelQueryConfig config) {
        List<Class<?>> classes = OfflineBootTest.TCK_UNIT.stream().<Class<?>>map(SourcePortabilityTest::load).toList();
        return PortabilityCheck.of(classes, config);
    }

    /** The report lines of a check that fails, the header first. */
    private static List<String> report(PortabilityCheck check) {
        try {
            check.assertPortable();
        } catch (AssertionError e) {
            return Arrays.asList(e.getMessage().split("\n"));
        }
        throw new AssertionError("the check passed");
    }

    private static Class<?> load(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new AssertionError(e);
        }
    }
}
