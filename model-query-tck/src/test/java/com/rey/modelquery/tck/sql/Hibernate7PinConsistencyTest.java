package com.rey.modelquery.tck.sql;

import static com.rey.modelquery.tck.sql.SqlSnapshots.HIBERNATE7_SNAPSHOT_VERSION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Hibernate7PinConsistencyTest {

    private static final String QUOTED = "'[^'\\r\\n]*'|\"[^\"\\r\\n]*\"";
    private static final String LINE_VALUE = "(" + QUOTED + "|[^'\"\\r\\n][^\\r\\n]*?)(?:\\h+#[^\\r\\n]*)?\\h*$";
    private static final String MATRIX_VALUE = "(" + QUOTED + "|[^,'\"}\\r\\n]+)";
    private static final Pattern MAVEN_VERSION = Pattern.compile(
            "(?<![\\w-])-Dhibernate\\.version=(" + QUOTED + "|[^\\s'\"`;&|<>()]+)");
    private static final Pattern PERFORMANCE_FILE = Pattern.compile(
            "\\bperformance-([^\\s/'\"`]+)-[^\\s/'\"`-]+\\.json\\b");
    private static final Pattern WORKFLOW_COMMENTS = Pattern.compile("(?m)^\\h*#[^\\r\\n]*");
    private static final Pattern WORKFLOW_ENV = Pattern.compile("(?m)^\\h*HIBERNATE_VERSION:\\h*" + LINE_VALUE);
    private static final Pattern WORKFLOW_HIBERNATE_BLOCK = Pattern.compile(
            "(?m)^( *)hibernate:\\h*(?:#[^\\r\\n]*)?\\R((?:\\1 +\\S[^\\r\\n]*(?:\\R|\\z)|\\h*\\R)*)");
    private static final Pattern WORKFLOW_INPUT_DEFAULT = Pattern.compile("(?m)^\\h+default:\\h*" + LINE_VALUE);
    private static final Pattern WORKFLOW_MATRIX_ROW = Pattern.compile("(?m)^( +)-\\h+(.+(?:\\R\\1 +\\S[^\\r\\n]*)*)");
    private static final Pattern WORKFLOW_MATRIX_NAME = Pattern.compile("(?m)(?:^|[,{])\\h*name:\\h*" + MATRIX_VALUE);
    private static final Pattern WORKFLOW_MATRIX_VERSION = Pattern.compile(
            "(?m)(?:^|[,{])\\h*version:\\h*" + MATRIX_VALUE);
    private static final Pattern TESTED = Pattern.compile("(?m)^\\s*static final String TESTED = \"([^\"]+)\";");
    private static final List<String> WORKFLOWS_WITH_HIBERNATE7 = List.of("benchmarks.yml", "ci.yml", "nightly.yml");

    @Test
    void documented_and_tested_hibernate7_versions_match_the_snapshot_pin() throws IOException {
        Path root = repositoryRoot(System.getProperty("basedir"), System.getProperty("user.dir"));
        List<Path> workflows;
        try (var files = Files.list(root.resolve(".github/workflows"))) {
            workflows = files.filter(file -> file.getFileName().toString().endsWith(".yml")).sorted().toList();
        }

        var softly = new SoftAssertions();
        softly.assertThat(workflows).as("workflows with a Hibernate 7 pin")
                .extracting(path -> path.getFileName().toString()).containsAll(WORKFLOWS_WITH_HIBERNATE7);
        for (Path file : workflows) {
            boolean required = WORKFLOWS_WITH_HIBERNATE7.contains(file.getFileName().toString());
            assertPinnedVersions(softly, root.relativize(file).toString(), Files.readString(file), true, required);
        }
        assertPinnedVersions(softly, "CONTRIBUTING.md", Files.readString(root.resolve("CONTRIBUTING.md")), false, true);

        Path mutations = root.resolve("model-query-hibernate/src/main/java/com/rey/modelquery/hibernate/"
                + "Hibernate7Mutations.java");
        List<String> tested = TESTED.matcher(Files.readString(mutations)).results().map(match -> match.group(1))
                .toList();
        softly.assertThat(tested).as("%s TESTED", root.relativize(mutations))
                .containsExactly(HIBERNATE7_SNAPSHOT_VERSION);
        softly.assertAll();
    }

    @Test
    void unrelated_tool_version_cannot_satisfy_the_required_hibernate_pin() {
        String workflow = """
                env:
                  HIBERNATE_VERSION: 6.6.58.Final
                  TOOL_VERSION: %s
                """.formatted(HIBERNATE7_SNAPSHOT_VERSION);

        assertThatThrownBy(() -> assertSoftly(softly -> assertPinnedVersions(softly, "ci.yml", workflow, true, true)))
                .isInstanceOf(AssertionError.class).hasMessageContaining("Hibernate 7 versions in ci.yml");
    }

    @Test
    void a_qualified_hibernate_version_does_not_match_the_release_pin() {
        String qualified = HIBERNATE7_SNAPSHOT_VERSION + "-custom";
        String workflow = "env:\n  HIBERNATE_VERSION: " + qualified + "\n";

        assertThatThrownBy(() -> assertSoftly(softly -> assertPinnedVersions(softly, "ci.yml", workflow, true, true)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("Hibernate 7 versions in ci.yml", qualified);
        assertInvalidContributorPin("-Dhibernate.version=" + qualified, qualified);
        assertInvalidContributorPin("performance-" + qualified + "-reference.json", qualified);
    }

    private static void assertInvalidContributorPin(String value, String version) {
        assertThatThrownBy(() -> assertSoftly(softly -> assertPinnedVersions(softly, "CONTRIBUTING.md", value,
                false, true))).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("Hibernate 7 versions in CONTRIBUTING.md", version);
    }

    @Test
    void repository_root_is_found_from_maven_or_an_ide(@TempDir Path root) throws IOException {
        Files.createFile(root.resolve("pom.xml"));
        Files.createDirectory(root.resolve(".github"));
        Path module = Files.createDirectory(root.resolve("model-query-tck"));
        Files.createFile(module.resolve("pom.xml"));
        Path nested = Files.createDirectory(module.resolve("target"));

        assertThat(repositoryRoot(null, nested.toString())).isEqualTo(root);
        assertThat(repositoryRoot(module.toString(), nested.toString())).isEqualTo(root);
        assertThat(repositoryRoot(root.toString(), nested.toString())).isEqualTo(root);
    }

    @Test
    void missing_repository_root_names_the_starting_directory(@TempDir Path directory) {
        assertThatThrownBy(() -> repositoryRoot(directory.toString(), directory.toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContainingAll("repository root", directory.toString());
    }

    private static Path repositoryRoot(String basedir, String userDir) {
        Path start = Path.of(basedir == null ? userDir : basedir).toAbsolutePath().normalize();
        for (Path directory = start; directory != null; directory = directory.getParent()) {
            if (Files.isRegularFile(directory.resolve("pom.xml")) && Files.isDirectory(directory.resolve(".github"))) {
                return directory;
            }
        }
        throw new IllegalStateException("Cannot find the repository root (pom.xml and .github/) from " + start);
    }

    private static void assertPinnedVersions(SoftAssertions softly, String file, String text, boolean workflow,
            boolean required) {
        var versions = new ArrayList<String>();
        if (workflow) {
            text = WORKFLOW_COMMENTS.matcher(text).replaceAll("");
            versions.addAll(hibernate7Values(WORKFLOW_ENV, text));
            for (var block : WORKFLOW_HIBERNATE_BLOCK.matcher(text).results().toList()) {
                String hibernate = block.group(2);
                versions.addAll(hibernate7Values(WORKFLOW_INPUT_DEFAULT, hibernate));
                WORKFLOW_MATRIX_ROW.matcher(hibernate).results().map(row -> row.group(2))
                        .filter(row -> values(WORKFLOW_MATRIX_NAME, row).contains("7.x"))
                        .forEach(row -> versions.addAll(values(WORKFLOW_MATRIX_VERSION, row)));
            }
        } else {
            versions.addAll(hibernate7Values(PERFORMANCE_FILE, text));
        }
        versions.addAll(hibernate7Values(MAVEN_VERSION, text));
        var assertion = softly.assertThat(versions).as("Hibernate 7 versions in %s", file);
        if (required) {
            assertion.isNotEmpty();
        }
        assertion.allMatch(HIBERNATE7_SNAPSHOT_VERSION::equals, "equals " + HIBERNATE7_SNAPSHOT_VERSION);
    }

    private static List<String> hibernate7Values(Pattern field, String text) {
        return values(field, text).stream().filter(value -> value.startsWith("7.")).toList();
    }

    private static List<String> values(Pattern field, String text) {
        return field.matcher(text).results().map(match -> match.group(1).strip()).filter(value -> !value.isEmpty())
                .map(Hibernate7PinConsistencyTest::unquote).toList();
    }

    private static String unquote(String value) {
        char first = value.charAt(0);
        return first == '\'' || first == '"' ? value.substring(1, value.length() - 1) : value;
    }
}
