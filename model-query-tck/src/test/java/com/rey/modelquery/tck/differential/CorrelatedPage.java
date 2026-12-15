package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.tck.differential.CorrelatedChildCatalogue.MAX_PER_PARENT;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.tck.differential.CorrelatedChildCatalogue.Shape;
import com.rey.modelquery.tck.differential.DifferentialObservation.PageStatement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Separate the parent, child and grandchild reads, even when they share a table. */
final class CorrelatedPage {
    private final DifferentialObservation observation;
    private final Shape shape;
    private final boolean reference;
    private final int stores;
    private final int parents;
    private final int children;
    private final List<Boolean> paths = new ArrayList<>();

    CorrelatedPage(DifferentialObservation observation, Shape shape, boolean reference, int stores) {
        this.observation = observation;
        this.shape = shape;
        this.reference = reference;
        this.stores = stores;
        int size = switch (shape) {
            case JOIN, KEYSET, OFFSET, PRIMARY_FIRST, INLINE, EXPORT -> 7;
            case BY_KEYS -> 2;
            case ROUNDS -> 18;
            default -> 19;
        };
        parents = switch (shape) {
            case KEYSET, OFFSET, PRIMARY_FIRST -> size + 1;
            default -> size;
        };
        children = switch (shape) {
            case RANGE -> size * 2 * (stores - 1);
            // Each of two stores has nine sales, hence 9 * 8 / 2 earlier-sale pairs.
            case SELF -> 2 * 36;
            case BOUND -> size * MAX_PER_PARENT + 1;
            case ONE, INNER_NULL, LEFT_NULL, MODEL_INNER_NULL, MODEL_LEFT_NULL, FILTER -> size;
            default -> size * 2;
        };
    }

    void begin() {
        int nested = shape == Shape.SHARED || shape == Shape.GRANDCHILD ? 4 * 9 : 0;
        int parentReads = shape == Shape.PRIMARY_FIRST ? parents * 2 : parents;
        observation.bounds(Math.max(parents, Math.max(children, nested)), 0);
        observation.capturePage(parentReads + children + nested);
    }

    List<Boolean> paths() { return List.copyOf(paths); }

    void end(List<CorrelatedSale> rows) {
        // The fixture swaps adjacent ids for the model key and leaves the null-store sale unchanged.
        var keys = new HashSet<Long>();
        for (var row : rows) {
            long key = row.alternate();
            keys.add(key == stores * 9L + 1 ? key : key % 2 == 0 ? key - 1 : key + 1);
        }
        check(keys);
    }

    void check(Set<Long> expected) {
        var reads = observation.finishPage();
        if (reads.isEmpty() && shape == Shape.EXPORT && expected == null) return;
        assertThat(reads).as(shape.name()).isNotEmpty();
        int content = shape == Shape.PRIMARY_FIRST && reads.size() > 1
                && DifferentialObservation.childSqlOutsideSubqueries(reads.get(1).sql())
                        .contains(" from diff_sale ") ? 1 : 0;
        for (int i = 0; i <= content; i++) assertThat(reads.get(i).rows()).isLessThanOrEqualTo(parents);
        var parent = reads.get(content);
        var child = new ArrayList<PageStatement>();
        var nested = new ArrayList<PageStatement>();
        for (var read : reads.subList(content + 1, reads.size())) {
            if ((shape == Shape.SHARED || shape == Shape.GRANDCHILD)
                    && read.sql().startsWith("select ") && read.sql().contains(" from diff_sale ")
                    && !read.sql().contains(".starts,")) nested.add(read);
            else child.add(read);
        }
        if (parent.rows() > 0) {
            String table = shape == Shape.JOIN ? "diff_store" : "diff_sale";
            checkRounds(child, table, expected, children);
        }
        if (shape == Shape.SHARED || shape == Shape.GRANDCHILD) {
            checkRounds(nested, "diff_promotion", Set.of(1L, 2L, 3L, 4L), 36);
        }
        paths.add(reference);
    }

    private void checkRounds(List<PageStatement> reads, String table, Set<Long> expected, int bound) {
        assertThat(reads).as(shape.name()).isNotEmpty();
        var keys = new HashSet<Long>();
        int widest = 0;
        for (var read : reads) {
            String sql = read.sql();
            String outer = DifferentialObservation.childSqlOutsideSubqueries(sql);
            var root = Pattern.compile("(?:,\\s*| cross join )" + table + " (\\w+)").matcher(outer);
            if (reference) {
                assertThat(outer).doesNotMatch("(?s).* from .*?(?:,\\s*| cross join )diff_\\w+ .*");
                var parent = Pattern.compile("exists\\s*\\(select 1 from " + table
                        + " (\\w+) .*?\\b\\1\\.id\\s*=\\s*(\\?)\\s*\\)").matcher(sql);
                assertThat(parent.find()).as(sql).isTrue();
                keys.add(key(read, parent.start(2)));
                assertThat(read.rows()).isLessThanOrEqualTo(switch (shape) {
                    case RANGE -> 2 * (stores - 1);
                    case SELF -> 8;
                    case BOUND -> MAX_PER_PARENT + 1;
                    default -> table.equals("diff_promotion") ? 9 : 2;
                });
            } else {
                assertThat(root.find()).as(sql).isTrue();
                var list = Pattern.compile("\\b" + root.group(1) + "\\.id in \\(([?, ]+)\\)").matcher(outer);
                assertThat(list.find()).as(sql).isTrue();
                var roundKeys = new HashSet<Long>();
                int width = 0;
                for (int i = list.start(1); i < list.end(1); i++) {
                    if (sql.charAt(i) == '?') {
                        roundKeys.add(key(read, i));
                        width++;
                    }
                }
                keys.addAll(roundKeys);
                if (shape == Shape.BOUND) {
                    assertThat(read.rows()).as("BOUND round")
                            .isLessThanOrEqualTo(roundKeys.size() * MAX_PER_PARENT + 1);
                }
                widest = Math.max(widest, roundKeys.size());
                if (shape == Shape.ROUNDS) {
                    assertThat(read.binds()).hasSize(width + 1);
                    assertThat(width).isLessThanOrEqualTo(Integer.highestOneBit(CorrelatedChildCatalogue.BINDS - 1));
                }
            }
        }
        assertThat(reads.stream().mapToInt(PageStatement::rows).sum()).as(shape.name()).isLessThanOrEqualTo(bound);
        if (expected != null) assertThat(keys).as(shape.name()).isEqualTo(expected);
        if (!reference && shape == Shape.ROUNDS) {
            assertThat(widest).isEqualTo(Integer.highestOneBit(CorrelatedChildCatalogue.BINDS - 1));
        }
    }

    private static long key(PageStatement read, int position) {
        int index = 1 + (int) read.sql().substring(0, position).chars().filter(c -> c == '?').count();
        return ((Number) read.binds().get(index)).longValue();
    }
}
