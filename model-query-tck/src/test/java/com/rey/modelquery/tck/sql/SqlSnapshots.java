package com.rey.modelquery.tck.sql;

import static org.assertj.core.api.Assertions.fail;

import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.tck.harness.TckDatabase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.hibernate.Version;

/**
 * SQL-snapshot harness (spec delivery/60 R-QA-03, R-QA-04). Runs some work against a {@code datasource-proxy}
 * wrapped {@link DataSource}, captures every statement it executed, and asserts they equal the committed file
 * {@code src/test/resources/sql/<vendor>/<name>.sql}.
 *
 * <p>Normalization: each statement has every run of whitespace (including line breaks) collapsed to one space and
 * is trimmed; the file holds one statement per line, in execution order, each line ended by {@code \n}. Nothing
 * else is rewritten. Prepared statements are captured with their {@code ?} placeholders, never bound values.
 *
 * <p>A mismatch or a missing snapshot fails the test with a diff. Run with {@code -Dsql.snapshots.update=true} to
 * rewrite the files under {@code src/test/resources}; the change then appears in the PR diff for review.
 *
 * <p>Hibernate 7 and later use {@code <vendor>/hibernate7/<name>.sql} when it exists, or the shared
 * {@code <vendor>/<name>.sql} otherwise. On an unpinned version, a mismatch also reports the recorded and running
 * versions. Only Hibernate {@value #HIBERNATE7_SNAPSHOT_VERSION} can update variants. Change the pin before
 * re-recording on another version. Record the shared snapshot on Hibernate 6 first, then record a variant if its
 * SQL differs.
 */
public final class SqlSnapshots {

    /** System property that switches on rewriting of snapshot files. */
    public static final String UPDATE_PROPERTY = "sql.snapshots.update";

    private static final String RESOURCE_DIR = "src/test/resources/sql";

    /** Subdirectory of a vendor's snapshots that holds the Hibernate 7 variant of a shared snapshot. */
    static final String HIBERNATE7_DIR = "hibernate7";

    static final String HIBERNATE7_SNAPSHOT_VERSION = "7.4.14.Final";

    private SqlSnapshots() {}

    /** The work whose SQL is captured; it receives a DataSource over the database under test. */
    @FunctionalInterface
    public interface SqlWork {
        void run(DataSource dataSource) throws Exception;
    }

    /**
     * Runs {@code work} and asserts its SQL equals the snapshot {@code name} for the database's vendor. Returns the
     * captured statements, normalized as the snapshot holds them, for a test that also inspects them.
     */
    public static List<String> assertMatches(TckDatabase db, String name, SqlWork work) {
        return assertMatches(db, name, capture(db, work));
    }

    /**
     * Asserts that {@code actual}, statements a test recorded itself and normalized with {@link #normalize}, equal
     * the snapshot {@code name} for the database's vendor, as {@link #assertMatches(TckDatabase, String, SqlWork)}
     * does. Returns {@code actual}.
     */
    public static List<String> assertMatches(TckDatabase db, String name, List<String> actual) {
        return assertMatches(snapshotFile(db, name), actual, Version.getVersionString(),
                Boolean.getBoolean(UPDATE_PROPERTY));
    }

    static List<String> assertMatches(Path shared, List<String> actual, String version, boolean update) {
        Path variant = hibernateMajor(version) >= 7 ? variant(shared) : null;
        Path file = readFrom(shared, variant);
        String rendered = String.join("\n", actual) + "\n";
        String versionMismatch = hibernate7VersionMismatch(version);
        try {
            if (update) {
                if (!versionMismatch.isEmpty()) {
                    fail("Cannot update SQL snapshots. %s Change the snapshot pin before re-recording.",
                            versionMismatch);
                }
                if (variant == null) {
                    Files.createDirectories(shared.getParent());
                    Files.writeString(shared, rendered, StandardCharsets.UTF_8);
                } else {
                    writeVariant(shared, variant, actual, rendered);
                }
                return actual;
            }
            if (!Files.exists(file)) {
                String advice = versionMismatch.isEmpty()
                        ? "Re-run with -D" + UPDATE_PROPERTY + "=true to create it, then review the diff."
                        : versionMismatch + " Re-record on the pinned version.";
                fail("Missing SQL snapshot %s. Captured:%n%s%n%s", file, rendered, advice);
            }
            List<String> expected = readLines(file);
            if (!expected.equals(actual)) {
                String advice = versionMismatch.isEmpty()
                        ? "Re-run with -D" + UPDATE_PROPERTY + "=true only if the change is intended."
                        : versionMismatch;
                fail("SQL differs from snapshot %s (- snapshot, + actual). %s%n%s", file, advice,
                        diff(expected, actual));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot access snapshot " + file, e);
        }
        return actual;
    }

    static String hibernate7VersionMismatch(String version) {
        return hibernateMajor(version) >= 7 && !HIBERNATE7_SNAPSHOT_VERSION.equals(version)
                ? "%s/ snapshots are recorded on Hibernate %s. Running Hibernate %s."
                        .formatted(HIBERNATE7_DIR, HIBERNATE7_SNAPSHOT_VERSION, version)
                : "";
    }

    /**
     * Runs {@code work} and returns every statement it executed, normalized as a snapshot holds them, without
     * comparing them to a file: for a test that counts or inspects statements too long to commit.
     */
    public static List<String> capture(TckDatabase db, SqlWork work) {
        List<String> captured = new ArrayList<>();
        DataSource proxy = ProxyDataSourceBuilder.create(new DriverManagerDataSource(db))
                .afterQuery((execInfo, queries) -> queries.forEach(q -> captured.add(normalize(q.getQuery()))))
                .build();
        try {
            work.run(proxy);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("SQL snapshot work failed", e);
        }
        return captured;
    }

    public static String normalize(String sql) {
        return sql.trim().replaceAll("\\s+", " ");
    }

    /**
     * The committed snapshot {@code name} for {@code vendor} on the running Hibernate line, resolved as
     * {@link #assertMatches(TckDatabase, String, List)} resolves it, for a test that captured its SQL without a
     * database (AC-INS-11). Read only: it never writes, whatever {@value #UPDATE_PROPERTY} says.
     */
    public static List<String> expected(DatabaseVendor vendor, String name) {
        Path shared = snapshotFile(vendor.name(), name);
        Path file = readFrom(shared, hibernateMajor(Version.getVersionString()) >= 7 ? variant(shared) : null);
        try {
            return readLines(file);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read snapshot " + file, e);
        }
    }

    private static Path snapshotFile(TckDatabase db, String name) {
        return snapshotFile(db.vendor().name(), name);
    }

    private static Path snapshotFile(String vendorName, String name) {
        String vendor = vendorName.toLowerCase(Locale.ROOT);
        return Path.of(System.getProperty("basedir", ".")).resolve(RESOURCE_DIR).resolve(vendor).resolve(name + ".sql");
    }

    /**
     * In update mode on Hibernate 7, writes {@code variant} when {@code actual} differs from the shared snapshot, and
     * deletes a stale {@code variant} when it does not; the shared snapshot is never rewritten.
     */
    private static void writeVariant(Path shared, Path variant, List<String> actual, String rendered)
            throws IOException {
        if (Files.exists(shared) && readLines(shared).equals(actual)) {
            Files.deleteIfExists(variant); // the shared snapshot still matches, so no variant is needed
            return;
        }
        Files.createDirectories(variant.getParent());
        Files.writeString(variant, rendered, StandardCharsets.UTF_8);
    }

    /** The file a snapshot is read from: {@code variant} when there is one on disk, else {@code shared}. */
    private static Path readFrom(Path shared, Path variant) {
        return variant != null && Files.exists(variant) ? variant : shared;
    }

    /** The {@code hibernate7/} variant of {@code shared}, which a Hibernate 7 run writes and reads back. */
    private static Path variant(Path shared) {
        return shared.resolveSibling(HIBERNATE7_DIR).resolve(shared.getFileName());
    }

    /** The running Hibernate's major version from its version string, or {@code 0} when it has no leading number. */
    private static int hibernateMajor(String version) {
        int end = 0;
        while (end < version.length() && Character.isDigit(version.charAt(end))) {
            end++;
        }
        return end == 0 ? 0 : Integer.parseInt(version.substring(0, end));
    }

    private static List<String> readLines(Path file) throws IOException {
        List<String> lines = new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
        while (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    /** Line diff by longest common subsequence: '-' only in the snapshot, '+' only in the actual SQL. */
    static String diff(List<String> expected, List<String> actual) {
        int n = expected.size();
        int m = actual.size();
        int[][] lcs = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                lcs[i][j] = expected.get(i).equals(actual.get(j))
                        ? lcs[i + 1][j + 1] + 1
                        : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        StringBuilder out = new StringBuilder();
        int i = 0;
        int j = 0;
        while (i < n || j < m) {
            if (i < n && j < m && expected.get(i).equals(actual.get(j))) {
                out.append("  ").append(expected.get(i)).append('\n');
                i++;
                j++;
            } else if (i < n && (j == m || lcs[i + 1][j] >= lcs[i][j + 1])) {
                out.append("- ").append(expected.get(i++)).append('\n');
            } else {
                out.append("+ ").append(actual.get(j++)).append('\n');
            }
        }
        return out.toString();
    }

    /** Minimal DataSource over {@link TckDatabase}; no pooling, each call opens a new connection. */
    private static final class DriverManagerDataSource implements DataSource {
        private final TckDatabase db;

        DriverManagerDataSource(TckDatabase db) {
            this.db = db;
        }

        @Override
        public java.sql.Connection getConnection() throws java.sql.SQLException {
            return db.getConnection();
        }

        @Override
        public java.sql.Connection getConnection(String username, String password) throws java.sql.SQLException {
            return db.getConnection();
        }

        @Override
        public java.io.PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(java.io.PrintWriter out) {}

        @Override
        public void setLoginTimeout(int seconds) {}

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public java.util.logging.Logger getParentLogger() {
            return java.util.logging.Logger.getGlobal();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws java.sql.SQLException {
            throw new java.sql.SQLException("Not a wrapper for " + iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }
    }
}
