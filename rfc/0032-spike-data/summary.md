# RFC 0032 Benchmark Summaries (Hibernate 7.4.14.Final, per-fork means)

## PostgreSQL 17 (local)

| Route | Ref ms | Candidate ms | Speedup | Time limit | Welch excess ms (99.9%) | B/op ratio | Result |
|---|---:|---:|---:|---:|---:|---:|---|
| full_d_planWithLines | 738.341 | 2378.63 | 0.31041 | 1 | -22314, 25594 | 1.5723 | info |
| full_k_totals | 447.586 | 1342.14 | 0.33349 | 0.76923 | -9998.4, 11994 | 6.0836 | miss |
| page_count_d_planWithLines | 65.9329 | 54.9512 | 1.1998 | 1 | -2042.4, 2020.4 | 1.4641 | info |
| page_d_planWithLines | 1.86091 | 3.92437 | 0.47419 | 1.1 | -1.8348, 5.5896 | 1.5154 | miss |
| page_k_totals | 1.4313 | 2.94955 | 0.48526 | 1.05 | -21.975, 24.868 | 3.0334 | miss |
| page_mid_d_planWithLines | 24.4104 | 906.336 | 0.026933 | 1 | -32337, 34101 | 1.5042 | info |
| page_p_promotions | 1.7372 | — | — | — | — | — | info |

## MySQL 8.4 (local)

| Route | Ref ms | Candidate ms | Speedup | Time limit | Welch excess ms (99.9%) | B/op ratio | Result |
|---|---:|---:|---:|---:|---:|---:|---|
| full_k_totals | 536.722 | 858.895 | 0.6249 | 0.76923 | -10740, 11633 | 6.2905 | miss |
| page_k_totals | 2.09329 | 3.07284 | 0.68122 | 1.05 | -16.376, 18.126 | 3.291 | miss |
| page_p_promotions | 4.3362 | — | — | — | — | — | info |

## H2 2.5.252 (local, pages only)

| Route | Ref ms | Candidate ms | Speedup | Time limit | Welch excess ms (99.9%) | B/op ratio | Result |
|---|---:|---:|---:|---:|---:|---:|---|
| page_k_totals | 0.05901 | 0.219949 | 0.26829 | 1.05 | -0.45714, 0.77312 | 3.312 | miss |
| page_p_promotions | 0.14972 | — | — | — | — | — | info |
