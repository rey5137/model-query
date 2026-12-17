package com.rey.modelquery.jpa.vendor;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.AggregateFeature;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.NullOrdering;
import com.rey.modelquery.core.OperatorFeature;
import com.rey.modelquery.jpa.MysqlStreamingMode;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.spi.ReturningShape;
import com.rey.modelquery.jpa.spi.SourceFeature;
import com.rey.modelquery.jpa.spi.VendorProfile;
import com.rey.modelquery.jpa.spi.WriteStatement;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Duration;
import java.util.Optional;

/**
 * The built-in profiles: a fixed table of the Tier-1 values in vendor/41 §2 and the conservative {@code OTHER}
 * values. A {@code ServiceLoader}-discovered profile for the same vendor takes precedence (R-VND-03).
 *
 * @implSpec R-PRF-11, R-PRF-08, R-PRF-03, R-PRF-07, R-VND-06, R-VND-11, R-VND-14, R-VND-17, R-VND-23
 */
enum BuiltInProfile implements VendorProfile {

    H2(DatabaseVendor.H2, 10_000, 100_000, NullOrdering.NULLS_FIRST) {
        @Override
        public boolean targetTableInSubquery() {
            return true;
        }

        @Override
        public int maxValuesRows() {
            return Integer.MAX_VALUE;
        }

        @Override
        public boolean conflictTargetHonoured() {
            return true;
        }

        @Override
        public boolean conflictWhereSeesEarlierAssignments() {
            return false;
        }

        @Override
        public boolean sequences() {
            return true;
        }

        @Override
        public Optional<ReturningShape> returning(WriteStatement kind) {
            return Optional.of(ReturningShape.DELTA_TABLE);
        }

        /** {@code FIRST_BY} needs {@code FILTER} and ordered arrays, which this database has (R-VND-29). */
        @Override
        public boolean aggregates(AggregateFeature feature) {
            return feature == AggregateFeature.FIRST_BY;
        }

        @Override
        public boolean sources(SourceFeature feature) {
            return tier1Source(feature);
        }

        @Override
        public boolean sources(SourceFeature feature, Optional<String> databaseVersion) {
            if (feature == SourceFeature.RECURSIVE_DERIVED_READ || feature == SourceFeature.CHECKED_TREE_READ) {
                return databaseVersion.map(BuiltInProfile::h2RecursiveDerivedRead).orElse(false);
            }
            return sources(feature);
        }

        /** H2 has {@code ILIKE} natively, and none of PostgreSQL's pattern operators (R-VND-23). */
        @Override
        public boolean operators(OperatorFeature feature) {
            return feature == OperatorFeature.ILIKE;
        }

        /** {@code <=>} on MySQL and {@code IS NOT DISTINCT FROM} on H2 are index lookups (R-VND-29). */
        @Override
        public boolean nativeNullSafeEquality() {
            return true;
        }
    },

    // The driver uses a cursor only with autocommit off, so streaming outside a transaction would buffer (R-PRF-03).
    POSTGRESQL(DatabaseVendor.POSTGRESQL, 10_000, 65_535, NullOrdering.NULLS_LAST) {
        @Override
        public Optional<KeyCatalog> keyCatalog() {
            return Optional.of(KeyCatalogs::postgres);
        }

        @Override
        public void checkStreamingPreconditions(EntityManager em) {
            if (!em.isJoinedToTransaction()) {
                throw new ModelQueryExecutionException(MqCode.MQ2101, "PostgreSQL streams with a cursor only inside "
                        + "a transaction, and none is active on this EntityManager; wrap the call in a transaction "
                        + "(read-only is enough) or use keyset export (R-PRF-03)");
            }
        }

        @Override
        public boolean targetTableInSubquery() {
            return true;
        }

        @Override
        public int maxValuesRows() {
            return Integer.MAX_VALUE;
        }

        @Override
        public boolean conflictTargetHonoured() {
            return true;
        }

        @Override
        public boolean conflictWhereSeesEarlierAssignments() {
            return false;
        }

        @Override
        public boolean sequences() {
            return true;
        }

        @Override
        public boolean conflictOnConstraint() {
            return true;
        }

        @Override
        public boolean conflictArbiterPredicate() {
            return true;
        }

        @Override
        public Optional<ReturningShape> returning(WriteStatement kind) {
            return Optional.of(ReturningShape.SUFFIX);
        }

        /** {@code FIRST_BY} needs {@code FILTER} and ordered arrays, which this database has (R-VND-29). */
        @Override
        public boolean aggregates(AggregateFeature feature) {
            return feature == AggregateFeature.FIRST_BY;
        }

        @Override
        public boolean sources(SourceFeature feature) {
            return recursiveSource(feature);
        }

        /** Every catalogue operator's SQL is PostgreSQL's own; a feature added later answers for itself (R-VND-23). */
        @Override
        public boolean operators(OperatorFeature feature) {
            return switch (feature) {
                case ILIKE, REGEX_MATCH, ARRAY_CONTAINMENT, JSONB_CONTAINMENT, FULL_TEXT -> true;
                default -> false;
            };
        }
    },

    /**
     * The default {@link MysqlStreamingMode#ROW_BY_ROW}: Connector/J streams only at {@code Integer.MIN_VALUE}. MySQL
     * refuses a write reading its own table in a sub-query (error 1093), so keeps the default
     * {@link #targetTableInSubquery()}, detects an insert's conflict on any unique key, so keeps the default
     * {@link #conflictTargetHonoured()}, and renders a conflict update's {@code where} as a {@code CASE} per
     * assignment, which reads the earlier assignments, so keeps the default
     * {@link #conflictWhereSeesEarlierAssignments()}.
     */
    MYSQL(DatabaseVendor.MYSQL, 10_000, 65_535, NullOrdering.NULLS_FIRST) {
        @Override
        public Optional<KeyCatalog> keyCatalog() {
            return Optional.of(KeyCatalogs::mysql);
        }

        @Override
        public int streamingFetchSize(int requested) {
            return Integer.MIN_VALUE;
        }

        @Override
        public int maxValuesRows() {
            return Integer.MAX_VALUE;
        }

        @Override
        public boolean sources(SourceFeature feature) {
            return recursiveSource(feature);
        }

        @Override
        public int maxRecursionDepth() {
            return MYSQL_RECURSION_DEPTH;
        }

        /** MySQL's {@code <=>} is an index lookup (R-VND-29). */
        @Override
        public boolean nativeNullSafeEquality() {
            return true;
        }
    },

    /** {@link MysqlStreamingMode#CURSOR_FETCH}: a positive fetch size, which needs {@code useCursorFetch=true}. */
    MYSQL_CURSOR_FETCH(DatabaseVendor.MYSQL, 10_000, 65_535, NullOrdering.NULLS_FIRST) {
        @Override
        public Optional<KeyCatalog> keyCatalog() {
            return Optional.of(KeyCatalogs::mysql);
        }

        @Override
        public int maxValuesRows() {
            return Integer.MAX_VALUE;
        }

        @Override
        public boolean sources(SourceFeature feature) {
            return recursiveSource(feature);
        }

        @Override
        public int maxRecursionDepth() {
            return MYSQL_RECURSION_DEPTH;
        }

        /** MySQL's {@code <=>} is an index lookup (R-VND-29). */
        @Override
        public boolean nativeNullSafeEquality() {
            return true;
        }
    },

    OTHER(DatabaseVendor.OTHER, 1_000, 2_000, NullOrdering.UNKNOWN);

    @Override
    @Incubating
    public boolean statementKeyChecks() {
        return this != OTHER;
    }

    /** The portable query timeout hint, in milliseconds (R-PRF-05). */
    static final String TIMEOUT_HINT = "jakarta.persistence.query.timeout";

    /** MySQL's {@code cte_max_recursion_depth} default, the depth above which its recursive CTE fails (R-VND-22). */
    static final int MYSQL_RECURSION_DEPTH = 1_000;

    /**
     * Whether {@code feature} is one of the six source features H2, PostgreSQL and MySQL all have (vendor/41 §2,
     * R-VND-21). A constant added later is not one this profile knows, so it answers {@code false} for it.
     */
    private static boolean tier1Source(SourceFeature feature) {
        return switch (feature) {
            case CTE, RECURSIVE, WINDOW, UNION, INTERSECT, EXCEPT -> true;
            default -> false;
        };
    }

    /**
     * PostgreSQL and MySQL also support recursive composite keys and recursive reads through another source (D-269).
     */
    private static boolean recursiveSource(SourceFeature feature) {
        return feature == SourceFeature.RECURSIVE_COMPOSITE_KEY
                || feature == SourceFeature.RECURSIVE_DERIVED_READ || feature == SourceFeature.CHECKED_TREE_READ
                || tier1Source(feature);
    }

    private static boolean h2RecursiveDerivedRead(String version) {
        String[] parts = version.split("\\.");
        if (parts.length < 2) {
            return false;
        }
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = Integer.parseInt(parts[1]);
            return major > 2 || (major == 2 && minor >= 3);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private final DatabaseVendor vendor;
    private final int maxInListSize;
    private final int maxBindParameters;
    private final NullOrdering defaultAscendingNullOrdering;

    BuiltInProfile(DatabaseVendor vendor, int maxInListSize, int maxBindParameters, NullOrdering nullOrdering) {
        this.vendor = vendor;
        this.maxInListSize = maxInListSize;
        this.maxBindParameters = maxBindParameters;
        this.defaultAscendingNullOrdering = nullOrdering;
    }

    /**
     * The built-in profile of {@code vendor}, or empty for a vendor without one. {@code mode} only picks between the
     * two MySQL profiles, fixed here once and never per query (R-PRF-07).
     */
    static Optional<VendorProfile> of(DatabaseVendor vendor, MysqlStreamingMode mode) {
        if (vendor == DatabaseVendor.MYSQL && mode == MysqlStreamingMode.CURSOR_FETCH) {
            return Optional.of(MYSQL_CURSOR_FETCH);
        }
        for (BuiltInProfile profile : values()) {
            if (profile.vendor == vendor) {
                return Optional.of(profile);
            }
        }
        return Optional.empty();
    }

    @Override
    public DatabaseVendor vendor() {
        return vendor;
    }

    @Override
    public int maxInListSize() {
        return maxInListSize;
    }

    @Override
    public int maxBindParameters() {
        return maxBindParameters;
    }

    @Override
    public void applyTimeout(Query query, Duration timeout) {
        // Whole seconds, rounded up (R-PRF-05): Hibernate rounds the millisecond hint to the nearest second, which
        // turns a sub-second timeout into none. An Integer, because Hibernate rejects a Long value for the hint.
        // From the seconds, not toMillis(): that is zero below a millisecond and overflows for a huge duration.
        long seconds = Math.min(Integer.MAX_VALUE / 1000 - 1, timeout.toSeconds())
                + (timeout.toNanosPart() > 0 ? 1 : 0);
        query.setHint(TIMEOUT_HINT, (int) seconds * 1000);
    }

    @Override
    public NullOrdering defaultAscendingNullOrdering() {
        return defaultAscendingNullOrdering;
    }
}
