# RFC 0033 acceptance spike results

Part A, window functions. The probe in
`model-query-tck/src/test/java/com/rey/modelquery/tck/src/WindowFunctionSpikeTest.java` uses generated model
queries over the same 5,000 orders as `WindowFeed`. The separate `WindowSpikeSource` and `WindowSpikeFeed`
keep the original window snapshots unchanged. The reference query runs through JDBC against the same database.

[Raw observations](0033-spike-data/) are grouped by Hibernate and database version. Each TSV records the item,
field, Java result type, integer term, fallback, status and SQL. Item 1 repeats the captured statement per field.
Item 2 records the separate JDBC statement. Item 3 records the repeated query.

## Verdicts

1. **Pass.** Every returned value matched the hand-written SQL. Hibernate inlined the positive integer terms
   and both literal fallbacks on every target. A term fallback rendered as the current row's column. The nullable
   `referrer_id` cases retained nulls inside the partition and used the current row's ID beyond its ends.
2. **Pass on PostgreSQL 14–17.** Hibernate emitted `lag(total,4,-7)`. A separate JDBC execution of
   `lag(total, 4, ?)` bound `"-7"` with `Types.OTHER` so PostgreSQL could infer the parameter type from
   `total`. The first row returned decimal −7 without a cast. The bound case is a JDBC observation.
3. **Pass.** Two executions gave identical rows on every target. The SQL ordered `ntile(7)` and
   `nth_value(id,2)` by status then ID, with a whole-partition ROWS frame only on the latter. The peer functions
   ordered by status alone. Both produced multiple distinct values shared by tied rows.

## Matrix

Both lines used the same probe. The versions are Hibernate 6.6.58.Final and 7.4.14.Final. Each cell reports
gap, Java type group, integer term and literal fallback. Group A is defined below.

| Database | Hibernate 6.6 | Hibernate 7.4 |
|---|---|---|
| H2 2.2.224 | none / A / inline / inline | none / A / inline / inline |
| H2 2.5.252 | none / A / inline / inline | none / A / inline / inline |
| PostgreSQL 14.25 | none / A / inline / inline | none / A / inline / inline |
| PostgreSQL 15.20 | none / A / inline / inline | none / A / inline / inline |
| PostgreSQL 16.16 | none / A / inline / inline | none / A / inline / inline |
| PostgreSQL 17.12 | none / A / inline / inline | none / A / inline / inline |
| MySQL 8.0.31 | none / A / inline / inline | none / A / inline / inline |
| MySQL 8.4.13 | none / A / inline / inline | none / A / inline / inline |

### Java result types (group A)

| Window | Java type | Integer | Fallback |
|---|---|---|---|
| NTILE | Long | 7 | — |
| PERCENT_RANK, CUME_DIST | Double | — | — |
| NTH_VALUE of ID | Long | 2 | — |
| LAG, LEAD of ID | Long | 4, 3 | — |
| LAG, LEAD of referrer ID | Long | 2 | ID column |
| LAG of total | BigDecimal | 4 | −7 |
| LEAD of status | String | 1 | 'end' |

## RFC changes

- **Converter refusal split (static at compile time, auto-applied at rendering)** (RFC lines 127 and 178–181).
  The processor reports MQ3032 for visible mappings and the literal wither rejects them at construction.
  A factory can auto-apply a converter to an otherwise ordinary String. When rendering the window, check
  `OperandBinder.typesBy` before asking `OperandBinder.converts` about the resolved argument. The auto-applied
  String converter test raised MQ1508 on both lines.
- **Proposed term fallback restriction** (RFC lines 131–133 and 175–181). Refuse a converter on either operand,
  even if both use the same converter. Require matching enumerated and temporal mappings. Report MQ3032 for
  visible conflicts and throw `IllegalArgumentException` from `withFallback(SelectField)`. At rendering, ask
  `OperandBinder.converts` only for expressions supported by `typesBy` and raise MQ1508 for an auto-applied
  converter on either side. Check the effective path after conversion overrides. MIN and MAX retain their
  operand mapping, while COUNT, SUM and AVG have independent result types.
- **NTILE needs a registered descriptor** (RFC rendering section). Calling `windowFunction("ntile", ...)`
  directly on 6.6 failed before SQL generation with a missing function descriptor on all three default targets.
  The existing Hibernate function contributor now registers a private `mq_ntile` name that renders `ntile`
  with a Long result. Both lines passed with this registration. The other three new functions use typed Criteria
  methods. No vendor capability or fallback is required for the tested versions.

## Refusal regression checks

Both Hibernate lines raised MQ1508 for the auto-applied String converter with a literal fallback and with
a field fallback on H2 2.5.252, PostgreSQL 17.12 and MySQL 8.4.13. The six repeated observations matched
the saved TSVs byte for byte. The remaining matrix cells retain the original acceptance results.

## Not run

No requested vendor or Hibernate line was skipped. The database probes exercised BigDecimal and String literals.
The other accepted literal types were checked by compile-testing. Part B, benchmarking and the differential
catalogue were outside this spike.
