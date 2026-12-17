package com.rey.modelquery.tck.vnd;

import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckVendor;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * The vendor fact a recursive source over a composite node key needs (spec vendor/41 §2, vendor/40 R-VND-21,
 * api/17 AC-SRC-21): H2's dialect rejects the multi-column {@code cycle} clause Hibernate renders for a key of more
 * than one column, so {@code VendorProfile#sources(SourceFeature.RECURSIVE_COMPOSITE_KEY)} answers {@code false}
 * there and the query is {@code MQ4015} before any statement, while PostgreSQL and MySQL render it and read the
 * tree. It lives here rather than in {@code tck.src} because AC-QA-02 confines knowing the vendor to the harness and
 * {@code tck.vnd} (R-QA-03), as {@code VendorLocks} does for locks.
 */
public final class VendorSources {

    private VendorSources() {}

    /** Whether this database refuses a composite node key: H2 alone among the Tier-1 vendors (RFC 0014 §7). */
    public static boolean refusesCompositeNodeKey(TckDatabase db) {
        return db.vendor() == TckVendor.H2;
    }

    /** Whether this database is H2. */
    public static boolean isH2(TckDatabase db) {
        return db.vendor() == TckVendor.H2;
    }

    /** Whether H2 has the recursive derived-read defect (D-269). */
    public static boolean refusesRecursiveDerivedRead(TckDatabase db) throws SQLException {
        return refusesCheckedTreeRead(db);
    }

    /** Checked trees and recursive derived reads share the H2 2.3 floor (D-303). */
    public static boolean refusesCheckedTreeRead(TckDatabase db) {
        if (db.vendor() != TckVendor.H2) {
            return false;
        }
        try (Connection connection = db.getConnection()) {
            var metadata = connection.getMetaData();
            int major = metadata.getDatabaseMajorVersion();
            return major < 2 || (major == 2 && metadata.getDatabaseMinorVersion() < 3);
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot determine the H2 version", failure);
        }
    }
}
