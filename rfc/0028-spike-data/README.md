# RFC 0028 spike data

This local-only spike covers Hibernate 6.6.58.Final and 7.4.11.Final, each against H2 2.2.224,
PostgreSQL 14/17 (`postgres:14-alpine`, `postgres:17-alpine`), and MySQL 8.0.31/8.4
(`mysql:8.0.31`, `mysql:8.4`). MariaDB is optional and was not run. See
[the results](../0028-spike-results.md) for verdicts, the H2 reproduction, and the join inventory.

- `matrix.tsv`: 48 correctness cases per lane; all 480 compare the window path with the baseline.
- `hibernate-<line>-<vendor>.tsv`: correctness results, exact diagnostics, and full baseline/window SQL.
  Six H2 shape (i) cases are parity passes with an explicitly recorded baseline defect.
- `*-reads.tsv`: shape (i) `list()` and transactional `stream()` results/SQL. The generic `client` and
  `window` columns mean list and stream here. `OBSERVED` records evidence; assertions check the expected
  baseline defect on H2 and four groups on PostgreSQL 17.
- `*-benchmark.tsv`: full-size load, 90 measured timings, nine medians, six latency gate decisions,
  allocation, outside-transaction compatibility, and PostgreSQL/MySQL cancellation per lane.
- `benchmark-summary.tsv`: the 30 size/lane comparisons, ratios, verdicts, and observed spill deltas.
- `allocation-summary.tsv`: all three measured allocations per lane and timeout duration/verdict.
- `part-c-statements.tsv`: 669 count/group SQL candidates pinned by path, line, and SHA-256.
- `part-c-call-sites.tsv`: 265 TCK Java count call-site candidates pinned by path, line, and expression.
- `*-part-c.tsv`: baseline SQL pinning probes (already-pruned LEFT, retained INNER, observed LEFT).

Benchmark times are milliseconds. Allocations and PostgreSQL temporary data are bytes;
MySQL temporary data is a disk-table count. `-1` means not applicable. Each latency path has two warmups
followed by ten timed runs; median is the mean of sorted samples five and six. Spill deltas span those
same ten runs, excluding warmups. PostgreSQL statistics are asynchronous: these are observed deltas
following an idle statistics flush interval, not a synchronous per-statement accounting guarantee.
Raw times, medians, loads, and spill counters are labelled `INFO_ONLY`; each ratio has a separate
PASS/FAIL gate. Every failed gate fails its JUnit probe and therefore the Maven invocation.

One set-based 1M-row table is loaded per lane and reused for all three sizes and all three paths.
Nothing is reduced below 1M groups. Allocation uses a keys-only grouped Tuple query through
`ProviderSupport.resultStream`, consumed inside a transaction without model mapping. ThreadMXBean
counts allocations on that consuming thread; JDBC/provider allocations on it are included. PostgreSQL
uses a positive fetch size, MySQL uses row-by-row streaming, and the transaction is active throughout.
Run zero warms up; measured runs 1–3 each must allocate strictly less than 5,000,000 bytes.
The engine's Part B fallback is not changed. A separate outside-transaction stream must still work.

Run from the repository root with JDK 21, cached Maven artifacts, Docker, and the five cached images.
The wrapper forces offline Maven, caps the process at 40 minutes, and prints its actual exit code.
The benchmark invocations currently exit 1 because acceptance gates fail; evidence checks exit 0.

```sh
python3 spike-rfc0028/run.py 6.6 'Rfc0028*,ChainedReadTest,PartCInventoryTest' --log target/rfc0028-logs/matrix-6.6.log
python3 spike-rfc0028/run.py 7.4 'Rfc0028*,ChainedReadTest,PartCInventoryTest' --log target/rfc0028-logs/matrix-7.4.log
python3 spike-rfc0028/run.py 6.6 BenchmarkEvidenceTest,PartCInventoryTest --log target/rfc0028-logs/evidence-6.6.log
python3 spike-rfc0028/run.py 7.4 BenchmarkEvidenceTest,PartCInventoryTest --log target/rfc0028-logs/evidence-7.4.log
```

The wrapper expands to `./mvnw -o -q verify -pl spike-rfc0028 -am -Dtest=<selector>
-Dsurefire.failIfNoSpecifiedTests=false`; the 7.4 invocation adds
`-Dhibernate.version=7.4.11.Final -Djakarta-persistence.version=3.2.0`.
To rerun only a lane use, for example, `Rfc0028HibernatePostgreSql14Test` or
`Rfc0028BenchmarkPostgreSql14Test`. Correctness probes restore the system property and stub flags;
all probes close their factory, streams, and owned containers. No SQL golden file is modified.
