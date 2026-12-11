# RFC 0030 spike data

Raw results behind `rfc/0030-spike-results.md`.

- `hibernate-7.4.14.Final-<target>-benchmark.tsv`: one row per form and route against `EXPANSION`. Columns: `form`,
  `route`, `time_ratio` (mean of fork means, form / `EXPANSION`), `welch_upper` (upper one-sided 99.9% Welch bound
  of that ratio over five fork means), `time` (pass when `welch_upper` ≤ 1.05), `alloc_ratio`
  (`gc.alloc.rate.norm`, form / `EXPANSION`), `alloc` (pass when ≤ 1.02).
- `claims.txt`: the speed claims, scored on sample means, per target.
- `plans/<target>-<order>-<form>.txt`: EXPLAIN output for the 50% `after` page on the 1M-row fixture, Hibernate 7.4.
- `seeds.txt`: the fixed seeds of the equivalence matrix.

Routes are `keyset_<order>_<page>`. Orders:

| Order | Sort | Leading key |
| --- | --- | --- |
| 1 | `created DESC nullsFirst(), id DESC` | `created`, explicit precedence: no NULL branch |
| 2a | `created DESC, id DESC` | `created`, `NOT NULL` column, default precedence |
| 2b | `created_nullable DESC, id DESC` | nullable column, default precedence |
| 3 | `status ASC, created DESC, id DESC` | mixed directions, heavy ties |
| 4 | `due ASC nullsLast(), id ASC` | 10% NULL |

Pages: `after1`, `after50`, `after99` (cursor at that depth), `before50`, and `export` (a full keyset walk). Pages run
on 1,000,000 rows and exports on 100,000. Indexes match each order's directions.
