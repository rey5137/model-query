Time claim for `full_d_planWithLines`: 1× speedup over reference at 99.9% confidence.
Allocation may be at most 2% more than the reference per operation.

| Route | Metric | Reference | Optimised | Optimised / reference | Welch bounds on gain (ms/op) | Result |
|---|---|---:|---:|---:|---:|---|
| full_a_jdbcParentAndLines | time (ms/op) | 603.979 | 601.215 | 0.995424× | — | info only |
| full_a_jdbcParentAndLines | allocation (B/op) | 4.67284e+08 | 4.67284e+08 | 1.000000× | — | pass |
| full_b_parentOnlyNoPlan | time (ms/op) | 180.752 | 177.852 | 0.983953× | — | info only |
| full_b_parentOnlyNoPlan | allocation (B/op) | 1.62217e+08 | 1.62216e+08 | 0.999997× | — | pass |
| full_c_parentPlanNoChild | time (ms/op) | 185.91 | 177.661 | 0.955626× | — | info only |
| full_c_parentPlanNoChild | allocation (B/op) | 1.62218e+08 | 1.62217e+08 | 0.999995× | — | pass |
| full_d_planWithLines | time (ms/op) | 934.891 | 782.989 | 0.837519× | [108.93, 194.874] | pass |
| full_d_planWithLines | allocation (B/op) | 6.43274e+08 | 6.43236e+08 | 0.999942× | — | pass |
| full_e_handComposedFlat | time (ms/op) | 1111.08 | 1112.15 | 1.000961× | — | info only |
| full_e_handComposedFlat | allocation (B/op) | 7.25202e+08 | 7.27298e+08 | 1.002891× | — | pass |
| full_f_jdbcLibraryShape | time (ms/op) | 842.591 | 800.476 | 0.950017× | — | info only |
| full_f_jdbcLibraryShape | allocation (B/op) | 4.71888e+08 | 4.71888e+08 | 0.999999× | — | pass |
| page_a_jdbcParentAndLines | time (ms/op) | 1.44349 | 1.39649 | 0.967436× | — | info only |
| page_a_jdbcParentAndLines | allocation (B/op) | 529911 | 529922 | 1.000022× | — | pass |
| page_b_parentOnlyNoPlan | time (ms/op) | 1.11021 | 1.06037 | 0.955109× | — | info only |
| page_b_parentOnlyNoPlan | allocation (B/op) | 356361 | 359444 | 1.008650× | — | pass |
| page_d_planWithLines | time (ms/op) | 2.08218 | 1.97119 | 0.946696× | — | info only |
| page_d_planWithLines | allocation (B/op) | 1.06647e+06 | 1.0662e+06 | 0.999743× | — | pass |
| page_e_handComposedFlat | time (ms/op) | 2.11368 | 2.08126 | 0.984663× | — | info only |
| page_e_handComposedFlat | allocation (B/op) | 1.18081e+06 | 1.17817e+06 | 0.997761× | — | pass |
| page_f_jdbcLibraryShape | time (ms/op) | 1.52917 | 1.50471 | 0.984007× | — | info only |
| page_f_jdbcLibraryShape | allocation (B/op) | 535771 | 535783 | 1.000022× | — | pass |
