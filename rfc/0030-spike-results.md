# RFC 0030 acceptance spike results

Completed on 2026-12-11 on a local spike branch, not merged: the forms in `Keyset`, `KeysetFeature`,
`RowValueRenderer`, the Hibernate row-value renderer, the `KEYSET_FORM` reference switch, the keyset catalogues and
planted faults, and the keyset benchmark route named below are not in this repository. Outcome: RFC 0030 is not
adopted (D-274). Keyset paging keeps the OR-expansion (R-PAG-06).

| Gate | Verdict | Evidence |
| --- | --- | --- |
| Equivalence | PASS | 1,893 form reports against `EXPANSION`, 0 mismatches, every target and both Hibernate lines. |
| Planted faults | PASS | All seven keyset faults caught by the catalogue; opt-in PIT profile run on H2. |
| Hard claim | **FAIL** | `BOUNDED` on order 2, 50% `after` page, PostgreSQL 17: 1.01× (target ≥ 2×). |
| `BOUNDED` ≥ 2× on order 1 | PASS on PostgreSQL 14 only | PostgreSQL 14 225×; MySQL 8.0.31 0.99×, MySQL 8.4 1.00×, H2 0.98×. |
| `ROW_VALUE` ≥ 1.2× over `BOUNDED`, order 3 | FAIL everywhere | PostgreSQL 14 1.05×, 17 0.99×; MySQL 8.0.31 0.003×, 8.4 0.04×; H2 0.97×. |
| No regression (Welch 1.05) and allocation (+2%) | FAIL on most routes | Both gates passed on 0–15 of 25 routes per form and target (table below). |

The RFC states the hard claim decides adoption, so the spike's other results are recorded but do not change the
outcome.

## 1. Equivalence

Every form was run against `EXPANSION` over generated data on fixed seeds (`rfc/0030-spike-data/seeds.txt`):

- S size, 50 seeds, on H2 2.5.252, PostgreSQL 14–17 and MySQL 8.0.31 and 8.4; H2 2.2.224 on the same 50 seeds;
- M size, 3 seeds, on every target;
- Hibernate 6.6 and 7.4.

1,893 form reports, 0 mismatches; every stage exited 0. About 25 s per seed and target. The seven planted faults of
the keyset catalogue were each caught, and the opt-in `keyset-form-mutation` PIT profile ran on H2.

## 2. Plans

EXPLAIN on the 1M-row fixture, Hibernate 7.4, 50% `after` page (`rfc/0030-spike-data/plans/`):

- **PostgreSQL 14 and 17, order 1** (`created DESC nullsFirst(), id DESC`, no NULL branch after a non-NULL cursor):
  `EXPANSION` filters 500,051 rows (about 150 ms); `BOUNDED` reads 55 and `ROW_VALUE` 51 (about 0.1 ms), each by an
  index range.
- **PostgreSQL, orders 2a, 2b and 3:** no form gets a leading `Index Cond`. Under the default
  `keyset.null-keys=fail` (D-30, D-35) the predicate keeps `OR created IS NULL`, and PostgreSQL 17 does not drop it
  for a `NOT NULL` column, which is what the hard claim assumed.
- **MySQL 8.0.31 and 8.4:** `EXPANSION` already gets an index range on every order. `ROW_VALUE` regresses order 3
  (99,913 rows read against 51): the row value under the NULL branch becomes a post-filter.

## 3. Benchmarks

GitHub `benchmarks.yml`, `suite=keyset`, Hibernate 7.4.14, each form against `EXPANSION` in one job per target. Pages
on 1M rows, exports on a 100k-row fixture. Five forks per form; the gate is the upper one-sided 99.9% Welch bound on
fork means (≤ 1.05× `EXPANSION`), allocation ≤ 1.02× (D-273).

| Target | `BOUNDED` both gates | `BOUNDED` time ratio | `ROW_VALUE` both gates | `ROW_VALUE` time ratio |
| --- | ---: | --- | ---: | --- |
| PostgreSQL 14 | 12/25 | 0.0017–1.07 | 15/25 | 0.0021–1.01 |
| PostgreSQL 17 | 14/25 | 0.0023–1.01 | 12/25 | 0.0028–1.28 |
| MySQL 8.0.31 | 0/25 | 0.84–1.30 | 6/25 | 0.80–855 |
| MySQL 8.4 | 10/25 | 0.97–1.11 | 13/25 | 0.95–81 |
| H2 2.5.252 | 5/25 | 0.26–1.06 | 0/25 | 0.27–1.17 |

Speed claims (sample means, `rfc/0030-spike-data/claims.txt`):

| Target | `BOUNDED` vs `EXPANSION` (≥ 2×) | `ROW_VALUE` vs `BOUNDED`, `keyset_3_after50` (≥ 1.2×) |
| --- | --- | --- |
| PostgreSQL 14 | pass, 225.7× (`keyset_1_after50`) | fail, 1.05× |
| PostgreSQL 17 | **fail, 1.01× (`keyset_2a_after50`, the hard claim)** | fail, 0.99× |
| MySQL 8.0.31 | fail, 0.99× (`keyset_1_after50`) | fail, 0.003× |
| MySQL 8.4 | fail, 1.00× (`keyset_1_after50`) | fail, 0.04× |
| H2 | fail, 0.98× (`keyset_1_after50`) | fail, 0.97× |

What the numbers show:

- **The only real win is order 1 on PostgreSQL**, where the predicate has no NULL branch. On PostgreSQL 14 and 17
  both forms run deep pages 187–575× faster, exports about 4× faster; deep pages allocate 4–6% less.
- **Orders with a NULL branch gain nothing.** On orders 2a, 2b and 3 the forms cost 0–5% time and 2–6% allocation
  on PostgreSQL. Several time failures there average below 1.0× with wide bounds (five forks); more forks would
  narrow them but would not create a gain.
- **`ROW_VALUE` never earns its place.** It ties `BOUNDED` on PostgreSQL, is 5–10% slower on H2, allocates 1.6–2×
  more on two H2 export routes, and on MySQL order 3 is 3–855× slower.
- **MySQL and H2 gain nothing from `BOUNDED`.**

## 4. Decision

RFC 0030 is not adopted (D-274). No profile answers change; R-PAG-06, R-PAG-07 and D-82 stand. A narrower proposal,
the bounded form only when the predicate has no NULL branch, PostgreSQL only, without the row-value form or
`ProviderSupport#rowValues`, would need its own RFC with its own claim set before its own run.

## 5. Data

`rfc/0030-spike-data/`: per-target benchmark tables, the speed claims, the EXPLAIN plans and the seeds. See its
`README.md`.
