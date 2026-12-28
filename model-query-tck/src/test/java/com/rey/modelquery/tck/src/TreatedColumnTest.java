package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.hibernate.HibernateUniqueKeys;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToMany;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.metamodel.Attribute;
import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.hibernate.Session;
import org.hibernate.Version;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.CurrentTimestamp;
import org.hibernate.annotations.Formula;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.GeneratedColumn;
import org.hibernate.annotations.SourceType;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** D-432. Every concrete type has a row, including both sides of each downcast. */
class TreatedColumnTest {
    @MappedSuperclass
    static class Base {
        @Id Long id;
        Integer prior;
        @ColumnDefault("999") Integer startDefault = 11;
    }

    @Entity(name = "mq_ticket44_post")
    @AttributeOverride(name = "prior", column = @Column(name = "old_code"))
    static class Post extends Base {
        Integer code;
        @CreationTimestamp LocalDateTime createdAt;
        @ColumnTransformer(read = "coalesce(startCustom, 0)") Integer startCustom = 11;
        @Column(columnDefinition = "integer generated always as (11)", insertable = false, updatable = false)
        Integer startGenerated;
        @Embedded StartInfo startBox = new StartInfo();
        @ManyToOne @JoinColumn(name = "next_id") Post next;
        @OneToMany(mappedBy = "next") List<Post> children;
    }

    @Entity(name = "mq_ticket44_zone")
    abstract static class Zone extends Post {
        Integer zoneNo;
    }

    @Entity(name = "mq_ticket44_other")
    static class Other extends Zone {
        Integer otherNo;
    }

    @Entity(name = "mq_ticket44_depot")
    static class Depot extends Zone {
        Integer grade;
        @CreationTimestamp LocalDateTime depotCreatedAt;
        @ManyToOne Post onward;
    }

    @MappedSuperclass
    static class Large extends Depot {
        Integer weight;
    }

    @Entity(name = "mq_ticket44_big")
    static class Big extends Large {
        Integer width;
        @CreationTimestamp LocalDateTime bigCreatedAt;
        @CurrentTimestamp(source = SourceType.DB) LocalDateTime databaseTime;
        @ColumnDefault("999") Integer supplied = 11;
        @Column(name = "supplied", insertable = false, updatable = false) Integer suppliedAlias;
        @Column(name = "nested_no", columnDefinition = "integer /* outer /* inner */ -- */ default 91")
        Integer nestedNo = 16;
        @Column(name = "safe_no", columnDefinition = "integer check (cast(safe_no as varchar) <> $$default$$)")
        Integer safeNo = 16;
        @Check(constraints = "cast(checked_no as varchar) <> $$default$$")
        @Column(name = "checked_no") Integer checkedNo = 16;
        @Column(columnDefinition = "integer default 999") Integer declared = 11;
        @Column(columnDefinition = "integer generated always as (11)", insertable = false, updatable = false)
        Integer computed;
        @Generated @Column(insertable = false) Integer automatic;
        @Column(name = "automatic", insertable = false, updatable = false) Integer generatedAlias;
        @Column(name = "extra_number") Integer extraNumber = 72;
        @Column(name = "extra_number", insertable = false, updatable = false) Integer extraNumberAlias;
        String longText;
        @Embedded Info info = new Info();
        @Formula("coalesce(width, 0)") Integer calculated;
        @ColumnTransformer(read = "coalesce(adjusted, 0)") Integer adjusted;
        @ManyToOne @JoinColumn(name = "via_id") Post via;
    }

    @Entity(name = "mq_ticket44_leaf")
    static class Leaf extends Big {
        Integer depth;
        @GeneratedColumn("11") Integer leafNum;
    }

    @Embeddable
    static class StartInfo {
        @ColumnTransformer(read = "coalesce(startRead, 0)") Integer startRead = 11;
    }

    @Embeddable
    static class Info {
        @Column(name = "info_read") @ColumnTransformer(read = "coalesce(info_read, 0)") Integer adapted = 11;
        @ColumnDefault("999") Integer filled = 11;
        @Column(columnDefinition = "integer generated always as (11)", insertable = false, updatable = false)
        Integer derived;
        Integer plain = 11;
    }

    record Row(Long id, Integer value, Integer other) {
        Row(Long id, Integer value) {
            this(id, value, null);
        }
    }

    private static final boolean COLUMN_OPTIONS = Version.getVersionString().startsWith("7.");
    private static final TableField<Post, Post> ROOT = TableField.root(Post.class);
    private static final OrderedColumnField<Row, Post, Long> ID = ColumnField.of(Row.class, ROOT, "id", Long.class);
    private static final TableField<Post, Big> BIG = ROOT.treat(Big.class);
    private static final TableField<Post, Post> NEXT = TableField.join(ROOT, "next", LEFT);

    private final List<Post> posts = List.of(new Post(), new Other(), new Depot(), new Big(), new Leaf(), new Depot());
    private final List<String> statements = new ArrayList<>();
    private ModelQueryExecutor<Post> executor;

    private void run(String strategy, Consumer<Session> check, Class<?>... extra) {
        var db = TckDatabases.get(TckTarget.h2());
        var cfg = new Configuration();
        for (var type : extra) {
            cfg.addAnnotatedClass(type);
        }
        for (var type : List.of(Post.class, Zone.class, Other.class, Depot.class, Big.class, Leaf.class)) {
            cfg.addAnnotatedClass(type);
        }
        // Hibernate includes formulas as physical columns in the TABLE_PER_CLASS union.
        String override = strategy.equals("TABLE_PER_CLASS") ? """
                <entity class="%s" access="FIELD">
                  <attributes><transient name="calculated"/></attributes>
                </entity>
                """.formatted(Big.class.getName()) : "";
        if (strategy.equals("SINGLE_TABLE")) {
            // JPA 3.2 added Column.options. Use its XML equivalent so this fixture also compiles on 3.1.
            String options = COLUMN_OPTIONS ? """
                    <basic name="extraNumber"><column name="extra_number" options="default 88"/></basic>
                    """ : "";
            // Exercise boot with a definition long enough to overflow a recursive quoted-literal matcher.
            override = """
                    <entity class="%s" access="FIELD"><attributes>
                      <basic name="longText"><column column-definition="varchar(6000) default '%s'"/></basic>
                      %s</attributes></entity>
                    """.formatted(Big.class.getName(), "x".repeat(5000), options);
        }
        // Generated keys for a subclass table cannot be read from updates to the JOINED root table.
        if (strategy.startsWith("JOINED")) {
            override = """
                    <entity class="%s" access="FIELD">
                      <attributes><transient name="automatic"/><transient name="databaseTime"/></attributes>
                    </entity>
                    <entity class="%s" access="FIELD"><attributes><transient name="leafNum"/></attributes></entity>
                    """.formatted(Big.class.getName(), Leaf.class.getName());
        }
        if (List.of(extra).contains(Detail.class)) {
            override += """
                    <entity class="%s"><inheritance strategy="%s"/></entity>
                    """.formatted(Detail.class.getName(), strategy);
        }
        String mapping = """
                <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="%s">
                  <entity class="%s"><inheritance strategy="%s"/>%s</entity>
                %s</entity-mappings>""".formatted(COLUMN_OPTIONS ? "3.2" : "3.1", Post.class.getName(),
                strategy.replace("_D", ""), strategy.endsWith("_D") ? "<discriminator-column name=\"dtype\"/>" : "",
                override);
        cfg.addInputStream(new ByteArrayInputStream(mapping.getBytes(StandardCharsets.UTF_8)));
        cfg.setStatementInspector(sql -> {
            statements.add(sql);
            return sql;
        });
        try (var factory = cfg.setProperty(AvailableSettings.JAKARTA_JDBC_URL, db.jdbcUrl())
                .setProperty(AvailableSettings.JAKARTA_JDBC_USER, db.username())
                .setProperty(AvailableSettings.JAKARTA_JDBC_PASSWORD, db.password())
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop").buildSessionFactory()) {
            // Hibernate 7 can require generated subclass timestamps even on plain Post rows.
            if (strategy.equals("SINGLE_TABLE")) {
                factory.inSession(session -> session.doWork(connection -> {
                    try (var sql = connection.createStatement()) {
                        for (String name : List.of("depotCreatedAt", "bigCreatedAt", "databaseTime")) {
                            sql.execute("alter table mq_ticket44_post alter column " + name + " drop not null");
                        }
                    }
                }));
            }
            factory.inTransaction(this::seed);
            factory.inSession(session -> {
                executor = ModelQueryExecutor.create(session, Post.class, ModelQueryConfig.defaults());
                check.accept(session);
            });
        }
    }

    private boolean missingNext;
    private int childrenPerParent;

    private void seed(Session session) {
        int index = 0;
        for (Post post : posts) {
            post.id = (long) ++index;
            post.code = index;
            post.prior = index + 10;
            if (post instanceof Zone zone) {
                zone.zoneNo = index + 20;
            }
            if (post instanceof Other other) {
                other.otherNo = index;
            }
            if (post instanceof Depot depot) {
                // Parent 4 points to plain Depot 3. Its code equals the grade a leaking LEFT read would see.
                depot.grade = index == 3 ? 4 : index + 30;
                depot.onward = post;
            }
            if (post instanceof Big big) {
                big.weight = index + 40;
                big.width = index + 50;
                big.adjusted = big.width;
                big.via = post;
            }
            if (post instanceof Leaf leaf) {
                leaf.depth = index + 60;
            }
            session.persist(post);
        }
        session.flush();
        for (Post post : posts) {
            int parent = childrenPerParent == 0 ? posts.size() - post.id.intValue()
                    : (post.id.intValue() - 1) / childrenPerParent;
            post.next = missingNext && post.id == 1 ? null : posts.get(parent);
        }
    }

    private static OrderedColumnField<Row, ?, Integer> column(TableField<?, ?> path, String name) {
        return ColumnField.of(Row.class, path, name, Integer.class);
    }

    private static ModelQuery<Post, ?, Row> query(SelectField<Row, Integer> field, UnaryOperator<Filters<Row>> where) {
        return ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), field == null ? null : r.get(field)))
                .select(field == null ? SelectSet.of(ID) : SelectSet.of(ID, field))
                .primaryKey(PrimaryKey.of(ID)).where(where).orderBy(ID.asc()).build();
    }

    private enum Mapping {
        SINGLE_TABLE(191, 191, 28, 38), JOINED(141, 129, 21, 58), JOINED_D(134, 123, 21, 60),
        TABLE_PER_CLASS(142, 133, 11, 16);

        final int right;

        final int combinations;

        final int shared;

        Mapping(int six, int seven, int combinations, int shared) {
            this.shared = shared;
            this.combinations = combinations;
            right = Version.getVersionString().startsWith("6.") ? six : seven;
        }
    }

    private enum Node {
        ROOT_ROW(ROOT), OPTIONAL(NEXT), REQUIRED(TableField.join(ROOT, "next", INNER)),
        PRESERVED(TableField.join(ROOT, "next", RIGHT)), MANY(TableField.join(ROOT, "children", LEFT)),
        AFTER(TableField.join(ROOT.treat(Depot.class), "onward", LEFT));

        final TableField<?, Post> path;

        Node(TableField<?, Post> path) {
            this.path = path;
        }
    }

    private static Integer read(Post post, Attribute<?, ?> field) {
        if (!field.getDeclaringType().getJavaType().isInstance(post)) {
            return null;
        }
        return switch (field.getName()) {
            case "prior" -> post.prior;
            case "code" -> post.code;
            case "zoneNo" -> ((Zone) post).zoneNo;
            case "grade" -> ((Depot) post).grade;
            case "weight" -> ((Large) post).weight;
            case "width" -> ((Big) post).width;
            case "depth" -> ((Leaf) post).depth;
            default -> throw new AssertionError(field);
        };
    }

    @ParameterizedTest
    @EnumSource(Mapping.class)
    void ac_qa_16_declaring_type_crosses_node_strategy_and_use(Mapping mapping) {
        run(mapping.name(), session -> {
            var fields = session.getMetamodel().entity(Leaf.class).getAttributes().stream()
                    .filter(a -> a.getJavaType() == Integer.class)
                    .filter(a -> List.of("prior", "code", "zoneNo", "grade", "weight", "width", "depth")
                            .contains(a.getName())).toList();
            assertThat(fields.stream().map(a -> a.getDeclaringType().getJavaType().getSimpleName()))
                    .containsExactlyInAnyOrder("Base", "Post", "Zone", "Depot", "Large", "Big", "Leaf");
            int right = 0;
            for (var target : List.of(Big.class, Leaf.class)) {
                for (Node node : Node.values()) {
                    for (var field : fields) {
                        right += checkField(target, node, field);
                    }
                }
            }
            // Seven declaring types, two targets, six nodes and three statements.
            assertThat(right).isEqualTo(mapping.right);
            assertThat(refused).isEqualTo(252 - mapping.right);
        });
    }

    private int refused;

    private int checkField(Class<? extends Post> target, Node node, Attribute<?, ?> field) {
        var expected = new ArrayList<Row>();
        for (Post parent : posts) {
            // The inverse of the reversal is itself. The second join below Depot points back to that Depot.
            Post child = node == Node.ROOT_ROW || node == Node.AFTER ? parent : parent.next;
            if (target.isInstance(child)) {
                expected.add(new Row(parent.id, read(child, field)));
            } else if (node != Node.REQUIRED && node != Node.PRESERVED) {
                expected.add(new Row(parent.id, null));
            }
        }
        var filtered = expected.stream().filter(r -> r.value != null).map(r -> new Row(r.id, null)).toList();
        int right = 0;
        for (String use : List.of("select", "filter", "count")) {
            statements.clear();
            try {
                var c = column(node.path.treat(target), field.getName());
                var q = use.equals("select") ? query(c, f -> f) : query(null, f -> f.isNotNull(c));
                if (use.equals("count")) {
                    assertThat(executor.count(q)).isEqualTo(filtered.size());
                } else {
                    assertThat(executor.list(q, Limit.unlimited())).as("%s %s %s %s", node, target, field, use)
                            .containsExactlyElementsOf(use.equals("select") ? expected : filtered);
                }
                right++;
            } catch (ModelQueryException e) {
                if (field.getDeclaringType().getJavaType() == Leaf.class && target == Big.class) {
                    assertThat(e.code()).isIn(MqCode.MQ4016, MqCode.MQ1002);
                } else {
                    assertThat(e.code()).isEqualTo(MqCode.MQ4016);
                }
                assertThat(statements).isEmpty();
                refused++;
            }
        }
        return right;
    }

    private static final String ROOT_REASON = "Post.treat(Big.class).grade can also show grade on Depot rows "
            + "outside Big. For only Big rows, read Post.treat(Depot.class).grade and keep ofType(Big).";
    private static final String LEFT_REASON = "Post.next.treat(Big.class).grade can also show grade on Depot rows "
            + "outside Big. Join Post.next with INNER if only matching rows are needed.";
    private static final String BASE_REASON = "Post.next.treat(Big.class).code through LEFT can lose the value even "
            + "on Big rows. Join Post.next with INNER if only matching rows are needed, or read Post.next.code "
            + "without treat for values of every type.";

    private void refuses(String operation, String reason, Runnable read) {
        statements.clear();
        var failure = assertThrows(ModelQueryException.class, read::run, operation + " " + reason);
        assertThat(failure.code()).isEqualTo(MqCode.MQ4016);
        String shape = operation.equals("count") ? "COUNT" : "CONTENT";
        assertThat(failure).hasMessage("MQ4016: Row: the preflight refuses the " + operation + " (" + shape
                + " statement): " + reason);
        assertThat(statements).isEmpty();
    }

    @Test
    void ac_err_04_diagnoses_the_statement_before_sending_any_part_of_the_read() {
        run("JOINED", session -> {
            checkReads(column(BIG, "grade"), ROOT_REASON, true);
            checkReads(column(NEXT.treat(Big.class), "grade"), LEFT_REASON, true);
            checkReads(column(NEXT.treat(Big.class), "code"), BASE_REASON, false);
            var right = TableField.<Post, Post>join(ROOT, "next", RIGHT).treat(Big.class);
            refuses("list", "Post.next declared RIGHT and treated as Big could include rows of other subtypes. "
                    + "Declare 'next' LEFT, which can change the rows. To keep unmatched rows, start the query "
                    + "from the other entity.", () -> list(query(column(right, "grade"), f -> f)));
            var grade = column(NEXT.treat(Big.class), "grade");
            var code = column(ROOT, "code");
            refuses("list", LEFT_REASON, () -> list(query(null, f -> f.distinctFromColumn(grade, code))));
            refuses("count", LEFT_REASON, () -> executor.count(query(null, f -> f.notDistinctFromColumn(grade, code))));
        });
    }

    private void checkReads(OrderedColumnField<Row, ?, Integer> c, String reason, boolean predicate) {
        UnaryOperator<Filters<Row>> where = predicate ? f -> f.gt(c, 0) : f -> f;
        var q = query(c, where);
        refuses("list", reason, () -> list(q));
        if (predicate) {
            refuses("count", reason, () -> executor.count(q));
        } else {
            // COUNT prunes an unused to-one projection.
            assertThat(executor.count(q)).isEqualTo(posts.size());
        }
        for (CountMode mode : CountMode.values()) {
            var page = PageSpec.ofOffset(0, 2);
            if (!predicate && mode == CountMode.ONLY_COUNT) {
                assertThat(executor.page(q, page, mode).total()).hasValue(posts.size());
            } else {
                String operation = predicate && mode != CountMode.NO_COUNT ? "count" : "page";
                refuses(operation, reason, () -> executor.page(q, page, mode));
            }
        }
        var keyset = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(c)))
                .select(SelectSet.of(ID, c)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc()).keyset().build();
        refuses("keyset page", reason, () -> executor.page(keyset, KeysetSpec.first(2)));
        refuses("export page", reason, () -> executor.export(q, ExportOptions.of(2), rows -> rows, row -> {}));
    }

    private List<Row> list(ModelQuery<Post, ?, Row> query) {
        return executor.list(query, Limit.unlimited());
    }

    @Test
    void ac_col_80_root_operands_keep_other_rows_or_report_an_unmeasured_site() {
        run("JOINED", session -> {
            for (String name : List.of("code", "width")) {
                var c = column(BIG, name);
                var values = posts.stream().map(p -> new Row(p.id, p instanceof Big b
                        ? (name.equals("width") ? b.width : b.code) : null)).toList();
                assertThat(list(query(null, f -> f.or(a -> a.eq(ID, 1L), b -> b.gt(c, 0)))))
                        .extracting(Row::id).containsExactly(1L, 4L, 5L);
                assertThat(list(query(null, f -> f.not(a -> a.lt(c, 0)))))
                        .extracting(Row::id).containsExactly(4L, 5L);
                assertThat(list(query(Expr.coalesce(c, 0), f -> f))).containsExactlyElementsOf(
                        values.stream().map(r -> r.value == null ? new Row(r.id, 0) : r).toList());
                var ordered = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), null))
                        .select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID)).orderBy(c.asc().nullsLast(), ID.asc());
                var ids = values.stream().sorted(Comparator.comparing(Row::value,
                        Comparator.nullsLast(Integer::compare))).map(Row::id).toList();
                assertThat(list(ordered.build())).extracting(Row::id).containsExactlyElementsOf(ids);
                var keyset = ordered.keyset().build();
                var first = executor.page(keyset, KeysetSpec.first(3));
                var second = executor.page(keyset, KeysetSpec.after(first.nextCursor().orElseThrow(), 3));
                assertThat(first.content()).extracting(Row::id).containsExactlyElementsOf(ids.subList(0, 3));
                assertThat(second.content()).extracting(Row::id).containsExactlyElementsOf(ids.subList(3, 6));
                var sub = SubSelect.of(ID).where(b -> b.gt(c, 0));
                unsupported(() -> list(query(Expr.cases(Row.class, Integer.class)
                        .when(f -> f.gt(c, 0), 1).otherwise(0), f -> f)));
                unsupported(() -> list(query(null, f -> f.in(ID, sub))));
                unsupported(() -> list(query(null, f -> f.exists(sub, (b, o) -> b.compare(ID, Op.EQ, o.column(ID))))));
                var id = ID.named("id");
                var value = c.named("value");
                var source = SourceQuery.builder(Row.class, ROOT, SelectSet.of(id, value), PrimaryKey.of(id)).build();
                var root = TableField.source(Row.class);
                var a = ColumnField.over(Row.class, root, id);
                var b = ColumnField.over(Row.class, root, value);
                var q = ModelQuery.builder(root, r -> new Row(r.get(a), r.get(b)), source)
                        .select(SelectSet.of(a, b)).primaryKey(PrimaryKey.of(a)).orderBy(a.asc()).build();
                assertThat(ModelQueryExecutor.create(session, Row.class, ModelQueryConfig.defaults())
                        .list(q, Limit.unlimited())).containsExactlyElementsOf(values);
            }
        });
    }

    private void unsupported(Runnable read) {
        statements.clear();
        assertThat(assertThrows(ModelQueryException.class, read::run).code()).isEqualTo(MqCode.MQ4016);
        assertThat(statements).isEmpty();
    }

    @Test
    void ac_err_04_inheritance_examples_show_which_parents_survive() {
        run("SINGLE_TABLE", session -> {
            var wrong = column(BIG, "grade");
            refuses("list", ROOT_REASON, () -> list(query(wrong, f -> f.ofType(ROOT, Big.class))));
            var grade = column(ROOT.treat(Depot.class), "grade");
            assertThat(list(query(grade, f -> f.ofType(ROOT, Big.class))))
                    .containsExactly(new Row(4L, 34), new Row(5L, 35));
        });
        run("JOINED", session -> {

            var inner = TableField.<Post, Post>join(ROOT, "next", INNER).treat(Big.class);
            refuses("list", LEFT_REASON, () -> list(query(column(NEXT.treat(Big.class), "grade"), f -> f)));
            assertThat(list(query(column(inner, "grade"), f -> f)))
                    .containsExactly(new Row(2L, 35), new Row(3L, 34));
            refuses("list", BASE_REASON, () -> list(query(column(NEXT.treat(Big.class), "code"), f -> f)));
            assertThat(list(query(column(NEXT, "code"), f -> f))).extracting(Row::value)
                    .containsExactly(6, 5, 4, 3, 2, 1);
        });
    }

    @Test
    void ac_col_80_required_neighbours_match_native_joins() {
        run("JOINED", session -> {
            var grade = column(BIG, "grade");
            var width = column(BIG, "width");
            String tables = " from mq_ticket44_depot d join mq_ticket44_big b on d.id=b.id";
            matchesSql(session, query(grade, f -> f.gt(width, 0)),
                    "select d.id,d.grade" + tables + " where b.width>0");
            for (var type : List.of(INNER, RIGHT)) {
                var via = TableField.<Big, Post>join(BIG, "via", type);
                var id = ColumnField.of(Row.class, via, "id", Long.class);
                matchesSql(session, query(grade, f -> f.isNotNull(id)), "select d.id,d.grade" + tables
                        + (type == INNER ? " inner" : " right") + " join mq_ticket44_post p on p.id=b.via_id");
            }
            var second = TableField.<Post, Post>join(TableField.<Big, Post>join(BIG, "via", LEFT), "next", LEFT);
            matchesSql(session, query(column(second, "code"), f -> f), "select p.id,n.code from mq_ticket44_post p "
                    + "left join mq_ticket44_big b on b.id=p.id left join mq_ticket44_post v on v.id=b.via_id "
                    + "left join mq_ticket44_post n on n.id=v.next_id");
        });
    }

    @Test
    void ac_col_80_optional_targets_and_repeated_children_keep_their_own_rows() {
        run("JOINED", session -> {
            var tx = session.beginTransaction();
            session.createNativeMutationQuery("update mq_ticket44_post set next_id=null where id=1").executeUpdate();
            session.createNativeMutationQuery("update mq_ticket44_big set width=null where id=4").executeUpdate();
            session.createNativeMutationQuery("update mq_ticket44_post set next_id=3 where id=5").executeUpdate();
            tx.commit();
            session.clear();
            var child = NEXT.treat(Big.class);
            var code = column(child, "code");
            var width = column(child, "width");
            String projected = "select p.id,n.code from mq_ticket44_post p left join mq_ticket44_big b "
                    + "on b.id=p.next_id left join mq_ticket44_post n on n.id=b.id";
            matchesSql(session, query(code, f -> f.isNull(width)), projected + " where b.width is null");
            var ordered = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(code)))
                    .select(SelectSet.of(ID, code)).primaryKey(PrimaryKey.of(ID))
                    .orderBy(width.asc().nullsLast(), ID.asc()).build();
            var expected = session.createNativeQuery(projected + " order by b.width asc nulls last, p.id asc",
                    Object[].class).getResultList().stream().map(r -> new Row((Long) r[0], (Integer) r[1])).toList();
            assertThat(expected).hasSize(posts.size());
            assertThat(list(ordered)).containsExactlyElementsOf(expected);
            for (var selection : List.of(SelectSet.of(ID, code, width), SelectSet.of(ID, width, code))) {
                var q = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(code), r.get(width)))
                        .select(selection).primaryKey(PrimaryKey.of(ID)).build();
                matchesSql(session, q, projected.replace("n.code", "n.code,b.width"));
            }
            var children = TableField.<Post, Post>join(ROOT, "children", LEFT).treat(Big.class);
            matchesSql(session, query(column(children, "code"), f -> f),
                    "select p.id,n.code from mq_ticket44_post p left join (mq_ticket44_post n "
                            + "join mq_ticket44_big b on n.id=b.id) on n.next_id=p.id");
        });
    }

    private void matchesSql(Session session, ModelQuery<Post, ?, Row> q, String sql) {
        var expected = session.createNativeQuery(sql, Object[].class).getResultList().stream()
                .map(r -> new Row((Long) r[0], (Integer) r[1], r.length > 2 ? (Integer) r[2] : null)).toList();
        assertThat(expected).isNotEmpty();
        assertThat(list(q)).containsExactlyInAnyOrderElementsOf(expected);
    }

    private static ModelQuery<Post, ?, Row> beside(OrderedColumnField<Row, ?, Integer> field,
            OrderedColumnField<Row, ?, Integer> other) {
        return ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(field), r.get(other)))
                .select(SelectSet.of(ID, field, other)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc()).build();
    }

    @Test
    void ac_err_04_a_wider_treat_shares_the_join_even_when_only_its_child_is_read() {
        run("JOINED", session -> {
            var next = TableField.<Post, Post>join(ROOT, "next", INNER);
            var depot = next.treat(Depot.class);
            var grade = column(next.treat(Big.class), "grade");
            var reason = "Post.next.treat(Big.class).grade can also show grade on rows outside Big because "
                    + "Post.next also reads Depot. For grade values of all Depot rows, read "
                    + "Post.next.treat(Depot.class).grade.";
            var code = column(depot, "code");
            refuses("list", reason, () -> list(beside(grade, code)));
            var below = column(TableField.join(depot, "onward", INNER), "code");
            refuses("list", reason, () -> list(beside(grade, below)));
            assertThat(list(beside(column(depot, "grade"), code)))
                    .containsExactly(new Row(1L, 36, 6), new Row(2L, 35, 5),
                            new Row(3L, 34, 4), new Row(4L, 4, 3));
            assertThat(list(beside(column(next.treat(Big.class), "width"), code)))
                    .containsExactly(new Row(1L, null, 6), new Row(2L, 55, 5),
                            new Row(3L, 54, 4), new Row(4L, null, 3));
        });
    }

    @Test
    void ac_err_04_disjoint_inner_treats_can_keep_unrelated_rows() {
        run("JOINED", session -> {
            var next = TableField.<Post, Post>join(ROOT, "next", INNER);
            var width = column(next.treat(Big.class), "width");
            var other = column(next.treat(Other.class), "otherNo");
            refuses("list", "Post.next with INNER can include rows matching none of its treated types. "
                    + "Read Post.next with INNER in a separate query for each type.", () -> list(beside(width, other)));
            matchesSql(session, query(width, f -> f), "select p.id,b.width from mq_ticket44_post p "
                    + "join mq_ticket44_big b on b.id=p.next_id");
            matchesSql(session, query(other, f -> f), "select p.id,o.otherNo from mq_ticket44_post p "
                    + "join mq_ticket44_other o on o.id=p.next_id");
        });
    }

    @Test
    void ac_err_04_calculated_values_neither_require_nor_identify_a_big_post() {
        run("JOINED", session -> {
            for (String name : List.of("calculated", "adjusted")) {
                var field = column(BIG, name);
                var reason = "Post.treat(Big.class)." + name + " is calculated even on rows outside Big. "
                        + "For only Big rows, require a non-null plain column of Big through this treat.";
                refuses("list", reason, () -> list(query(field, f -> f)));
                refuses("count", reason, () -> executor.count(query(null, f -> f.gt(field, 0))));
                assertThat(list(query(field, f -> f.gt(column(BIG, "width"), 0))))
                        .containsExactly(new Row(4L, 54), new Row(5L, 55));
                var right = TableField.<Post, Post>join(ROOT, "next", RIGHT).treat(Big.class);
                var test = column(right, name);
                unsupported(() -> list(query(null, f -> f.isNotNull(test))));
            }
        });
    }

    @Test
    void ac_col_80_a_path_starting_at_depot_checks_the_type_for_its_own_grade() {
        run("JOINED_D", session -> {
            var depot = TableField.root(Depot.class);
            var id = ColumnField.of(Row.class, depot, "id", Long.class);
            var grade = column(depot.treat(Big.class), "grade");
            var q = ModelQuery.<Depot, Row>builder(depot, r -> new Row(r.get(id), r.get(grade)))
                    .select(SelectSet.of(id, grade)).primaryKey(PrimaryKey.of(id)).orderBy(id.asc()).build();
            assertThat(ModelQueryExecutor.create(session, Depot.class, ModelQueryConfig.defaults())
                    .list(q, Limit.unlimited())).containsExactly(
                            new Row(3L, null), new Row(4L, 34), new Row(5L, 35), new Row(6L, null));
        });
    }

    @Test
    void ac_col_80_inherited_id_and_overridden_plain_column_prove_the_subtype() {
        run("JOINED", session -> {
            var grade = column(BIG, "grade");
            var id = ColumnField.of(Row.class, BIG, "id", Long.class);
            var rows = List.of(new Row(4L, 34), new Row(5L, 35));
            assertThat(list(query(grade, f -> f.isNotNull(id)))).containsExactlyElementsOf(rows);
            assertThat(list(query(grade, f -> f.gt(column(BIG, "prior"), 0)))).containsExactlyElementsOf(rows);
        });
    }

    @Test
    void ac_col_80_an_optional_association_keeps_the_table_for_the_type_test() {
        run("JOINED", session -> {
            var big = NEXT.treat(Big.class);
            var via = TableField.<Big, Post>join(big, "via", LEFT);
            assertThat(list(beside(column(big, "code"), column(via, "code"))))
                    .containsExactly(new Row(1L, null), new Row(2L, 5, 5), new Row(3L, 4, 4),
                            new Row(4L, null), new Row(5L, null), new Row(6L, null));
        });
    }

    @Test
    void ac_col_80_a_required_leaf_also_requires_big_on_the_same_path() {
        run("JOINED", session -> {
            var depth = column(ROOT.treat(Leaf.class), "depth");
            var grade = column(BIG, "grade");
            assertThat(list(query(grade, f -> f.gt(depth, 0)))).containsExactly(new Row(5L, 35));
            var unrelated = column(NEXT.treat(Leaf.class), "depth");
            refuses("list", ROOT_REASON, () -> list(query(grade, f -> f.gt(unrelated, 0))));
        });
    }

    @Test
    void ac_col_80_a_lower_right_join_does_not_require_the_parent_to_exist() {
        run("JOINED", session -> {
            var next = TableField.<Post, Post>join(ROOT, "next", RIGHT);
            var via = TableField.<Leaf, Post>join(next.treat(Leaf.class), "via", RIGHT);
            var adjusted = column(next.treat(Big.class), "adjusted");
            unsupported(() -> list(beside(adjusted, column(via, "code"))));
        });
    }

    @Test
    void ac_col_80_an_untreated_read_can_remove_the_type_test() {
        run("SINGLE_TABLE", session -> {
            var grade = column(NEXT.treat(Big.class), "grade");
            var prior = column(NEXT, "prior");
            unsupported(() -> list(beside(grade, prior)));
            unsupported(() -> list(query(grade, f -> f.gt(prior, 0))));
            var ordered = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(grade)))
                    .select(SelectSet.of(ID, grade)).primaryKey(PrimaryKey.of(ID))
                    .orderBy(prior.asc().nullsLast(), ID.asc()).build();
            unsupported(() -> list(ordered));
            var sub = SubSelect.of(ID).where(b -> b.gt(grade, 0).gt(prior, 0));
            unsupported(() -> list(query(null, f -> f.in(ID, sub))));
            unsupported(() -> list(query(null, f -> f.exists(sub, (b, o) -> b.compare(ID, Op.EQ, o.column(ID))))));
            assertThat(list(beside(column(NEXT.treat(Big.class), "width"), column(NEXT, "code"))))
                    .containsExactly(new Row(1L, null, 6), new Row(2L, 55, 5), new Row(3L, 54, 4),
                            new Row(4L, null, 3), new Row(5L, null, 2), new Row(6L, null, 1));
        });
    }

    @ParameterizedTest
    @EnumSource(Mapping.class)
    void ac_qa_16_the_type_test_covers_the_whole_start_column_read(Mapping mapping) {
        missingNext = true;
        run(mapping.name(), session -> {
            int perColumn = switch (mapping) {
                case SINGLE_TABLE -> 23;
                case JOINED -> 21;
                case JOINED_D -> 23;
                case TABLE_PER_CLASS -> 9;
            };
            for (String name : List.of("code", "startDefault", "startGenerated", "startCustom")) {
                int right = 0;
                for (Node node : List.of(Node.ROOT_ROW, Node.OPTIONAL, Node.REQUIRED, Node.PRESERVED, Node.MANY)) {
                    right += checkStart(node, name);
                }
                assertThat(right).as(name).isEqualTo(perColumn);
            }
            assertThat(refused).isEqualTo(4 * (25 - perColumn));
            unsupported(() -> list(query(column(BIG, "startBox.startRead"), f -> f)));
        });
    }

    private int checkStart(Node node, String name) {
        var selected = new ArrayList<Row>();
        var grades = new ArrayList<Row>();
        for (Post parent : posts) {
            Post target = node == Node.ROOT_ROW ? parent : parent.next;
            if (target instanceof Big big) {
                selected.add(new Row(parent.id, name.equals("code") ? big.code : 11));
                grades.add(new Row(parent.id, big.grade));
            } else if (node != Node.REQUIRED && node != Node.PRESERVED) {
                selected.add(new Row(parent.id, null));
            }
        }
        var ordered = selected.stream().sorted(Comparator.comparing(Row::value, Comparator.nullsLast(Integer::compare)))
                .map(row -> new Row(row.id, null)).toList();
        var ids = grades.stream().map(row -> new Row(row.id, null)).toList();
        var big = node.path.treat(Big.class);
        var field = column(big, name);
        var filtered = query(null, f -> f.gt(field, 0));
        int right = checkValues(selected, () -> list(query(field, f -> f)));
        right += checkValues(ids, () -> list(filtered));
        right += checkValues(grades, () -> list(query(column(big, "grade"), f -> f.gt(field, 0))));
        right += checkValues(ordered, () -> list(ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), null))
                .select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID))
                .orderBy(field.asc().nullsLast(), ID.asc()).build()));
        statements.clear();
        try {
            assertThat(executor.count(filtered)).isEqualTo(ids.size());
            return right + 1;
        } catch (ModelQueryException failure) {
            assertThat(failure.code()).isEqualTo(MqCode.MQ4016);
            assertThat(statements).isEmpty();
            refused++;
            return right;
        }
    }

    @Test
    void ac_col_80_only_database_generated_timestamps_need_restricted_rows_in_a_shared_table() {
        run("SINGLE_TABLE", session -> {
            var grade = column(BIG, "grade");
            for (String name : List.of("createdAt", "bigCreatedAt")) {
                var time = ColumnField.of(Row.class, BIG, name, LocalDateTime.class);
                assertThat(list(query(grade, f -> f.isNotNull(time))))
                        .containsExactly(new Row(4L, 34), new Row(5L, 35));
            }
            var depotTime = ColumnField.of(Row.class, BIG, "depotCreatedAt", LocalDateTime.class);
            unsupported(() -> list(query(null, f -> f.isNotNull(depotTime))));
            var nextTime = ColumnField.of(Row.class, NEXT.treat(Big.class), "depotCreatedAt", LocalDateTime.class);
            assertThat(list(query(null, f -> f.isNotNull(nextTime))))
                    .containsExactly(new Row(2L, null), new Row(3L, null));
            var database = ColumnField.of(Row.class, BIG, "databaseTime", LocalDateTime.class);
            unsupported(() -> list(query(null, f -> f.isNotNull(database))));
            assertThat(list(query(grade, f -> f.gt(column(BIG, "width"), 0).isNotNull(database))))
                    .containsExactly(new Row(4L, 34), new Row(5L, 35));
        });
    }

    @Test
    void ac_err_04_missing_defaults_leave_restricted_rows_and_type_tests_available() {
        run("SINGLE_TABLE", session -> {
            var factory = session.getSessionFactory().unwrap(SessionFactoryImplementor.class);
            new HibernateUniqueKeys().disintegrate(factory, null);
            var width = column(BIG, "width");
            String reason = "Post.treat(Big.class).width could show a value outside Big because the mapping's "
                    + "column defaults could not be read. Restore Hibernate's Model Query integration or start "
                    + "the query at Big for only those rows.";
            refuses("list", reason, () -> list(query(width, f -> f)));
            refuses("count", reason, () -> executor.count(query(null, f -> f.isNotNull(width))));
            assertThat(list(query(column(NEXT.treat(Big.class), "width"), f -> f)))
                    .containsExactly(new Row(1L, null), new Row(2L, 55), new Row(3L, 54),
                            new Row(4L, null), new Row(5L, null), new Row(6L, null));
            assertThat(list(query(column(BIG, "startCustom"), f -> f)))
                    .containsExactly(new Row(1L, null), new Row(2L, null), new Row(3L, null),
                            new Row(4L, 11), new Row(5L, 11), new Row(6L, null));
            assertThat(list(query(width, f -> f.gt(column(BIG, "startDefault"), 0))))
                    .containsExactly(new Row(4L, 54), new Row(5L, 55));
        });
    }

    @ParameterizedTest
    @EnumSource(Mapping.class)
    void ac_col_80_a_subtype_default_on_a_root_and_left_join_depends_on_the_table(Mapping mapping) {
        missingNext = true;
        run(mapping.name(), session -> {
            // Plain Post 1 was inserted without supplied. Only the shared table gives it the default.
            var root = column(BIG, "supplied");
            var next = column(NEXT.treat(Big.class), "supplied");
            if (mapping == Mapping.SINGLE_TABLE) {
                assertThat(session.createNativeQuery("select supplied from mq_ticket44_post where id = 1",
                        Integer.class).getSingleResult()).isEqualTo(999);
                String reason = "Post.treat(Big.class).supplied can have a database-supplied value on rows outside "
                        + "Big. For only Big rows, require a non-null plain column of Big through this treat.";
                refuses("list", reason, () -> list(query(root, f -> f)));
                unsupported(() -> list(query(column(BIG, "grade"), f -> f.gt(root, 0))));
            } else {
                var expected = posts.stream().map(post -> new Row(post.id,
                        post instanceof Big big ? big.supplied : null)).toList();
                assertThat(list(query(root, f -> f))).containsExactlyElementsOf(expected);
                var factory = session.getSessionFactory().unwrap(SessionFactoryImplementor.class);
                new HibernateUniqueKeys().disintegrate(factory, null);
                assertThat(list(query(root, f -> f))).containsExactlyElementsOf(expected);
                assertThat(list(query(column(BIG, "grade"), f -> f.gt(root, 0))))
                        .containsExactly(new Row(4L, 34), new Row(5L, 35));
            }
            var expected = posts.stream().map(post -> new Row(post.id,
                    post.next instanceof Big big ? big.supplied : null)).toList();
            assertThat(list(query(next, f -> f))).containsExactlyElementsOf(expected);
        });
    }

    @Test
    void ac_col_80_database_values_cannot_identify_the_subtype_in_a_shared_table() {
        run("SINGLE_TABLE", session -> {
            var generated = column(ROOT.treat(Leaf.class), "leafNum");
            unsupported(() -> list(query(column(BIG, "grade"), f -> f.gt(generated, 0))));
            for (var name : List.of("supplied", "declared", "computed", "automatic")) {
                var field = column(BIG, name);
                unsupported(() -> list(query(field, f -> f)));
                unsupported(() -> executor.count(query(null, f -> f.isNotNull(field))));
            }
        });
    }

    @Test
    void ac_col_80_the_terminal_embedded_column_must_stay_null_too() {
        run("SINGLE_TABLE", session -> {
            for (var name : List.of("info.adapted", "info.filled", "info.derived")) {
                var field = column(BIG, name);
                unsupported(() -> list(query(field, f -> f)));
                unsupported(() -> executor.count(query(null, f -> f.isNotNull(field))));
                assertThat(list(query(field, f -> f.gt(column(BIG, "width"), 0))))
                        .containsExactly(new Row(4L, 11), new Row(5L, 11));
            }
        });
    }

    @Test
    void ac_col_80_an_intermediate_association_needs_an_explicit_restriction() {
        run("JOINED", session -> {
            var grade = column(BIG, "grade");
            var end = column(TableField.join(BIG, "onward", LEFT), "code");
            unsupported(() -> list(query(grade, f -> f.gt(end, 0))));
            var inner = column(TableField.join(BIG, "onward", INNER), "code");
            var expected = List.of(new Row(4L, 34), new Row(5L, 35));
            assertThat(list(query(grade, f -> f.gt(end, 0).gt(column(BIG, "width"), 0))))
                    .containsExactlyElementsOf(expected);
            assertThat(list(query(grade, f -> f.gt(inner, 0)))).containsExactlyElementsOf(expected);
        });
    }

    @Test
    void ac_col_80_an_untreated_child_can_leave_the_parent_restricted() {
        run("JOINED", session -> {
            var next = TableField.<Post, Post>join(ROOT, "next", INNER);
            var grade = column(next.treat(Big.class), "grade");
            var end = column(TableField.join(next, "next", LEFT), "code");
            assertThat(list(beside(grade, end))).containsExactly(new Row(2L, 35, 2), new Row(3L, 34, 3));
            unsupported(() -> list(beside(grade, column(TableField.join(next, "next", INNER), "code"))));
            unsupported(() -> list(beside(grade, column(TableField.join(next, "children", LEFT), "code"))));
        });
    }

    @Test
    void ac_qa_16_both_treated_values_are_observed_on_each_row() {
        run("SINGLE_TABLE", session -> {
            var width = column(NEXT.treat(Big.class), "width");
            var grade = column(NEXT.treat(Depot.class), "grade");
            assertThat(list(beside(width, grade))).containsExactly(new Row(1L, null, 36), new Row(2L, 55, 35),
                    new Row(3L, 54, 34), new Row(4L, null, 4), new Row(5L, null, null), new Row(6L, null, null));
        });
    }

    @Test
    void ac_qa_16_a_filtered_collection_and_independent_right_aliases_keep_different_rows() {
        run("SINGLE_TABLE", session -> {
            for (var join : List.of(LEFT, RIGHT)) {
                var children = TableField.<Post, Post>join(ROOT, "children", join);
                var grade = column(children.treat(Big.class), "grade");
                var filtered = query(grade, f -> f.gt(column(children, "prior"), 0));
                if (join == LEFT) {
                    unsupported(() -> list(filtered));
                } else {
                    assertThat(list(filtered)).containsExactly(new Row(2L, 35), new Row(3L, 34));
                }
                assertThat(list(query(grade, f -> f.gt(column(children.treat(Big.class), "width"), 0))))
                        .containsExactly(new Row(2L, 35), new Row(3L, 34));
                if (join == RIGHT) {
                    assertThat(list(beside(grade, column(children, "prior"))))
                            .containsExactly(new Row(2L, 35, 15), new Row(3L, 34, 14));
                }
            }
            for (var association : List.of("next", "children")) {
                var first = TableField.<Post, Post>join(ROOT, association, RIGHT);
                var second = first.as("second");
                assertThat(list(beside(column(first.treat(Big.class), "grade"),
                        column(second.treat(Depot.class), "grade"))))
                        .containsExactlyInAnyOrder(new Row(2L, 35, 35), new Row(3L, 34, 34),
                                new Row(null, null, 4), new Row(null, null, 36));
            }
        });
    }

    private void checkPages(ModelQuery<Post, ?, Row> q, List<Row> expected) {
        assertThat(list(q)).containsExactlyElementsOf(expected);
        assertThat(executor.count(q)).isEqualTo(expected.size());
        for (int offset = 0; offset <= expected.size(); offset += 2) {
            var page = executor.page(q, PageSpec.ofOffset(offset, 2), CountMode.COUNT);
            assertThat(page.total()).hasValue(expected.size());
            assertThat(page.content()).containsExactlyElementsOf(expected.subList(offset,
                    Math.min(expected.size(), offset + 2)));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_err_05_an_independent_to_one_preserves_the_other_read(boolean named) {
        run("SINGLE_TABLE", session -> {
            var next = named ? NEXT.as("independent") : NEXT;
            var width = column(next.treat(Big.class), "width");
            var parents = posts.stream().map(p -> new Row(p.id, p.next instanceof Big b ? b.width : null)).toList();
            var paired = parents.stream().map(r -> new Row(r.id, r.value, r.id.intValue())).toList();
            var own = column(next, "code");
            checkPages(beside(width, own), posts.stream().map(p -> new Row(p.id,
                    p.next instanceof Big b ? b.width : null, p.next.code)).toList());
            for (var path : List.of(next, NEXT.as("fresh"))) {
                var end = column(TableField.join(path, "next", LEFT), "code");
                var child = beside(width, end);
                var entity = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(width)))
                        .select(SelectSet.of(ID, width)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc())
                        .customize((s, j, q, cb, p) -> q.where(cb.isNotNull(path.resolve(j)))).build();
                var outer = column(path, "code");
                var exists = query(width, f -> f.exists(SubSelect.of(ID),
                        (a, o) -> a.compare(column(ROOT, "code"), Op.EQ, o.column(outer))));
                if (path == next) {
                    String cause = "Post.next.treat(Big.class).width can hide rows needed by Post.next";
                    String fix = ". Use Post.next.as(newAlias) with an unused alias for that read.";
                    refuses("list", cause + ".next" + fix, () -> list(child));
                    refuses("list", cause + fix, () -> list(entity));
                    refuses("page", cause + ".code" + fix,
                            () -> executor.page(exists, PageSpec.ofOffset(0, 2), CountMode.COUNT));
                } else {
                    checkPages(child, paired);
                    checkPages(entity, parents);
                    checkPages(exists, parents);
                }
            }
            var via = column(TableField.join(NEXT.treat(Big.class), "via", LEFT), "code");
            refuses("list", "Post.next.treat(Big.class).via can hide rows of other types. No equivalent single "
                    + "read is supported. Start a second query at Big for its via values.",
                    () -> list(query(via, f -> f)));
            var big = TableField.root(Big.class);
            var key = ColumnField.of(Row.class, big, "id", Long.class);
            var code = column(TableField.join(big, "via", LEFT), "code");
            var q = ModelQuery.<Big, Row>builder(big, r -> new Row(r.get(key), r.get(code)))
                    .select(SelectSet.of(key, code)).primaryKey(PrimaryKey.of(key)).orderBy(key.asc()).build();
            var subtype = ModelQueryExecutor.create(session, Big.class, ModelQueryConfig.defaults());
            assertThat(subtype.list(q, Limit.unlimited())).containsExactly(new Row(4L, 4), new Row(5L, 5));
        });
    }

    @Test
    void ac_err_05_an_inner_treat_can_also_hide_a_correlated_read() {
        run("SINGLE_TABLE", session -> {
            var step = TableField.<Post, Post>join(ROOT, "next", INNER);
            var width = column(step.treat(Big.class), "width");
            for (var path : List.of(step, step.as("independent"))) {
                var outer = column(path, "code");
                var exists = query(width, f -> f.exists(SubSelect.of(ID),
                        (a, o) -> a.compare(column(ROOT, "code"), Op.EQ, o.column(outer))));
                if (path == step) {
                    refuses("list", "Post.next.treat(Big.class).width can hide rows needed by Post.next.code. "
                            + "Use Post.next.as(newAlias) with an unused alias for that read.", () -> list(exists));
                } else {
                    checkPages(exists, posts.stream().filter(p -> p.next instanceof Big)
                            .map(p -> new Row(p.id, ((Big) p.next).width)).toList());
                }
            }
        });
    }

    @ParameterizedTest
    @EnumSource(value = Mapping.class, names = {"SINGLE_TABLE", "JOINED"})
    void ac_err_05_a_right_sibling_can_leave_the_calculation_without_a_row(Mapping mapping) {
        run(mapping.name(), session -> {
            var required = TableField.<Post, Post>join(ROOT, "next", INNER).treat(Big.class);
            var right = TableField.<Post, Post>join(ROOT, "next", RIGHT).as("unmatched");
            var code = column(right, "code");
            var big = TableField.root(Big.class);
            var key = ColumnField.of(Row.class, big, "id", Long.class);
            var subtype = ModelQueryExecutor.create(session, Big.class, ModelQueryConfig.defaults());
            // A SINGLE_TABLE formula fails the earlier shared-column check.
            String name = mapping == Mapping.SINGLE_TABLE ? "adjusted" : "calculated";
            refuses("list", "Post.next.treat(Big.class)." + name + " can give a value where RIGHT leaves no "
                    + "Big row. Read " + name + " in a second query starting at Big and match by id.",
                    () -> list(beside(column(required, name), code)));
            var value = column(big, name);
            var q = ModelQuery.<Big, Row>builder(big, r -> new Row(r.get(key), r.get(value)))
                    .select(SelectSet.of(key, value)).primaryKey(PrimaryKey.of(key)).orderBy(key.asc()).build();
            assertThat(subtype.list(q, Limit.unlimited())).containsExactly(new Row(4L, 54), new Row(5L, 55));
        });
    }

    @Test
    void ac_col_81_defaults_apply_to_every_alias_and_definitions_need_a_plain_type() {
        run("SINGLE_TABLE", session -> {
            var width = column(BIG, "width");
            refuses("list", "Post.treat(Big.class).generatedAlias can have a database-supplied value on rows "
                    + "outside Big. For only Big rows, require a non-null plain column of Big through this treat.",
                    () -> list(query(column(BIG, "generatedAlias"), f -> f)));
            if (COLUMN_OPTIONS) {
                assertThat(session.createNativeQuery("select extra_number from mq_ticket44_post where id=1",
                        Integer.class).getSingleResult()).isEqualTo(88);
                for (String name : List.of("extraNumber", "extraNumberAlias")) {
                    var field = column(BIG, name);
                    String reason = "Post.treat(Big.class)." + name + " can have a database-supplied value on "
                            + "rows outside Big. For only Big rows, require a non-null plain column of Big through "
                            + "this treat.";
                    refuses("list", reason, () -> list(query(field, f -> f)));
                    refuses("count", reason, () -> executor.count(query(null, f -> f.isNotNull(field))));
                    checkPages(query(field, f -> f.isNotNull(width)), List.of(new Row(4L, 72), new Row(5L, 72)));
                }
            }
            var alias = column(BIG, "suppliedAlias");
            refuses("list", "Post.treat(Big.class).suppliedAlias can have a database-supplied value on rows outside "
                    + "Big. For only Big rows, require a non-null plain column of Big through this treat.",
                    () -> list(query(alias, f -> f)));
            checkPages(query(alias, f -> f.isNotNull(width)), List.of(new Row(4L, 11), new Row(5L, 11)));
            assertThat(session.createNativeQuery("select nested_no from mq_ticket44_post where id=1", Integer.class)
                    .getSingleResult()).isEqualTo(91);
            for (String name : List.of("nestedNo", "safeNo")) {
                var field = column(BIG, name);
                String reason = "Post.treat(Big.class)." + name + " may have a value outside Big because of "
                        + "columnDefinition. For only Big rows, require a non-null plain column of Big. For a check "
                        + "constraint, use @Check instead of columnDefinition.";
                refuses("list", reason, () -> list(query(field, f -> f)));
                refuses("list", reason, () -> list(query(width, f -> f.gt(field, 0))));
                // The selected grade is checked first. The definition cannot prove that only Big rows survive.
                refuses("list", ROOT_REASON, () -> list(query(column(BIG, "grade"), f -> f.gt(field, 0))));
                checkPages(query(field, f -> f.isNotNull(width)), List.of(new Row(4L, 16), new Row(5L, 16)));
            }
            checkPages(query(column(BIG, "checkedNo"), f -> f), posts.stream()
                    .map(p -> new Row(p.id, p instanceof Big ? 16 : null)).toList());
        });
    }

    @Test
    void ac_qa_17_count_keeps_a_left_collection_needed_only_for_selection_or_order() {
        childrenPerParent = 3;
        run("JOINED", session -> {
            var children = TableField.<Post, Post>join(ROOT, "children", LEFT);
            var width = column(children.treat(Big.class), "width");
            var expected = new ArrayList<Row>();
            for (var parent : posts) {
                var kids = posts.stream().filter(p -> p.next == parent).toList();
                if (kids.isEmpty()) {
                    expected.add(new Row(parent.id, null));
                }
                for (var child : kids) {
                    expected.add(new Row(parent.id, child instanceof Big b ? b.width : null));
                }
            }
            assertThat(expected).hasSize(10);
            var selected = query(width, f -> f);
            assertThat(list(selected)).containsExactlyInAnyOrderElementsOf(expected);
            assertThat(executor.count(selected)).isEqualTo(expected.size());
            var ordered = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), null))
                    .select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID))
                    .orderBy(ID.asc(), width.asc().nullsLast()).build();
            checkPages(ordered, expected.stream().map(r -> new Row(r.id, null)).toList());
        });
    }

    @ParameterizedTest
    @EnumSource(value = Mapping.class, names = {"SINGLE_TABLE", "TABLE_PER_CLASS"})
    void ac_qa_17_a_filter_on_either_treat_keeps_the_shared_elements(Mapping mapping) {
        childrenPerParent = posts.size();
        run(mapping.name(), session -> {
            var children = TableField.<Post, Post>join(ROOT, "children", LEFT);
            var width = column(children.treat(Big.class), "width");
            var code = column(children, "code");
            for (var sibling : List.of(Sibling.WIDER, Sibling.NARROWER, Sibling.DISJOINT)) {
                var other = column(children.treat(sibling.type), sibling.field);
                var rows = posts.stream().map(p -> new Row(p.next.id, p instanceof Big b ? b.width : null,
                        sibling.value(p))).toList();
                var pair = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(width), r.get(other)))
                        .select(SelectSet.of(ID, width, other)).primaryKey(PrimaryKey.of(ID))
                        .orderBy(ID.asc(), code.asc());
                for (var field : List.of(width, other)) {
                    var filtered = pair.where(f -> f.gt(field, 0)).build();
                    var expected = rows.stream().filter(r -> (field == width ? r.value : r.other) != null).toList();
                    if (mapping == Mapping.TABLE_PER_CLASS) {
                        // Ordering by the untreated code retains a concrete union branch. The count drops the order.
                        unsupported(() -> list(filtered));
                        unsupported(() -> executor.page(filtered, PageSpec.ofOffset(0, 2), CountMode.COUNT));
                        assertThat(executor.count(filtered)).isEqualTo(expected.size());
                    } else {
                        checkPages(filtered, expected);
                    }
                }
                var either = pair.where(f -> f.or(a -> a.gt(width, 0), a -> a.gt(other, 0))).build();
                unsupported(() -> list(either));
                unsupported(() -> executor.count(either));
                unsupported(() -> executor.page(either, PageSpec.ofOffset(0, 2), CountMode.COUNT));
            }
        });
    }

    @Test
    void ac_err_05_a_second_query_keeps_every_child_of_a_mixed_parent() {
        childrenPerParent = posts.size();
        run("SINGLE_TABLE", session -> {
            var children = TableField.<Post, Post>join(ROOT, "children", LEFT);
            var width = column(children.treat(Big.class), "width");
            var code = column(children, "code");
            var unsafe = beside(width, code);
            String reason = "Post.children.treat(Big.class).width can hide other elements of Post.children. "
                    + "For matching elements only, use INNER or filter on a non-null plain column of Big. "
                    + "Read all elements in a second query without treat.";
            refuses("list", reason, () -> list(unsafe));
            refuses("list", reason, () -> list(query(width, f -> f)));
            var matching = posts.stream().filter(Big.class::isInstance)
                    .map(p -> new Row(p.next.id, ((Big) p).width)).toList();
            for (var type : List.of(LEFT, INNER)) {
                var step = TableField.<Post, Post>join(ROOT, "children", type);
                var field = column(step.treat(Big.class), "width");
                var q = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(field)))
                        .select(SelectSet.of(ID, field)).primaryKey(PrimaryKey.of(ID))
                        .where(f -> type == LEFT ? f.isNotNull(field) : f).orderBy(ID.asc(), field.asc()).build();
                checkPages(q, matching);
            }
            var child = TableField.<Post, Post>join(ROOT, "children", INNER);
            var value = column(child, "code");
            var all = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(value)))
                    .select(SelectSet.of(ID, value)).primaryKey(PrimaryKey.of(ID))
                    .orderBy(ID.asc(), value.asc()).build();
            checkPages(all, posts.stream().map(p -> new Row(p.next.id, p.code)).toList());
        });
    }

    private enum Companion {
        NONE, ID, CODE, PRIOR, KEY, OPTIONAL, REQUIRED, CHILDREN, NARROWER, WIDER, DISJOINT;

        OrderedColumnField<Row, ?, ?> field(TableField<?, Post> step) {
            return switch (this) {
                case NONE -> null;
                case ID, KEY -> ColumnField.of(Row.class, step, this == ID ? "id" : "next", Long.class);
                case CODE, PRIOR -> column(step, this == CODE ? "code" : "prior");
                case OPTIONAL, REQUIRED -> column(
                        TableField.join(step, "next", this == OPTIONAL ? LEFT : INNER), "code");
                case CHILDREN -> column(TableField.join(step, "children", LEFT), "code");
                case NARROWER -> column(step.treat(Leaf.class), "depth");
                case WIDER -> column(step.treat(Depot.class), "grade");
                case DISJOINT -> column(step.treat(Other.class), "otherNo");
            };
        }

        Integer read(Post p) {
            return switch (this) {
                case NONE -> null;
                case ID -> p.id.intValue();
                case CODE -> p.code;
                case PRIOR -> p.prior;
                case KEY -> p.next.id.intValue();
                case OPTIONAL, REQUIRED, CHILDREN -> p.next.code;
                case NARROWER -> Sibling.NARROWER.value(p);
                case WIDER -> Sibling.WIDER.value(p);
                case DISJOINT -> Sibling.DISJOINT.value(p);
            };
        }

        boolean unrestricted(Node node, Mapping mapping) {
            boolean joined = mapping == Mapping.JOINED || mapping == Mapping.JOINED_D;
            if (node == Node.MANY && !joined) {
                return false;
            }
            return switch (this) {
                case ID, CODE, PRIOR, REQUIRED, CHILDREN -> true;
                case OPTIONAL, KEY -> joined && (node == Node.OPTIONAL || node == Node.MANY);
                default -> false;
            };
        }
    }

    private enum Use { SELECT, FILTER, ORDER }

    @ParameterizedTest
    @EnumSource(Mapping.class)
    void ac_qa_16_other_reads_of_the_same_step_and_the_source_of_its_value(Mapping mapping) {
        run(mapping.name(), session -> {
            var fields = new ArrayList<>(List.of("width", "code", "grade", "adjusted", "computed", "supplied",
                    "info.plain", "info.adapted", "info.derived", "info.filled"));
            if (mapping != Mapping.TABLE_PER_CLASS) {
                fields.add("calculated");
            }
            int right = 0;
            for (var node : List.of(Node.ROOT_ROW, Node.OPTIONAL, Node.REQUIRED, Node.PRESERVED, Node.MANY)) {
                for (var companion : Companion.values()) {
                    for (var use : Use.values()) {
                        // Rotate sources independently of the companion across the five nodes and three clauses.
                        int index = companion.ordinal() + node.ordinal() * 3 + use.ordinal();
                        String name = fields.get(index % fields.size());
                        var expected = expectedRows(mapping, node, companion, use, name);
                        right += checkValues(expected, () -> readTogether(node, companion, use, name),
                                name.startsWith("info.") && node != Node.ROOT_ROW);
                    }
                }
            }
            assertThat(right + refused).isEqualTo(165);
            assertThat(right).as(mapping.name()).isEqualTo(mapping.shared);
        });
    }

    private List<Row> expectedRows(Mapping mapping, Node node, Companion companion, Use use, String name) {
        List<Row> result = new ArrayList<>();
        for (var post : posts) {
            boolean root = node == Node.ROOT_ROW;
            Post p = root ? post : post.next;
            boolean present = root || p instanceof Big || companion.unrestricted(node, mapping)
                    || companion == Companion.WIDER && p instanceof Depot
                    || companion == Companion.DISJOINT && p instanceof Other;
            if (!present && (node == Node.REQUIRED || node == Node.PRESERVED || companion == Companion.REQUIRED)) {
                continue;
            }
            Integer other = present ? companion.read(p) : null;
            if (use == Use.FILTER && companion != Companion.NONE && other == null) {
                continue;
            }
            Integer first = p instanceof Big big ? switch (name) {
                case "code" -> big.code;
                case "grade" -> big.grade;
                case "width", "adjusted", "calculated" -> big.width;
                default -> 11;
            } : null;
            result.add(new Row(post.id, first, other));
        }
        if (use == Use.ORDER) {
            result.sort(Comparator.comparing(Row::other, Comparator.nullsLast(Integer::compare)));
        }
        return use == Use.SELECT ? result : result.stream().map(r -> new Row(r.id(), r.value())).toList();
    }

    private List<Row> readTogether(Node node, Companion companion, Use use, String name) {
        var first = column(node.path.treat(Big.class), name);
        var other = companion.field(node.path);
        boolean pair = use == Use.SELECT && other != null;
        var query = ModelQuery.<Post, Row>builder(ROOT, r -> {
            Number value = pair ? (Number) r.get(other) : null;
            return new Row(r.get(ID), r.get(first), value == null ? null : value.intValue());
        }).select(pair ? SelectSet.of(ID, first, other) : SelectSet.of(ID, first)).primaryKey(PrimaryKey.of(ID));
        if (use == Use.FILTER && other != null) {
            query = query.where(f -> f.isNotNull(other));
        }
        return list(use == Use.ORDER && other != null
                ? query.orderBy(other.asc().nullsLast(), ID.asc()).build() : query.orderBy(ID.asc()).build());
    }

    private enum Sibling {
        NONE(Big.class, "width"), NARROWER(Leaf.class, "depth"), WIDER(Depot.class, "grade"),
        DISJOINT(Other.class, "otherNo");

        final Class<? extends Zone> type;
        final String field;

        Integer value(Post p) {
            return switch (this) {
                case NONE -> null;
                case NARROWER -> p instanceof Leaf leaf ? leaf.depth : null;
                case WIDER -> p instanceof Depot depot ? depot.grade : null;
                case DISJOINT -> p instanceof Other other ? other.otherNo : null;
            };
        }

        Sibling(Class<? extends Zone> type, String field) {
            this.type = type;
            this.field = field;
        }
    }

    @ParameterizedTest
    @EnumSource(Mapping.class)
    void ac_qa_16_start_type_sibling_and_read_expression(Mapping mapping) {
        run(mapping.name(), session -> {
            int right = 0;
            var zone = TableField.root(Zone.class);
            var fields = session.getMetamodel().entity(Big.class).getAttributes().stream()
                    .map(Attribute::getName).filter(name -> List.of("width", "grade", "calculated", "adjusted")
                            .contains(name)).sorted().toList();
            assertThat(fields).hasSize(mapping == Mapping.TABLE_PER_CLASS ? 3 : 4);
            for (var sibling : Sibling.values()) {
                for (String field : fields) {
                    right += checkRoot(session, Post.class, ROOT, sibling, field);
                    right += checkRoot(session, Zone.class, zone, sibling, field);
                    for (var join : List.of(LEFT, INNER, RIGHT)) {
                        var next = TableField.<Post, Post>join(ROOT, "next", join);
                        var first = column(next.treat(Big.class), field);
                        var expected = posts.stream().filter(p -> join == LEFT || p.next instanceof Big
                                || sibling.type.isInstance(p.next))
                                .map(p -> new Row(p.id, value(p.next, field), sibling.value(p.next))).toList();
                        right += checkValues(expected, () -> list(sibling == Sibling.NONE ? query(first, f -> f)
                                : beside(first, column(next.treat(sibling.type), sibling.field))));
                    }
                }
            }
            assertThat(right + refused).isEqualTo(fields.size() * 20);
            assertThat(right).as(mapping.name()).isEqualTo(mapping.combinations);
        });
    }

    private <E extends Post> int checkRoot(Session session, Class<E> type, TableField<E, E> root,
            Sibling sibling, String field) {
        var id = ColumnField.of(Row.class, root, "id", Long.class);
        var first = column(root.treat(Big.class.asSubclass(type)), field);
        var expected = posts.stream().filter(type::isInstance)
                .map(p -> new Row(p.id, value(p, field), sibling.value(p))).toList();
        return checkValues(expected, () -> {
            var other = sibling == Sibling.NONE ? null
                    : column(root.treat(sibling.type.asSubclass(type)), sibling.field);
            var selection = other == null ? SelectSet.of(id, first) : SelectSet.of(id, first, other);
            var q = ModelQuery.<E, Row>builder(root,
                    r -> new Row(r.get(id), r.get(first), other == null ? null : r.get(other)))
                    .select(selection).primaryKey(PrimaryKey.of(id)).orderBy(id.asc()).build();
            return ModelQueryExecutor.create(session, type, ModelQueryConfig.defaults()).list(q, Limit.unlimited());
        });
    }

    private static Integer value(Post post, String field) {
        return post instanceof Big big ? field.equals("grade") ? big.grade : big.width : null;
    }

    private int checkValues(List<Row> expected, Supplier<List<Row>> read) {
        return checkValues(expected, read, false);
    }

    private int checkValues(List<Row> expected, Supplier<List<Row>> read, boolean embeddedJoin) {
        statements.clear();
        try {
            assertThat(read.get()).containsExactlyElementsOf(expected);
            return 1;
        } catch (ModelQueryException e) {
            if (embeddedJoin && e.code() == MqCode.MQ1002) {
                assertThat(e.getMessage()).contains("Post has no attribute 'info'");
            } else {
                assertThat(e.code()).isEqualTo(MqCode.MQ4016);
            }
            assertThat(statements).isEmpty();
            refused++;
            return 0;
        }
    }

    @Embeddable
    static class Key implements Serializable {
        Long section;
        Long number;

        @Override
        public boolean equals(Object other) {
            return other instanceof Key key && Objects.equals(section, key.section)
                    && Objects.equals(number, key.number);
        }

        @Override
        public int hashCode() {
            return Objects.hash(section, number);
        }
    }

    @Entity(name = "mq_ticket44_compound")
    static class Compound {
        @EmbeddedId Key key;
        Long sequenceNo;
    }

    @Entity(name = "mq_ticket44_line")
    static class Line extends Compound {
        Integer amount;
    }

    @Entity(name = "mq_ticket44_detail")
    static class Detail {
        @Id Long id;
    }

    @Entity(name = "mq_ticket44_special")
    @SecondaryTable(name = "mq_ticket44_extra")
    static class Special extends Detail {
        @ColumnDefault("999") @Column(table = "mq_ticket44_extra") Integer amount;
    }

    @Test
    void ac_col_80_an_embedded_id_still_hits_the_composite_key_check() {
        run("SINGLE_TABLE", session -> {
            var root = TableField.root(Compound.class);
            var key = ColumnField.of(Row.class, root, "sequenceNo", Long.class);
            var amount = column(root.treat(Line.class), "amount");
            var q = ModelQuery.<Compound, Row>builder(root, r -> new Row(r.get(key), r.get(amount)))
                    .select(SelectSet.of(key, amount)).primaryKey(PrimaryKey.of(key)).build();
            var reader = ModelQueryExecutor.create(session, Compound.class, ModelQueryConfig.defaults());
            statements.clear();
            var failure = assertThrows(ModelQueryException.class, () -> reader.list(q, Limit.unlimited()));
            assertThat(failure.code()).isEqualTo(MqCode.MQ4016);
            assertThat(failure).hasMessageContaining("composite id");
            assertThat(statements).isEmpty();
        }, Compound.class, Line.class);
    }

    @ParameterizedTest
    @EnumSource(value = Mapping.class, names = {"SINGLE_TABLE", "JOINED"})
    void ac_col_80_a_secondary_table_default_keeps_the_plain_column_rules(Mapping mapping) {
        run(mapping.name(), session -> {
            var tx = session.beginTransaction();
            var detail = new Detail();
            detail.id = 1L;
            var special = new Special();
            special.id = 2L;
            special.amount = 17;
            session.persist(detail);
            session.persist(special);
            tx.commit();
            session.clear();
            var root = TableField.root(Detail.class);
            var id = ColumnField.of(Row.class, root, "id", Long.class);
            var amount = column(root.treat(Special.class), "amount");
            var q = ModelQuery.<Detail, Row>builder(root, r -> new Row(r.get(id), r.get(amount)))
                    .select(SelectSet.of(id, amount)).primaryKey(PrimaryKey.of(id)).orderBy(id.asc()).build();
            var executor = ModelQueryExecutor.create(session, Detail.class, ModelQueryConfig.defaults());
            if (mapping == Mapping.JOINED) {
                statements.clear();
                var error = assertThrows(ModelQueryException.class, () -> executor.list(q, Limit.unlimited()));
                assertThat(error.code()).isEqualTo(MqCode.MQ4016);
                assertThat(error).hasMessageContaining("secondary table is measured on SINGLE_TABLE only");
                assertThat(statements).isEmpty();
            } else {
                assertThat(executor.list(q, Limit.unlimited())).containsExactly(new Row(1L, null), new Row(2L, 17));
            }
        }, Detail.class, Special.class);
    }
}
