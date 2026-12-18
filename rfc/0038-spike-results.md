# RFC 0038 GraphQL adapter acceptance spike

## Verdicts

- All six configurations produced identical selection results and SQL projections. Across 180 executions,
  156 matched GraphQL responses from the JPQL reference, including 12 naive baselines. The other 24 rejected
  unsupported selections before SQL. The fetch plan selected only requested columns and engine keys.
- With 50 orders and three lines each, both list and keyset reads took two statements. A separate GraphQL
  resolver per parent took 101 with a fresh persistence context for each measurement.
- Root `__typename` adds no column. A customer selected only for `__typename` needs its presence key.
  A to-one join and a child list fit in the same plan.
- Support repeated aliases by merging child selections. Treat missing model fields as startup configuration
  errors. Reject per-parent pagination arguments at request time until a plan can enforce them for every parent.
- All 36 traversals matched the 1,000 ordered IDs exactly. Each page took one statement. Selecting totalCount
  added one. Relay needs its own opposite-direction flag policy, especially after a boundary is deleted.
- Encoding every edge of a 1,000-row page cost 73.5–104.7 microseconds and about 577 KB in these runs.
  Expose opt-in row cursors from the executor so hidden order keys remain available.
- Prefer typed inputs. Comma splitting in the string binding changed a one-row equality into 999 matches.
  Both bindings returned only ID 1 with count 1 for both client OR orders. Each of the three combined
  predicates excluded a distinct counterexample. The OPEN list matched three of 1,000 tenant rows.
- Startup checks caught eight of 13 incompatible field occurrences in each run. Five nullable column
  occurrences escaped detection. The test checks all 19 outcomes and messages, including those five misses.
  Identifying the optional LEFT join required record metadata.
- Spring for GraphQL ran the same selection helper on both Hibernate lines without Spring imports in the adapter.

## Matrix

The spike uses graphql-java 26.2, also the version required by Spring for GraphQL 2.1.1.

| Hibernate | H2 2.5.252 | PostgreSQL 17 | MySQL 8.4 |
| --- | --- | --- | --- |
| 6.6 | [H2][h6] | [PostgreSQL][p6] | [MySQL][m6] |
| 7.4 | [H2][h7] | [PostgreSQL][p7] | [MySQL][m7] |

[h6]: 0038-spike-data/6.6-h2.tsv
[p6]: 0038-spike-data/6.6-postgresql.tsv
[m6]: 0038-spike-data/6.6-mysql.tsv
[h7]: 0038-spike-data/7.4-h2.tsv
[p7]: 0038-spike-data/7.4-postgresql.tsv
[m7]: 0038-spike-data/7.4-mysql.tsv

| Hibernate | H2 Relay and cost | PostgreSQL Relay | MySQL Relay |
| --- | --- | --- | --- |
| 6.6 | [H2][rh6] | [PostgreSQL][rp6] | [MySQL][rm6] |
| 7.4 | [H2][rh7] | [PostgreSQL][rp7] | [MySQL][rm7] |

[rh6]: 0038-spike-data/6.6-h2-relay.tsv
[rp6]: 0038-spike-data/6.6-postgresql-relay.tsv
[rm6]: 0038-spike-data/6.6-mysql-relay.tsv
[rh7]: 0038-spike-data/7.4-h2-relay.tsv
[rp7]: 0038-spike-data/7.4-postgresql-relay.tsv
[rm7]: 0038-spike-data/7.4-mysql-relay.tsv

| Hibernate | Startup checks (database independent) | Spring on H2 |
| --- | --- | --- |
| 6.6 | [19 fields](0038-spike-data/6.6-schema.tsv) | Passed |
| 7.4 | [19 fields](0038-spike-data/7.4-schema.tsv) | Passed |

## Step 1 — Selection and fetch plans

Each probe runs through GraphQL.execute against a hand-written schema. The reference resolves the same document
over models loaded by JPQL. A statement inspector counts only the measured execution. The TSV lists distinct
SELECT clauses, so a repeated projection appears once even when issued 50 times. Each list and page run uses
a fresh entity manager, isolated from the JPQL reference and all other measurements. Each application query
restricts both tenant and ID range. A row from another tenant sorts ahead of all allowed orders.

The adapter reads immediate fields by schema name, flattens customer selections to dotted names, and resolves
them through the generated fields() index. It combines the line selections before resolving the child index.
The root fetcher applies withFetch once. Default property fetching reads the loaded records, including the
Optional customer. This fixture has one model child and one value collection.

| Probe | Observed in both modes |
| --- | --- |
| q1, q5, q7 | Only status and the root key. Aliases share a column and root `__typename` adds none. |
| q7-join | Status plus root and customer keys. The customer key preserves object presence for `__typename`. |
| q2 | Customer name plus root and customer keys in one statement. |
| q3, q4 | Root keys followed by SKU, parent key and line key in one child round. |
| q6 | Fragment and inline fragment combine status, joined name and line SKU in two statements. |
| q8 | Changing the variable switches between status alone and the child round. |
| q9 | Missing from FieldIndex [absent]. The runtime guard fires before SQL. |
| q10 | Both child aliases share one round selecting line ID, SKU and parent key. |
| q11 | The adapter refuses lines(first:2). A limit across a batch cannot guarantee two rows per parent. |
| values | One round for root keys and one for parent keys and tags. |

The naive q4 resolver issues one root query and 50 JPQL line queries. Loading Item entities also fetches
their eager purchase associations in 50 additional statements. The earlier 51-statement result reused
purchases loaded by the reference. Both paths return the same 150 lines.
The selection probes use the first keyset page only. They do not measure traversal.

## Step 2 — Relay and filter arguments

### Traversal and errors

Each configuration ran the connection helper directly against a JPQL reference in both directions. Sizes 1,
20 and 100 used 1,000, 50 and 10 statements respectively in each direction. All 12,720 pages across the matrix
agreed with absolute page positions on the unchanged dataset. For an initial last page, the helper reads in
descending order, reverses the content and issues ascending cursors. Subsequent pages use before.

GraphQL probes returned IDs 4 and 5 after edge 3 and IDs 1 and 2 before it. Start and end matched the edge
cursors. After the last edge, both flags were false and cursors null. The first three rows cost one statement,
or two with totalCount (1,000). Wrong order gave MQ2209 and a malformed cursor MQ2208, both in extensions.code
before SQL. The spike requires exactly one of first and last and sizes 1 through 1,000. Both, neither, negative,
zero and over-cap requests returned BAD_INPUT. This is a restricted API. Relay permits zero and discourages
combining first and last.

R-PAG-21 treats a supplied boundary as evidence of a previous page for nonempty after results. After edge 1,
hasPreviousPage was true even though no edge preceded the boundary. Before edge 1,000 the symmetric flag was
also true. Deleting edge 1 still yielded IDs 2 and 3 with previous true, although no earlier row remained.
The Relay connection algorithm tests for edges strictly before after or strictly after before. The unconditional
true mapping fails those cases. Use the permitted conservative false when the opposite direction cannot be
determined efficiently. Keep the engine's extra-row result in the direction requested. Deleted cursors here
retain keyset position semantics, whereas Relay's edge lookup skips applying an absent cursor.

### Cursor hook and cost

EdgeCodec uses the package-private Keyset fingerprint and public KeysetCursorCodec with the selected Long ID.
It covers only the fixture's single Long key. For arbitrary ordering, encode the retained rows with
Keyset.encode before mapping via the proposed executor hook below. This avoids selecting
hidden sort columns into the GraphQL model and preserves the existing cursor format.

H2 runs measured encoding and storing strings only, with 20 warmups and the median of 50 samples per case.
Allocation uses the current thread's counter. JVM warmup makes these timings indicative only.

| Hibernate | Rows | Ends ns | Each edge ns per page | Ends bytes | Each edge bytes per page |
| --- | ---: | ---: | ---: | ---: | ---: |
| 6.6 | 20 | 458 | 1,750 | 1,128 | 11,136 |
| 6.6 | 100 | 458 | 10,999 | 1,128 | 55,616 |
| 6.6 | 1,000 | 292 | 73,521 | 1,152 | 576,968 |
| 7.4 | 20 | 459 | 7,062 | 1,128 | 11,136 |
| 7.4 | 100 | 917 | 34,188 | 1,128 | 55,616 |
| 7.4 | 1,000 | 375 | 104,708 | 1,152 | 576,968 |

### Filters

Each binding ran 27 GraphQL inputs per configuration. Both use the same FieldIndex.only allow-list. Binding x
flattens each conjunction to bracketed strings for unchanged RequestFilters.bind. Binding y uses coerced values.
Both compose two OR branches inside the application tenant predicate. ID 0 alone returned zero rows and count 0.
Both OR orders, (0, 1) and (1, 0), returned only ID 1 and count 1. The second order exposes an ungrouped
OR that would otherwise let tenant 2's ID 0 through. The tenant field itself was excluded.

- Only ID 1 satisfied OPEN, total at least 10 and customer name matching ann. Removing the status check
  admitted closed ID 2. Removing the price check admitted ID 3 with total 1. Removing the name check
  admitted ID 4 with customer bob. Each two-predicate control returned exactly two IDs and count 2.
  The list [OPEN] matched IDs 1, 3 and 4 with count 3. Both bindings checked IDs and counts.
- Integer, Long, Boolean, UUID, LocalDate, converted String, enum lists and decimal literal
  9007199254740993.123456 survived. This tests GraphQL literals only.
  A JSON client that rounds a number before transmission can still lose precision.
- OffsetDateTime formatting omitted zero seconds. The spike's Instant.parse converter rejected the shortened
  string with MQ1320. Direct conversion to Instant preserved the +07:00 offset's intended instant.
- For both equality and list membership, x split the literal "a,b" and matched IDs 2 through 1,000.
  Binding y matched only ID 1. Empty lists gave MQ1319 in x and zero matches in y. Both refused null operands.
- Unknown names, invalid enum literals, invalid integers and malformed UUIDs failed GraphQL validation before
  binding, without MQ codes. The excluded tenant gave MQ1318 in x and BAD_INPUT in y. The resolver copies
  model-query error codes to extensions.code. Adapter argument errors use BAD_INPUT. No new MQ codes are needed.

## Step 3 — Startup checks and Spring

SchemaTest walks the mapped objects in the original SDL and a modified copy. Each Hibernate line produced
six accepted fields, eight diagnostics and five undetected nullability mismatches across 19 field occurrences.
The repeated Customer.name and Line.sku probes count once in each document. The test asserts the outcome
and exact diagnostic for every occurrence, including all five known misses.

| SDL mismatch | Occurrences | Startup result and message |
| --- | ---: | --- |
| Missing root or child field | 2 | Caught. Missing from FieldIndex |
| Int over Long ID | 2 | Caught. Int over Long, expected ID |
| String over enum | 1 | Caught. String over Status, expected Status |
| Required status, name or sku | 5 | Missed. No column nullability in FieldIndex |
| Required customer over LEFT join | 1 | Caught. Non-null object over optional join |
| List over status | 1 | Caught. List over scalar |
| Connection over lines | 1 | Caught. Child requires a list, found LineConnection |

The index supplies field names, Java types and child categories. The fixture maps Long identifiers to ID and
enums by simple name. Applications need explicit mappings for custom scalars. The join check uses the dotted
customer path and OrderView's Optional component. It cannot detect every LEFT join. A general nullability
check needs mapping metadata or an application declaration. The checker does not infer a guarantee from
the absence of Optional.

SpringTest registers the orders DataFetcher through RuntimeWiringConfigurer and executes a request with
DefaultExecutionGraphQlService. The application restricts tenant to 1 and ID to at most 1. The response
contains only order 1, Buyer 1 and three line SKUs, with zero errors. The test uses the original SDL and
leaves the diagnostic walk separate so the deliberately missing field does not prevent execution.

## Proposed public signatures

Keep Spring in application wiring. The graphql-java adapter needs a mapping per SDL object, including child
mappings and scalar conventions. These signatures describe the proposed surface of GraphQlModel<E, K, M>.

```java
static <E, K, M> GraphQlModel<E, K, M> of(String objectName, FieldIndex<M> fields);
GraphQlModel<E, K, M> child(String field, GraphQlModel<?, ?, ?> child);
GraphQlModel<E, K, M> scalar(Class<?> javaType, String graphQlType);
List<String> check(GraphQLSchema schema);
ModelQuery<E, K, M> select(DataFetchingEnvironment env, ModelQuery<E, K, M> application);
UnaryOperator<Filters<M>> bindWhere(Map<String, Object> input, FieldIndex<M> allowed);
Connection<M> connection(DataFetchingEnvironment env, ModelQueryExecutor<E> executor,
                         ModelQuery<E, K, M> application, int maximumSize);
```

Pass a restricted index to bindWhere. Apply the returned predicate as a grouped conjunction with the
application predicate before building the query. Keep the entire client OR inside that group. The connection
resolver reads the node selection and requests a count only when totalCount is selected.

The shipped implementation needs an executor hook to capture every retained row's cursor. Proposed additions
to ModelQueryExecutor<E> and KeysetSlice<M> follow in that order.

```java
<M> KeysetSlice<M> pageWithCursors(ModelQuery<E, ?, M> query, KeysetSpec spec);
List<String> cursors();
```

Return one cursor per content element in presentation order, excluding the lookahead row. Ordinary page calls
can keep their endpoint-only cost and return an empty cursor list. EdgeCodec cannot supply this general API.
