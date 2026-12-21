# RFC 0040 spike results

## Part A

Run 2026-12-21 on one idle developer machine (JDK 21), on the `startup` route as designed in the RFC: JMH
`SingleShotTime`, one invocation per fresh fork, 20 forks per point, the generated fixture at N = 10, 100 and 500 root
definitions over the same 20 entities. Raw per-fork pairs and summaries are in `0040-spike-data/startup/<line>-<db>/`.
All times are medians over forks, in milliseconds. `P` is the first-pass premium per definition, median over forks of
`(T - W) / N`; it includes Hibernate query compilation, JIT, class loading, connection and database caches, not
model-query alone.

### Claim 1 (hard): linear, `s2 <= 1.5 x s1` on Hibernate 7.4

| Database | T(10) | T(100) | T(500) | s1 | s2 | s2 / s1 | 95% interval | T(500)/T(100) | Verdict |
|---|---:|---:|---:|---:|---:|---:|---|---:|---|
| H2 | 185.4 | 383.0 | 906.6 | 2.20 | 1.31 | 0.60 | [0.45, 0.84] | 2.37 | **pass** |
| PostgreSQL 17 | 217.4 | 491.1 | 1563.2 | 3.04 | 2.68 | 0.88 | [0.71, 1.04] | 3.18 | **pass** |

Neither interval contains 1.5, so no rerun was needed. The incremental first-pass cost per definition falls as `N`
grows: nothing in the first use of a definition grows with the number of definitions already in use.

### Claim 2 (soft): `P(N) <= 2 ms` on Hibernate 7.4

| Database | P(10) | P(100) | P(500) | W(10) | W(100) | W(500) | Executor construction (10 / 100 / 500) | Verdict |
|---|---:|---:|---:|---:|---:|---:|---|---|
| H2 | 16.99 | 2.76 | 1.49 | 15.0 | 95.2 | 187.5 | 38.4 / 43.4 / 47.1 | **miss at N = 10, 100** |
| PostgreSQL 17 | 18.77 | 2.86 | 1.38 | 31.6 | 218.8 | 775.5 | 42.3 / 44.7 / 46.9 | **miss at N = 10, 100** |

The misses are a fixed cost spread over few definitions: `T - W` at N = 10 is about 170-185 ms, of which about 40 ms
is executor construction, and it grows by only about 1.3-1.5 ms per further definition. Generated classes initialised
inside the timed window (class-initialisation logging, separate untimed runs): 14 / 104 / 504 top-level `Q` classes,
19 / 145 / 705 including nested ones. None is initialised during setup, and neither the executor nor the vendor
profile resolution is.

**Where the first pass goes** (JFR, separate runs, Hibernate 7.4, 5 forks per point, 1 ms sampling of the benchmark
thread, T and W windows exported apart; `0040-spike-data/startup/jfr-7.4/frames.txt`). Samples are bucketed by the
first non-JDK frame from the top of the stack, so class loading is charged to the code that triggered it.

| Point | T samples | Leading leaf frames in T | Leading buckets in T | W samples |
|---|---:|---|---|---:|
| H2, N = 10 | 180 | `FileInputStream.open0` 51%, `Inflater.inflateBytesBytes` 13% | model-query jpa 26%, core 16%, Hibernate query 13% | 17 |
| H2, N = 100 | 406 | `FileInputStream.open0` 40% | generated `Q` 17%, Hibernate 26% | 86 |
| H2, N = 500 | 972 | `FileInputStream.open0` 44% | generated `Q` 29%, Hibernate 22% | 87 |
| PostgreSQL, N = 10 | 248 | `Net.poll` 29%, `FileInputStream.open0` 27% | JDBC driver 30%, model-query jpa 18% | 89 |
| PostgreSQL, N = 500 | 4015 | `Net.poll` 77%, `FileInputStream.open0` 9% | JDBC driver 79%, generated `Q` 7% | 1683 |

The first-pass premium is mostly class loading: at small `N` the library's and Hibernate's own classes, at large `N`
the generated `Q` classes (one class-file open per class, since the benchmark loads from the build's class
directories; a packaged application reads them from jars, shown by the `Inflater` frames, so the absolute figure
there differs). On PostgreSQL both passes are dominated by waiting on the server (`Net.poll`), and the first pass
waits longer per statement (first parse and plan on the server). Model-query's own non-loading work in W is a few
percent of samples. No point is discarded.

### Hibernate 6.6 (no claim)

| Database | T(10) | T(100) | T(500) | s2 / s1 [95%] | P(10) | P(100) | P(500) |
|---|---:|---:|---:|---|---:|---:|---:|
| H2 | 182.9 | 518.6 | 829.6 | 0.21 [0.13, 0.44] | 17.03 | 4.07 | 1.34 |
| PostgreSQL 17 | 180.3 | 936.8 | 2547.9 | 0.48 [0.19, 0.98] | 15.06 | 5.68 | 2.52 |

6.6 on PostgreSQL is the noisiest series (median absolute deviation of T(500) about 820 ms).

### Not run

The informational second-factory and recreated-definition modes were smoke-tested only; the Spring Boot context with
`N` repositories was not built (it needs its own fixture). Neither carries a claim.

### Part A reproduction

```bash
s=model-query-tck/src/test/java/com/rey/modelquery/tck/benchmarks/startup
o=rfc/0040-spike-data/startup
bash "$s/run-startup.sh" "$o/7.4-h2" 7.4 h2 10,100,500 20      # likewise 7.4 pg, 6.6 h2, 6.6 pg
python3 -B "$s/summarize_startup.py" "$o/7.4-h2" > "$o/7.4-h2/summary.json"
bash "$s/run-startup.sh" model-query-tck/target/startup-profile 7.4 h2 10,100,500 5 jfr   # and pg
python3 -B "$s/summarize_startup.py" model-query-tck/target/startup-profile jfr > "$o/jfr-7.4/frames.txt"
```

## Part B

**Claim 3 missed three of four limits in all three runs.**
In the matched three-fork runs the two-column overhead against
identical JSON fell from 109.81 to 14.86 ns per row. The ten-column overhead fell from 253.16 to 121.11 ns.
Both still exceeded their budgets in that run. The functional spike worked on both Jackson lines.

### Registration and generated metadata

The new artifact depends on core with optional Jackson 2 and 3 databind dependencies. The H2 test wrote
a fetched root with a join and children on 2.22.3 and 3.1.8. Jackson 3 also needs to recognize
`UnrolledBeanSerializer` for small beans. The initial isolated classpath probes each emitted `{"id":1}`
for an ID-only selection with just that line's core and databind plus the common annotations.

R-JSN-02 and D-353 need more metadata than “the model class, its typed `@Selected` reader”. The processor
now identifies the actual selection member and emits lazy method references to the resolved nested indexes.
This handles custom prefixes, suffixes, binding packages, cycles and parameterized child declarations.
It avoids guessing generated class names or treating unrelated `SelectSet` fields as selection metadata.
The reader is supplied together with its member name. The earlier reader-only builder method is superseded.
The compatibility text's “two `@Incubating` `FieldIndex` methods” should say five.

The public additions to `FieldIndex<M>` and `FieldIndex.Builder<M>` are as follows.

```java
Class<M> model()
Optional<String> selectedMember()
Optional<SelectSet<M>> selectedIn(M instance)
Optional<FieldIndex<?>> nestedIndex(String name)
Optional<CorrelatedChildField<M, ?>> correlatedChild(String name)

Builder<M> selected(String member, Function<M, SelectSet<M>> reader)
Builder<M> nestedIndex(String name, Supplier<FieldIndex<?>> supplier)
final Builder<M> correlatedChild(CorrelatedChildField<M, ?>... children)
```

The two incubating modules in `com.rey.modelquery.jackson` and `com.rey.modelquery.jackson3` expose the same
registration API. Register complete generated indexes. No explicit registration of each nested model is needed.

```java
static ModelQueryJacksonModule.Builder builder()
<M> Builder model(FieldIndex<M> index)
ModelQueryJacksonModule build()
```

A parameterized child now resolves via its supplied index without casting a reflective type argument to
`Class`. The existing child wither still passes a list of the raw model class. The regression fixture uses
a raw-list setter with a `List<GenericItem<String>>` field. A strictly parameterized setter or record
constructor failed compilation in the generated wither before Jackson ran. That processor limitation remains.

### Access across modules

Qualify “no existing signature, rule, SQL or mapping changes” with the access required for a selection read.
Records use an instance lambda so a static overload cannot make the reference ambiguous. Classes use an
accessible getter when available. A valid class can have a private `@Selected` field and only a setter.
The generated reader then resolves and caches a `VarHandle` on its first read. Building `fields()` never
performs that lookup.

In a Java 21 probe the model module exported its package to a separate module containing `@BindQueryModel`.
With the package closed, column lookup and the public getter both succeeded. The setter-only read threw
`IllegalStateException` naming the model and member, caused by `IllegalAccessException` in
`MethodHandles.privateLookupIn`. Opening the package to the binding module made the read succeed.
Use a getter or a qualified `opens` for this case. A same-module generated reader needs no such opening.
A security policy denying private lookup likewise fails at read time with a `SecurityException` cause.
Jackson's own reflection requirements are separate.

### Supported boundary

- Object-shaped beans use Jackson's own writers. Original logical property names resolve acronym getters
  before wire naming. Derived getters keep their Jackson behavior. Ambiguous or unresolved model members fail.
- Refuse `@JsonUnwrapped` and array-shaped beans. Flattening loses path boundaries and omitting array
  entries changes their positions.
- Refuse mapped `@JsonAnyGetter`, property-based `@JsonIdentityInfo` and mapped `@JsonTypeId` at serializer
  construction. Each diagnostic identifies the model and property. These access paths bypass ordinary writers.
- On a join, a compatible runtime subclass inherits the declared selection. A subclass introducing extra
  Jackson properties, including through an intermediate superclass, fails during serialization before reads.
  An unmarked child element keeps plain Jackson behavior even if its class also occurs on a join.
- Pass through `@JsonValue` and custom whole-bean serializers. They own their output and can disclose
  unselected values. This module provides no access-control guarantee.

### Claim 3

The first implementation scanned `SelectSet` for each field and looked up the scope for every writer.
The revised serializer drops the selection writer for registered roots, precomputes field positions and
visits only set bits in writer order. For up to 64 scalar writers it matches ordered selections positionally
and looks up reordered fields by key. Wider beans use successive mask words. A flat root reads its selection
once with no provider access. The general path enters one scope per row and carries nested edges in provider
attributes restored in `finally`. Joined paths still check ancestor restrictions. The shared
`jackson.internal.Selections` plan has no Jackson type in its signatures and caches no row or load state.

JMH 1.37, OpenJDK 21.0.8, one thread, fixed 512 MiB heap. All writers used Jackson 2.22.3, JDK 8 datatype
module 2.21.4, no Afterburner and `writeValueAsBytes`. The same-model writer ignored only `selected`.
The equal-output mix-in also ignored eight columns for the sparse page. Setup required identical bytes
against the equal-output writer, equality with the same-model writer only at full width, correct page
shape and counts for every accessor. Each included accessor ran 50 times, each omitted accessor zero
times and the module read the selection once per row. Counters were disabled for timing.

[First](0040-spike-data/claim3/claim3.json) and [revised](0040-spike-data/claim3/claim3-revised.json)
each used three forks with five one-second warmups and five one-second measurements per fork.
[Full](0040-spike-data/claim3/claim3-full.json) repeated the revised writer with five forks and ten
one-second iterations per phase. Times are mean microseconds per 50-row page. Ratios divide the module
by each baseline using unrounded scores. The limit remains 1.30× per comparison.

| Run | Columns | Module | Same models | Ratio | Same JSON | Ratio |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| First | 2 | 7.418 | 9.208 | 0.806× pass | 1.927 | 3.849× miss |
| First | 10 | 21.864 | 9.346 | 2.339× miss | 9.206 | 2.375× miss |
| Revised | 2 | 2.676 | 9.273 | 0.289× pass | 1.933 | 1.384× miss |
| Revised | 10 | 15.287 | 9.195 | 1.663× miss | 9.231 | 1.656× miss |
| Full | 2 | 3.045 | 10.906 | 0.279× pass | 1.945 | 1.565× miss |
| Full | 10 | 14.338 | 9.984 | 1.436× miss | 9.461 | 1.516× miss |

Added time in ns per row is 20 times the difference in page times. Each budget is 30% of that baseline's
time per row. Negative values mean the writer saved time by skipping output.

| Run | Columns | Added vs models | Budget | Added vs same JSON | Budget |
| --- | ---: | ---: | ---: | ---: | ---: |
| First | 2 | -35.82 | 55.25 | +109.81 | 11.56 |
| First | 10 | +250.36 | 56.08 | +253.16 | 55.24 |
| Revised | 2 | -131.94 | 55.64 | +14.86 | 11.60 |
| Revised | 10 | +121.84 | 55.17 | +121.11 | 55.39 |
| Full | 2 | -157.22 | 65.43 | +21.99 | 11.67 |
| Full | 10 | +87.10 | 59.90 | +97.55 | 56.76 |

In the full run the sparse writer saved 157.22 ns per row against the same models. Against identical
JSON the full run exceeded the sparse budget by 10.32 ns per row and the ten-column budget by 40.79 ns.
These comparisons measure the combined changes. They do not isolate individual optimizations or measure
join traversal. The unchanged claim is a soft acceptance criterion.

### Reproduction

Run the six correctness and architecture test classes separately from JMH.

```sh
./mvnw -q verify -o -pl model-query-tck -am -Dsurefire.failIfNoSpecifiedTests=false \
  -Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0 \
  -Dtest=FieldIndexTest,FieldIndexModelTest,SelectedModelTest,CorrelatedChildTest,SelectionJsonTest,LayeringTest
```

For the full benchmark use the following command. Omit the last line and preceding continuation for three forks.

```sh
./mvnw -q verify -o -pl model-query-tck -am -Pbenchmarks -Dtest=SelectionRunner \
  -Dsurefire.failIfNoSpecifiedTests=false -Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0 \
  -Dclaim3.forks=5 -Dclaim3.warmup=10 -Dclaim3.measure=10
```
