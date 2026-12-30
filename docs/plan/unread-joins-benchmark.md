# Unread entity joins: benchmark result (D-437)

`UnreadJoinBenchmark.call` reads a 50-row page with its separate total. It compares 0.21.0 with the 0.21.1 change
on in-memory H2 and JDK 21. "Old" is the 0.21.0 time and "change" is the mean paired difference with its 95% interval.
"Fixed" shares one definition; "per call" builds the definition in the timed method.

The limits were set before the run: 2% slower without a skippable join or with all joins read, 5% slower when some
are read or the only one is unread, and no slower with none of 14 read.

## Controls and Hibernate 6.6

Five paired rounds, old and new running at the same time on two cores each, with cores swapped every round. Each
run had 20 warm-up iterations of 2 s and 10 measured iterations of 2 s.

| Hibernate | `LEFT` joins read | Fixed: old | Fixed: change | Per call: old | Per call: change |
|---|---|---|---|---|---|
| 6.6 | no entity joins | 38.2 µs | +2.2% [-1, +5] | 45.4 µs | +2.3% [0, +4] |
| 6.6 | 14 `INNER` joins (never skipped) | 151.4 µs | -0.4% [-5, +5] | 579.8 µs | +0.1% [-5, +5] |
| 6.6 | 14 of 14 | 227.6 µs | -11.4% [-16, -7] | 725.3 µs | -3.0% [-5, -1] |
| 6.6 | 13 of 14 | 225.0 µs | +8.7% [+2, +16] | 717.0 µs | +5.1% [+1, +9] |
| 6.6 | 1 of 2 | 77.7 µs | +12.4% [+9, +16] | 200.9 µs | +14.8% [+12, +18] |
| 6.6 | 0 of 1 | 56.7 µs | +0.6% [-5, +6] | 165.0 µs | +1.2% [-2, +4] |
| 6.6 | 0 of 14 | 156.3 µs | -17.3% [-20, -14] | 584.0 µs | -7.6% [-12, -3] |
| 7.4 | no entity joins | 85.9 µs | +1.6% [-2, +5] | 95.2 µs | +3.2% [+2, +5] |
| 7.4 | 14 `INNER` joins (never skipped) | 828.0 µs | +0.8% [-1, +2] | 1475.1 µs | +0.2% [-1, +1] |

## Hibernate 7.4 with skippable joins

Four paired rounds with a short warm-up, so the intervals are wide. Use these only for the direction and rough size.

| `LEFT` joins read | Fixed: old | Fixed: change | Per call: old | Per call: change |
|---|---|---|---|---|
| 14 of 14 | 940.6 µs | -40.8% [-46, -35] | 1794.7 µs | -18.9% [-25, -12] |
| 13 of 14 | 951.4 µs | -39.1% [-43, -35] | 1767.0 µs | -19.8% [-24, -15] |
| 1 of 2 | 278.7 µs | -26.2% [-43, -4] | 670.5 µs | -7.4% [-17, +4] |
| 0 of 1 | 222.1 µs | -35.9% [-51, -17] | 623.4 µs | -18.6% [-23, -14] |
| 0 of 14 | 539.9 µs | -68.4% [-80, -49] | 1317.5 µs | -34.8% [-49, -17] |

## Outcome

The limits are missed on Hibernate 6.6 when some joins are read and some are not (10 to 37 µs per page), and by up to
about 1 percentage point without entity joins (1 to 3 µs). The user accepted this cost on 2026-12-31. In-memory H2
adds no network time, so the relative cost is close to its worst case.
