package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;

/**
 * Registry of {@code MQnnnn} codes raised by the library (spec reference/90). A code's meaning is fixed once released
 * (INV-10); each constant carries its default message.
 *
 * @implSpec R-ERR-01
 */
@Incubating
public enum MqCode {

    /**
     * A column's declared type does not match the entity attribute (R-COL-08), or two compared columns do not store
     * their values alike (R-COL-14).
     */
    MQ1001("A column's declared type does not match the entity attribute"),

    /**
     * An attribute named by a column or join does not exist on its entity (R-COL-01, R-COL-08), or a written column
     * goes through a to-one or a collection to an attribute the root's row does not hold (R-WRT-34, D-422).
     */
    MQ1002("An attribute named by a column or join does not exist"),

    /**
     * A column or table sits on a root entity the query is not rooted at (R-COL-01); also a column over an entity join
     * the query does not bind, and a named source or entity-join column under a join plan (R-SRC-23, R-FCH-07).
     */
    MQ1003("A column or table sits on a root entity the query is not rooted at"),

    /**
     * A write's filter reads a to-one by its id where the provider does not report that the foreign key references the
     * target's primary key (R-COL-29).
     */
    MQ1004("A write's filter reads a to-one by its id whose foreign key does not reference the target's primary key"),

    /** Two {@code TableField}s share a join key but carry different {@code on(...)} conditions (R-COL-04). */
    MQ1101("Two table fields share a join key but carry different on(...) conditions"),

    /** {@code on(...)} used without {@code as(...)} (R-COL-04). */
    MQ1102("on(...) requires an alias; add as(...)"),

    /** Two {@code Agg.of} fields share a name with different expressions (R-AGG-02). */
    MQ1103("Two Agg.of fields share a name with different expressions"),

    /** {@code as(...)}, {@code on(...)} or {@code presentBy(...)} on a root {@code TableField} (R-COL-03, R-COL-04). */
    MQ1104("as(...), on(...) and presentBy(...) apply to a join, not to a root"),

    /** {@code FieldIndex.only} names a key the index doesn't hold, or leaves a kept set empty (R-COL-24). */
    MQ1105("FieldIndex.only names a key the index doesn't hold, or leaves a kept set empty"),

    /** R-COL-34: a treated node has an invalid source, subtype or join modifier. */
    @Incubating
    MQ1106("treat(...) requires an untreated entity node and a strict mapped subtype; modify joins before treating"),

    /**
     * A nested model's join is mapped wrongly or not at all under a {@code @Join}: a {@link JoinScope} pair of another
     * kind, target, anchor or registration, a join registered {@code within} a {@code @Join} its anchors are not
     * under, or a scoped row asked for a column on a joined root its scope does not map (D-214, D-216).
     */
    @Incubating
    MQ1107("A nested model's join is not mapped, or mapped to an outer join it does not stand for"),

    /**
     * {@code MQ1108} rejects an embeddable's {@code on(...)} when Hibernate would drop the condition
     * because the embeddable has no separate table. Put the condition in the filter instead.
     */
    @Incubating
    MQ1108("An embeddable has no table for on(...), so the condition would be lost. Put it in the filter"),

    /** {@code keyset()} or {@code primaryKeyFirst(...)} without a primary key (R-QRY-03). */
    MQ1201("keyset() and primaryKeyFirst(...) require a primary key"),

    /** {@code build()} called without {@code select(...)} or {@code fetch(...)} (R-QRY-02, R-FCH-02). */
    MQ1202("build() without select(...) or fetch(...)"),

    /** {@code ModelQuery.builder} given a join instead of a root {@code TableField} (R-QRY-02). */
    MQ1203("ModelQuery, ModelUpdate and ModelDelete builders take a root TableField, not a join"),

    /** {@code PrimaryKeyFirst.whenOffsetAbove} with a negative offset (R-QRY-03). */
    MQ1204("PrimaryKeyFirst.whenOffsetAbove(...) takes an offset that is not negative"),

    /** A customizer changed protected clauses or dropped source check columns (R-QRY-11, D-33, D-147). */
    MQ1205("A QueryCustomizer changed ordering, grouping, distinct or HAVING, or dropped source check columns"),

    /** A primary-key column of array type, which cannot identify a row (R-QRY-12). */
    MQ1206("A primary-key column of array type cannot identify a row"),

    /** {@code keyset()} with a {@code Float} or {@code Double} order or primary-key column (R-QRY-13). */
    MQ1207("keyset() cannot page by a Float or Double column"),

    /** {@code keyset()} with an expression order key, whose cursor is defined over attribute values (R-QRY-16). */
    MQ1208("keyset() cannot order by an expression, whose cursor is defined over attribute values"),

    /** A lock on a grouped query, which has no row to lock (R-QRY-17). */
    MQ1209("A lock on a grouped query has no row to lock"),

    /** A value-form filter received {@code null}, or {@code add(label, ...)} a null or blank label (R-INS-03). */
    MQ1301("A value-form filter received null, or add(label, ...) a null or blank label"),

    /** A column or nested {@code exists(...)} path is not on or below the enclosing {@code exists} path (R-FLT-11). */
    MQ1302("A column or nested exists(...) path inside exists(...) is not on or below the given path"),

    /** A {@code Filters} or {@code Having} used after its operator returned, or while a nested one runs (D-23). */
    MQ1303("A Filters or Having was used outside its own operator"),

    /** {@code exists(...)} given a root instead of a join path (R-FLT-11). */
    MQ1304("exists(...) takes a join path, not a root"),

    /** A {@code Filters.add} predicate returned {@code null} (D-24). */
    MQ1305("A Filters.add(...) predicate returned null; skip it explicitly with when(...)"),

    /** One {@code in} or {@code notIn} filter has more values than one statement binds (R-FLT-09). */
    MQ1306("An in(...) or notIn(...) filter has more values than one statement can bind"),

    /** A statement binds more values than one statement takes, though no one filter does (R-FLT-09, D-80). */
    MQ1307("A statement binds more values than one statement can bind; narrow its filters"),

    /**
     * A column converter's {@code toAttribute} rejected a value, such as an {@code Instant} beyond {@code Timestamp}.
     */
    MQ1308("A value cannot be converted to its column's attribute type"),

    /**
     * {@code exists} or {@code notExists} over a sub-select, or a correlated child, whose correlation lifts no outer
     * column (R-FLT-17, R-FCH-25).
     */
    MQ1309("exists(...) or notExists(...) over a sub-select, or a correlated child, needs a correlation that lifts an "
            + "outer column"),

    /** An {@code Outer.column} resolved outside the correlation it was made in, or lifted through two levels. */
    MQ1310("An Outer.column was resolved outside the correlation it was made in, or lifted through two levels"),

    /** A lifted path crosses a to-many join, starts at another root or is an entity join's own row. */
    MQ1311("A lifted column must follow a to-one path of the outer root"),

    /** {@code in} or {@code notIn} over a sub-select with an embeddable-valued column on either side. */
    MQ1312("in(...) and notIn(...) over a sub-select do not take an embeddable-valued column"),

    /** An operator's renderer or {@code prepare} returned {@code null} or threw (R-FLT-20, D-168). */
    @Incubating
    MQ1313("A filter operator's renderer or prepare returned null or threw"),

    /** A correlated group key, or a grouped selection/order lifting a non-group-key column (R-COL-33). */
    @Incubating
    MQ1314("A correlated value cannot be a group key and must lift only group keys in grouped selections and orders"),

    /** A {@code fullTextMatch} configuration that is not a plain SQL identifier (R-VND-23, D-173). */
    @Incubating
    MQ1315("A full-text configuration must be a plain, optionally schema-qualified SQL identifier"),

    /** A wrapped or direct filter outside its supported site (R-SPR-20, R-SPR-22). */
    @Incubating
    MQ1316("Wrapped and direct filters require the statement's own entity root. "
            + "Wrapped filters also require a supported render site."),

    /** A fetch in an isolated filter's sub-query (R-SPR-20). */
    @Incubating
    MQ1317("An isolated filter cannot fetch an association"),

    /** Unknown request filter (R-FLT-31). */
    @Incubating
    MQ1318("Unknown request filter"),

    /** Malformed request filter (R-FLT-31). */
    @Incubating
    MQ1319("Malformed request filter"),

    /** Cannot convert request filter value (R-FLT-31). */
    @Incubating
    MQ1320("Cannot convert request filter value"),

    /** Operator does not apply to request filter type (R-FLT-31). */
    @Incubating
    MQ1321("Operator does not apply to request filter type"),

    /** Invalid GraphQL connection arguments (R-GQL-04). */
    @Incubating
    MQ1322("Invalid GraphQL connection arguments"),

    /** The GraphQL selection cannot be mapped (R-GQL-02). */
    @Incubating
    MQ1323("The GraphQL selection cannot be mapped"),

    /** An allow-listed request filter has a reserved name (R-FLT-30). */
    @Incubating
    MQ1324("A request filter has a reserved name"),

    /**
     * {@code MQ1325} rejects a join in {@code exists} or {@code notExists} that can lose or repeat rows
     * or read another link's key. Test the attribute directly or use a separate test on the collection path.
     */
    @Incubating
    MQ1325("A join in exists could lose or repeat rows or read another link. Test the path directly"),

    /**
     * A collection filter can lose rows without a root, or two reads of a RIGHT step can disagree.
     * Try {@code exists} for a positive collection test or declare the step LEFT if the changed rows suit.
     */
    @Incubating
    MQ1326("A RIGHT join could lose rows or read a missing value. Declare the step LEFT"),

    /** A selected non-aggregate column or expression does not fit the group-by (R-AGG-08, R-AGG-14). */
    MQ1401("A selected non-aggregate column or expression does not fit the group-by"),

    /** Keyset paging or primary-key-first on a grouped query (R-AGG-10). */
    MQ1402("keyset() and primaryKeyFirst(...) are refused on a grouped query"),

    /** {@code Agg.sum} or {@code Agg.sumAsLong} over a column whose SQL sum type is not its result type (R-AGG-03). */
    MQ1403("Agg.sum or Agg.sumAsLong over a column whose SQL sum type differs from the declared result type"),

    /** An aggregate passed to {@code groupBy} (R-AGG-05). */
    MQ1404("groupBy(...) takes columns, not aggregates"),

    /** An {@code Agg.of} expression returned {@code null} or has a Java type other than the declared one (R-AGG-02). */
    MQ1405("An Agg.of expression returned null or an expression of another Java type"),

    /** An {@code orderBy} key that does not fit the grouping (R-AGG-08, R-AGG-14). */
    MQ1406("An orderBy key does not fit the grouping"),

    /** {@code having(...)} on an ungrouped query (R-AGG-07). */
    MQ1407("having(...) needs a grouped query: a groupBy or a selected aggregate"),

    /** An aggregate function over a column that has a {@code ColumnConverter} (R-AGG-04). */
    MQ1408("An aggregate function, or round over a min or max, does not take a column that has a ColumnConverter"),

    /** A grouped query selects a column under a {@code presentBy} join whose key is not grouped by (R-AGG-09). */
    MQ1409("A grouped query selects a column under a presentBy join whose key columns are not all group keys"),

    /** A group key reads a to-one as its whole entity, which has no portable {@code GROUP BY} (R-AGG-05, D-137). */
    MQ1410("A group key reads a to-one as its whole entity; group by its id or a column of the target"),

    /** An exact average over an input with no exact rendering, or a round scale outside 0 to 30 (R-AGG-18). */
    MQ1411("An exact average takes a BigDecimal, Long, Integer or Short input, and a round scale is 0 to 30"),

    /**
     * An aggregate's {@code filter} that cannot be placed: repeated, on {@code Agg.of} or correlated (R-AGG-17). Also a
     * {@code firstBy} whose ties no key breaks: a value or order key read through a to-many join, or rows of a source
     * without a unique key (R-AGG-16).
     */
    MQ1412("An aggregate filter is repeated, sits on Agg.of, or reads a correlated value or a to-many path; "
            + "a firstBy value or order key is read through a to-many join, or its rows have no unique key"),

    /** An expression reads a column with a {@code ColumnConverter} (R-COL-17). */
    MQ1501("An expression reads a column with a ColumnConverter, which the database computes over without applying it"),

    /** An expression or a filter operator is given a null or a value of a type it cannot bind (R-COL-18, R-FLT-21). */
    MQ1502("An expression is given a null value, or it or a filter operator a value of a type it cannot bind"),

    /** {@code dividedBy} over two integral operands (R-COL-17). */
    MQ1503("dividedBy over two integral operands, whose division truncates on some vendors"),

    /** A CASE condition has no filter left (R-COL-17). */
    MQ1504("A CASE condition has no filter left, so it would always match"),

    /** A CASE condition uses {@code add(...)}, {@code exists(...)}, a sub-select or an {@code op} (R-COL-17). */
    MQ1505("A CASE condition uses add(...), exists(...), a sub-select or op(...)"),

    /** {@code function(name, ...)} with a name that is not a plain identifier or is a built-in aggregate (R-COL-17). */
    MQ1506("function(name, ...) with a name that is not a plain SQL identifier or is a built-in aggregate"),

    /** An expression's declared type is not the type the provider resolves (R-COL-17). */
    MQ1507("An expression's declared type is not the type the provider resolves"),

    /** A column-typed constant cannot be rendered as a literal (R-COL-27). */
    MQ1508("A column-typed constant cannot be rendered as a literal"),

    /** A sequence value cannot be read: a bad name, a filter, having, order or group key, no sequences (R-COL-28). */
    MQ1509("A sequence value cannot be read here"),

    /** An aggregate reads a correlated value, including through an expression (R-COL-33). */
    @Incubating
    MQ1510("A correlated value cannot be aggregated; select it through @Computed"),

    /** A correlated count, sum or first crosses a to-many join in its inner query (R-COL-33). */
    @Incubating
    MQ1511("A correlated count, sum or first crosses a to-many join; use Filters.exists(path, inner)"),

    /**
     * A query reads a {@code QueryParam} it does not bind; a write or an engine-built
     * statement reads a param it cannot bind (R-COL-40).
     */
    @Incubating
    MQ1512("A QueryParam is read but not bound"),

    /** Two distinct params read in one scope share a name (R-COL-40). */
    @Incubating
    MQ1513("Two QueryParams read in one scope share a name"),

    /** A bare param and its tied operand have different boxed attribute types (R-COL-40). */
    @Incubating
    MQ1514("A QueryParam does not match its tied attribute type"),

    /** A bulk write chose its rows with {@code where(...)} and no predicate is left (R-WRT-12). */
    MQ1601("A bulk write's where(...) left no predicate; all() is the only way to write every row"),

    /** A column is assigned twice in one update (R-WRT-13). */
    MQ1602("A column is assigned twice in one update"),

    /** {@code set(column, null)}; NULL is written with {@code setNull} (R-WRT-06). */
    MQ1603("set(column, null) is refused; write NULL with setNull(...) or a change set"),

    /** An assigned column is not on the update's root, as through a self-referencing join (R-WRT-06). */
    MQ1604("An assigned column is not on the update's root"),

    /** A primary-key or {@code @Version} column is assigned (R-WRT-13, D-61). */
    MQ1605("A primary-key or @Version column is not assignable"),

    /**
     * {@code expectVersion} with {@code keepVersion} and nothing to write, or, on first execution, on a root with no
     * {@code @Version} or with a value of the wrong type, or a {@code @Version} of a type a bulk update cannot
     * increment unless {@code keepVersion} (R-WRT-07, R-WRT-16, D-61).
     */
    MQ1606("expectVersion(...) or the @Version attribute cannot apply to this update"),

    /**
     * A generated change set's {@code from(model, columns)} names a column the change set does not write: a key, a
     * joined or filter-only column, or an aggregate (R-WRT-04).
     */
    MQ1607("Changes.from(...) names a column that is not writable"),

    /** A bulk write's {@code @PrimaryKey} is not the root entity's id, checked on first execution (R-WRT-08, D-61). */
    MQ1608("A bulk write's primary key does not name exactly the root entity's id attributes"),

    /**
     * {@code setExpression} on a converted column, on a to-one of several foreign key columns in an insert, or on one
     * in a bulk update where the provider reports that one expression does not write the whole key (R-WRT-14,
     * R-WRT-57).
     */
    MQ1609("setExpression(...) does not take a column that has a ColumnConverter, nor a to-one whose foreign key it "
            + "would store wrongly or in part"),

    /**
     * An update {@code throughEntities()} combined with {@code keepVersion()}, {@code expectVersion(v)} or a
     * {@code setExpression}, at {@code build()} (R-WRT-41, R-WRT-46).
     */
    MQ1610("An entity-mode update does not take keepVersion(), expectVersion(...) or setExpression(...)"),

    /**
     * A write assignment's path is not a basic singular attribute of the root, or two assignments of overlapping
     * kinds name one root and path, on the first write per root per factory (R-WRT-49).
     */
    MQ1611("A write assignment does not name one assignable basic attribute of the root"),

    /**
     * A write assignment's type does not fit its attribute, or its supplier returned {@code null} or a value of the
     * wrong type (R-WRT-49).
     */
    MQ1612("A write assignment's type or value does not fit its attribute"),

    /**
     * A write's {@code setExpression(column, ExpressionField)} reads a column or binds a parameter, or the provider's
     * {@code InsertSupport} cannot render a computed insert value (R-WRT-53).
     */
    MQ1613("A write expression must read no column and bind nothing"),

    /** A join plan whose join ends up with no selected column (R-FCH-07). */
    MQ1701("A join plan's join has no selected column"),

    /**
     * A column a fetch plan needs, a child's key or an enricher's column, is read through a to-many join; checked on
     * first execution (R-FCH-02).
     */
    MQ1702("A column a fetch plan needs is read through a to-many join"),

    /** A fetch plan names the same child or join twice (R-FCH-01). */
    MQ1703("A fetch plan names the same child or join twice"),

    /** A fetch plan with a child on a grouped query, at any join depth (R-FCH-10). */
    MQ1704("A fetch plan with a child on a grouped query"),

    /** A join plan selects an aggregate or an expression, which cannot be re-rooted under the join (R-FCH-07). */
    MQ1705("A join plan selects an aggregate or an expression, which cannot be re-rooted under its join"),

    /** {@code Enricher.byKeys(...).reading(...)} with no {@code key(...)} (R-FCH-15, D-114). */
    MQ1706("Enricher.byKeys(...).reading(...) with no key(...)"),

    /** {@code Enricher.Keys.batchSize(n)} with {@code n} below 1 (R-FCH-15). */
    MQ1707("Enricher.Keys.batchSize(n) with n below 1"),

    /**
     * A key-group definition that doesn't match its child or query (its key type, a param it binds that nothing
     * reads, {@code verifyMissing} with no {@code bind} or on a to-many child), a group param read other than as the
     * child or {@code groupWhen} allows, or {@code verifyMissing(all)} unequal to {@code groupWhen}'s catch-all
     * (R-FCH-18, D-206, D-208).
     */
    @Incubating
    MQ1708("A key-group definition doesn't match its child or query, a group param is read as it can't be, or two "
            + "catch-alls are unequal"),

    /**
     * A correlated child whose correlation lifts a parent column off the parent root's plain to-one associations (an
     * entity or source join, a treated node), a correlated child's lift read outside its correlation but in the
     * child's own query, a correlation that reads a {@code QueryParam}, a correlated child with no bound written, with
     * key groups, or whose child query is grouped or has no primary key; at the plan build, before the parent's
     * statement (R-FCH-25, D-138, D-288). A lift crossing a join whose bound {@code joinFilter} reads a
     * {@code QueryParam} is refused at the parent query's {@code build()}, still before its statement (D-198).
     */
    @Incubating
    MQ1711("A correlated child's lift, bound or key groups don't fit its correlation"),

    /**
     * A value, map or element child's statement that joins a collection besides its element collection, which would
     * repeat its values, or an element child whose {@code isElement()} disagrees with its join; at the plan build,
     * before the parent's statement (R-FCH-19, R-FCH-20, R-FCH-21, D-247, D-259).
     */
    @Incubating
    MQ1713("A value, map or element child's statement joins a collection besides its element collection"),

    /** A non-empty map child filter needs an element-model value (R-FCH-20, D-263). */
    @Incubating
    MQ1714("A map child's filter needs an @ElementModel value"),

    /** A child cannot be ranked safely by firstPerParent (R-FCH-27, D-343). */
    @Incubating
    MQ1715("firstPerParent cannot rank this child"),

    /** A projected child cap exceeds the application maximum (R-FCH-28, D-349). */
    @Incubating
    MQ1716("firstPerParent exceeds maxPerParent"),

    /**
     * An insert column not mapped, mapped twice or from a column that stores its values unlike it, set twice or set
     * though the model has it, or not on the root; a to-one whose foreign key does not hold the value written;
     * {@code lockKeys()} on insert-values; or {@code insertReturningKeys} with {@code commitEachChunk()} (R-WRT-27,
     * R-WRT-29, R-WRT-32, R-WRT-33, D-117).
     */
    MQ1801("An insert column is unmapped, mapped or set twice, mapped from one stored unlike it, a to-one whose "
            + "foreign key does not hold the value written, or not on the root; or the insert's chunk options do not "
            + "apply"),

    /** An insert row with a {@code null} assigned id, or a model naming the id against its generator (R-WRT-26). */
    MQ1802("An insert's id does not match the root's generator, or a row has a null assigned id"),

    /** A {@code null} insert row (R-WRT-30). */
    MQ1803("An insert row is null"),

    /**
     * A conflict clause the insert cannot render as asked: its columns, a {@code doUpdate} assignment or {@code where},
     * or a target the vendor does not honour (R-WRT-34, R-WRT-36, D-116).
     */
    MQ1804("A conflict clause names columns, assignments or filters it cannot apply"),

    /**
     * An unsupported generator, generated composite id part or {@code @MapsId} (R-WRT-26), or a constructor-only
     * embeddable under {@code persist} (R-WRT-39). Also an abstract target, including under {@code persist}, or a
     * bulk insert into a root written through several tables ({@code JOINED}, a secondary table or a to-one join
     * table), or one the provider reports would lose named columns, as into a {@code TABLE_PER_CLASS} parent with
     * subclasses on some setups (R-WRT-54).
     */
    MQ1805("The insert's root has a generator or a mapping the insert cannot write"),

    /** A {@code chunked} insert-select whose source and target overlap, or whose tables are unknown (R-WRT-28). */
    MQ1806("A chunked insert-select's source and target overlap"),

    /**
     * Keys requested for an {@code IDENTITY} or assigned id, or a key type that is not the root's id type (R-WRT-33,
     * D-117).
     */
    MQ1807("The insert's keys cannot be returned as asked, or its key type is not the root's id type"),

    /** Two rows of one insert-values call share a conflict-key tuple (R-WRT-37). */
    MQ1808("Two rows of one insert share a conflict key"),

    /**
     * A {@code persist(persist, returning)} query with a clause or a selected column the flushed entity cannot fill,
     * on first execution per factory (R-WRT-48).
     */
    MQ1809("A persist returning query must select only what the flushed entity holds, with no other clause"),

    /**
     * {@code keyset()} or {@code primaryKeyFirst(...)} over a non-unique source, whose key a keyset cursor cannot
     * identify a row by (R-SRC-09). Raised at the outer {@code build()}. Also a window over such a source whose value
     * depends on the order of tied rows, such as {@code ROW_NUMBER} or {@code LAG}, raised at {@code build()} of the
     * query or source that declares it (R-SRC-04).
     */
    MQ1901("keyset(), primaryKeyFirst(...) or an order-sensitive window over a non-unique source"),

    /**
     * A recursive source built wrongly: a {@code maxDepth} below 1 or above {@code Integer.MAX_VALUE - 2},
     * {@code recursive(...)} or {@code tree(...)} on a model with no {@code @Depth}, a {@code @Depth} model built
     * without the step, a {@code where} that reads the source's own {@code @Depth} field, or a step whose two keys do
     * not store their values alike (R-SRC-07, R-PROC-37, R-COL-14). Raised where the source is built, before any
     * statement.
     */
    MQ1902("recursive(...) or tree(...): maxDepth is out of range, the step and @Depth do not match, the source "
            + "filters by its own depth, or the step's keys are not stored alike"),

    /**
     * A row lock on a query that reads a source: the source's rows come from a CTE, which a locking clause cannot
     * follow, so {@code withLock} over a source is refused before any statement (R-SRC-11).
     */
    MQ1903("A row lock on a query that reads a source"),

    /**
     * Two branches of one {@code union} or {@code unionAll} carry the same discriminator value, which would make the
     * combined rows ambiguous by key; raised where the operation is built (R-SRC-06). {@code intersect} and
     * {@code except} don't check the values. Also a recursive source on either side of any set operation, which a
     * recursive model cannot be a branch of (R-SRC-07), and sides with different fields or keys. Raised where a source
     * is built for a key that is not its full group set or the inner source's key (R-SRC-02), and for a clause that
     * reads its own discriminator (R-SRC-06).
     */
    MQ1904("Two branches of one union or unionAll carry the same discriminator value, a branch is recursive or does "
            + "not match the other, or a source has a wrong key or reads its own discriminator"),

    /**
     * A hand-written {@code ColumnField} or {@code TableField.join} over a source root, which the processor's metamodel
     * cannot check; a generated outer column uses {@code ColumnField.over} with the source's constant (R-SRC-10).
     */
    MQ1905("A hand-written column or join over a source root"),

    /**
     * A source's {@code where} predicate whose path crosses a to-many join, which no join inside a CTE can express:
     * two conditions on one joined line would match different lines, so the predicate is refused and the user points
     * it at {@code Filters.exists(path, inner)} (R-SRC-03). Also a field of an ungrouped source that crosses one, which
     * would repeat the source's row once per joined line (R-SRC-02).
     */
    MQ1906("A source where predicate crosses a to-many join, use Filters.exists; or an ungrouped source's field does, "
            + "group the source"),

    /** A source root with a missing or mismatched inner source, or an entity root given one (R-SRC-16). */
    @Incubating
    MQ1907("A source over a source needs an inner source of its root's shape; an entity root takes none"),

    /** A correlated expression in a source's field list (R-SRC-16). */
    @Incubating
    MQ1908("A source cannot carry a correlated field; select it in an outer query instead"),

    /** A sub-select whose own root is a source (R-FLT-27). */
    @Incubating
    MQ1909("A sub-select cannot be rooted at a source; read the source in an outer query instead"),

    /**
     * A hand-written {@code SourceJoin} binding that is not unique, or joined on a partial key, a repeated or non-key
     * field, a converted key, a pair not stored alike (R-COL-14) or an outer column that is not a to-one read of the
     * root, an unbound or source-anchored entity join, or a {@code LEFT} one below an {@code INNER} source; raised when
     * the query is built, or at first resolution for an outer column through a to-many path (R-SRC-21, D-187, D-218,
     * D-219).
     */
    @Incubating
    MQ1910("A joined source must be unique, joined on its full key, once, and read its outer columns to one row"),

    /**
     * An entity join is bound twice, has an invalid source or column anchor (a chain over an unbound, later, own or
     * source-anchored entity join, an {@code INNER} one on a {@code LEFT} one, a to-many path), or does not pair that
     * source with every basic entity id attribute exactly once using the same boxed Java types, pairs an anchor with
     * an attribute that is not stored alike (R-COL-14), or names an entity
     * class the render options' metamodel rejects. Without a metamodel the renderer or provider decides (Hibernate may
     * throw its own {@code IllegalArgumentException}; a {@code From} whose model is no {@code EntityType} is MQ4014)
     * (R-SRC-23, R-SRC-24, D-215).
     */
    @Incubating
    MQ1911("An entity join must bind one entity, anchored on the root or an earlier join, to its full id, once"),

    /**
     * A request-bound join filter has an unsafe target or value, targets an entity join the query does not bind, or a
     * query could bypass its ON; also a join that resolves to INNER below a join-filtered join, or an {@code INNER}
     * entity join or joined source whose anchor reads through one, refused at statement build rather than at
     * {@code build()} (R-COL-39, D-194, D-195, D-218).
     */
    @Incubating
    MQ1912("A join filter must read only its LEFT join's own columns, values and constants, "
            + "and no INNER join may read through it"),

    /** Nonpositive page size, maxPerParent or firstPerParent, or a negative limit (R-EXE-06, R-FCH-11). */
    MQ2001("Page and chunk sizes, maxPerParent and firstPerParent must be positive, and limits nonnegative"),

    /** A negative offset (R-EXE-06). */
    MQ2002("An offset must not be negative"),

    /** {@code one} read a second row (R-EXE-12). */
    MQ2003("A single-row read found more than one row"),

    /** {@code byKeys} read a row whose key equals none of the requested values (R-EXE-13). */
    MQ2005("A row read by byKeys has a key equal to none of the requested values"),

    /** Streaming on a vendor whose driver buffers the whole result outside a transaction (R-EXE-08). */
    MQ2101("Streaming requires a transaction on this vendor"),

    /** A locked read outside a transaction, where the provider would throw at the locked statement (R-EXE-14). */
    MQ2102("A locked read needs an active transaction"),

    /** A row's primary key mapped to {@code null} during export or primary-key-first paging (R-PAG-03). */
    MQ2201("A row's primary key mapped to null during export or primary-key-first paging"),

    /** A keyset column is NULL and has no explicit null precedence (R-PAG-05). */
    MQ2202("A keyset column is NULL and the column has no explicit null precedence"),

    /** An operation needing a primary key on a query without one (R-QRY-03, R-EXE-12). */
    MQ2203("An operation needing a primary key ran on a query without one"),

    /** Key-based paging over a selection read through a to-many join (R-PAG-13). */
    MQ2204("Offset export of an ungrouped query, keyset paging or the primary-key-first phase selected a column, "
            + "an expression included, through a to-many join"),

    /**
     * A keyset page holds the cursor's own primary key, or a keyset export page holds a key of the page before
     * (R-PAG-14, R-PAG-24, D-31).
     */
    MQ2205("A keyset page repeated the cursor's key or an export repeated a key from the previous page. "
            + "A cursor value changed on binding, a row moved past the cursor or the source has a duplicate key"),

    /** The customizer narrows the phases differently on a query with {@code primaryKeyFirst(...)} (R-PAG-15). */
    MQ2206("The phases of a query with primaryKeyFirst(...) disagree on its rows"),

    /** A keyset page asked of a query without {@code keyset()} (R-PAG-16, R-QRY-03). */
    MQ2207("A keyset page needs a keyset() query; add keyset() or page by PageSpec"),

    /** A malformed or edited keyset cursor (R-PAG-18). */
    MQ2208("The keyset cursor is not one this library issued; start again with KeysetSpec.first"),

    /** A keyset cursor from another sort, treat, direction, precedence, entity or deployment (R-PAG-19). */
    MQ2209("The keyset cursor belongs to another order (sort, treat, direction, null precedence, entity or deployment "
            + "changed); start again with KeysetSpec.first"),

    /** A keyset column cannot be carried in a cursor, or makes it longer than 8192 characters (R-PAG-17, R-PAG-18). */
    MQ2210("A keyset column cannot be carried in a cursor, or makes it longer than 8192 characters"),

    /** A lock on a read that refuses one, or on a query whose built statement has a join (R-EXE-14). */
    MQ2211("A lock is refused on this read, or on a query whose statement has a join"),

    /**
     * A read that identifies a row by its key over a non-unique source: {@code export}, {@code byKeys},
     * {@code one(q, key)}, a fetch plan with a child, a join plan or an enricher. Also an offset {@code page} or a
     * {@code first} that would need a selected column the database cannot order as a tie-breaker (a LOB or a JSON
     * type). Raised at the executor call, before any statement (R-SRC-09).
     */
    MQ2212("A key-identified read over a non-unique source, or an unorderable tie-breaker column"),

    /** A duplicate primary key in a read that relies on a unique row identity (R-PAG-26). */
    MQ2213("More than one row has the same primary key"),

    /** A treated offset page contradicts its total; logged once per query as a WARNING, never thrown (R-PAG-27). */
    MQ2214("A treated offset page returned more rows than its total allows"),

    /**
     * A query with key groups read by anything but {@code byKeys} or {@code one(q, key)}: its group params have a
     * value only in a keyed read's rounds. Raised at the executor call, before any statement (R-EXE-18, D-207).
     */
    @Incubating
    MQ2215("A query with key groups is read by anything but byKeys or one(query, key)"),

    /** A generated mapper read NULL for a primitive field (R-GEN-09, D-391). */
    @Incubating
    MQ2216("A column read into a primitive field is NULL"),

    /** A sort property names no selected column or aggregate, or more than one (R-QRY-14, D-52). */
    MQ2301("A sort property resolves to no selected column or to more than one"),

    /** A bulk write or {@code persist} ran without an active transaction (R-WRT-18, R-WRT-39). */
    MQ2501("A bulk write or persist needs an active transaction"),

    /** A per-chunk write failed; earlier chunks stay committed (R-WRT-20). */
    MQ2502("A per-chunk write failed"),

    /**
     * An entity-mode update loaded a proxy the persistence context held for a row, and no provider support can unwrap
     * it, before any entity of the chunk is changed (R-WRT-42, R-WRT-45, D-119).
     */
    MQ2503("An entity-mode update loaded a proxy that no ProviderSupport can unwrap"),

    /** A to-one child finds two distinct rows for one key (R-FCH-04). */
    MQ2601("A to-one child found two distinct rows for one key"),

    /** An {@code Enricher.of} returns a page of another size, or {@code null} (R-FCH-08). */
    MQ2602("An Enricher.of returned a page of another size, or null"),

    /** A parent has more children than {@code maxPerParent}, or a child load's round reads its row cap (R-FCH-11). */
    MQ2603("A parent has more children than maxPerParent, or a child load's round reached its row cap"),

    /** A child row's key equals none of its round's keys, as a case-insensitive collation allows (R-FCH-05). */
    MQ2604("A child row's key equals none of the keys of its round"),

    /** {@code stream} with a fetch plan that has a child, a join plan or an enricher (R-FCH-09). */
    MQ2605("stream cannot run a fetch plan with a child, join plan or enricher"),

    /** An {@code Enricher.byKey} or {@code byKeys} lookup returned {@code null} (R-FCH-08, R-FCH-15). */
    MQ2606("An Enricher.byKey or byKeys lookup returned null"),

    /** A key-group function returned {@code null}; the message names the key (R-FCH-18, D-204). */
    @Incubating
    MQ2607("A key-group function returned null"),

    /**
     * Logged {@code WARNING}, never thrown: a key's row was found only by the {@code verifyMissing} re-read, once per
     * definition, naming it and a sample key (R-FCH-18, D-206).
     */
    @Incubating
    MQ2608("A key's row was found only by the verifyMissing re-read, outside its key's group"),

    /**
     * Two entries with one Java key for one parent in a map element collection (R-FCH-20, D-248).
     */
    @Incubating
    MQ2609("A parent has duplicate map entries for one Java key"),

    /**
     * A recursive source's tree is deeper than its {@code maxDepth}, which the statement it was read from found with a
     * level past the limit; the message names the first offending key (R-SRC-07).
     */
    MQ2701("A recursive source recurses deeper than its maxDepth"),

    /**
     * A recursive source's graph closed a cycle, so one key is reachable by two paths; the statement it was read from
     * found a marked row, and the message names the first offending key (R-SRC-07, R-SRC-08).
     */
    MQ2702("A recursive source's graph closed a cycle"),

    /** A tree source reaches a node twice; names the model and the key's first column (R-SRC-14). */
    @Incubating
    MQ2703("A tree source's walk reaches a node key twice"),

    /**
     * A hand-written window violates the same result type or order rule as a generated one: a type that is not the
     * function's result over its argument, or a missing required order (R-PROC-36, R-SRC-04).
     */
    @Incubating
    MQ3032("Invalid window result type or missing required order"),

    /**
     * {@code modelquery.vendor} or {@code modelquery.target-vendors}, or {@code ModelQueryConfig.vendor(String)} or
     * {@code targetVendors(String...)}, names an unknown vendor (R-VND-04, R-VND-19).
     */
    MQ4001("modelquery.vendor or modelquery.target-vendors names an unknown vendor"),

    /** Two {@code VendorProfile}s registered for the same vendor with no precedence rule (R-VND-03). */
    MQ4002("Two VendorProfiles are registered for the same vendor"),

    /** A configuration value is outside its allowed range (integration/50 §3). */
    MQ4003("A configuration value is outside its allowed range"),

    /** {@code commitEachChunk()} with no {@code ChunkTransactions}, or none that serves the factory (R-WRT-19). */
    MQ4004("commitEachChunk() needs a ChunkTransactions that serves the EntityManagerFactory"),

    /**
     * {@code modelquery.vendor} is set with more than one {@code EntityManagerFactory} and no
     * {@code ModelQueryConfigurer} (R-SPR-13, D-54).
     */
    MQ4005("modelquery.vendor is set with several EntityManagerFactory beans and no ModelQueryConfigurer"),

    /**
     * A {@code ModelQueryConfig} bean of the application's own drops a {@code VendorProfile},
     * {@code WriteAssignment} or {@code ChunkTransactions} bean, or a set {@code modelquery.*} property
     * (R-SPR-13, D-54).
     */
    MQ4006("A ModelQueryConfig bean of the application drops a VendorProfile,"
            + " WriteAssignment or ChunkTransactions bean,"
            + " or a set modelquery.* property"),

    /**
     * A repository declares {@code ModelQueryRepository} for an entity other than its own domain type (R-SPR-12).
     */
    MQ4007("A repository's ModelQueryRepository entity is not the repository's domain type"),

    /**
     * The starter cannot add the repository fragment because the factory bean definition already sets
     * {@code customImplementation} (R-SPR-02, D-113).
     */
    MQ4008("The starter cannot add the repository fragment because the factory bean definition already sets "
            + "customImplementation"),

    /** A bulk insert on a factory whose persistence provider has no {@code InsertSupport} (R-VND-14). */
    MQ4009("A bulk insert needs an InsertSupport for the factory's persistence provider"),

    /** A locked read whose provider cannot render the lock (R-VND-15, R-EXE-14). */
    MQ4010("A lock cannot be rendered by the factory's persistence provider"),

    /** A returning write the factory's database and provider cannot return rows for (R-WRT-50, R-VND-17). */
    MQ4011("A write cannot return its rows on the factory's database and persistence provider"),

    /**
     * A factory's configured or detected vendor is not one of the declared target vendors; the message names the
     * factory, the vendor, how it was found and the target vendors (R-VND-19, R-SPR-17, D-133).
     */
    MQ4012("The factory's database vendor is not one of the declared target vendors"),

    /**
     * The portability dry run cannot boot a factory offline for a target: the persistence provider's
     * {@code ProviderSupport} has no offline properties for it, a class list finds no single persistence provider, the
     * boot reached JDBC, or the target names no database product (R-INS-10, R-VND-20).
     */
    MQ4013("The portability dry run cannot boot a factory offline for the target"),

    /**
     * The persistence provider lacks a source, ordered sub-query or source-feature renderer, including a tree's
     * duplicate-key check, or can't render an operator feature; raised at build time, before any statement (R-SRC-11,
     * R-SRC-14, R-COL-32, R-VND-25, R-VND-23, R-AGG-16, R-AGG-18, R-VND-30, R-VND-32); also an entity-join renderer
     * that does not call {@code on} exactly once, returns another join than the one it passed to {@code on}, or
     * returns one with no ON, naming the renderer class (R-VND-32).
     */
    MQ4014("The persistence provider lacks a renderer for a source, ordered sub-query, source feature, "
            + "entity join, treated path, operator feature, exact average or first-by aggregate"),

    /**
     * The target's vendor lacks a source, operator or aggregate feature the query uses, {@code VendorProfile#sources},
     * {@code VendorProfile#operators} or {@code VendorProfile#aggregates} returning false for it, or a recursion
     * deeper than {@code maxRecursionDepth()}; raised before any statement (R-SRC-11, R-VND-23, R-AGG-16).
     */
    MQ4015("The target's vendor lacks a source, operator or aggregate feature the query uses, or the recursion is "
            + "deeper than it allows"),

    /**
     * A treated statement cannot preserve R-COL-35 (R-VND-26). A RIGHT step treated under JOINED can include
     * other subtypes. Use LEFT if unmatched rows are unnecessary or start at the other entity.
     */
    @Incubating
    MQ4016("The provider refuses a treated statement's shape, anchoring or uses"),

    /** A recursive source cannot be read through another source on this database version (D-269). */
    @Incubating
    MQ4018("The database version cannot read a recursive source through another source"),

    /** Checked tree reads can silently lose rows on this database version (D-303). */
    @Incubating
    MQ4019("The database version cannot run a checked tree read"),

    /** The GraphQL schema does not match the model mapping (R-GQL-03). */
    @Incubating
    MQ4020("The GraphQL schema does not match the model mapping"),

    /** A repeated mapping predicate can lose rows during a multi-table delete (R-WRT-11, D-428). */
    @Incubating
    MQ4022("A multi-table delete can change the result of a mapping sub-query");

    private final String defaultMessage;

    MqCode(String defaultMessage) {
        this.defaultMessage = defaultMessage;
    }

    /** The wire form of the code, for example {@code MQ1101}. */
    public String code() {
        return name();
    }

    /** The message used when the raising site adds no detail. */
    public String defaultMessage() {
        return defaultMessage;
    }
}
