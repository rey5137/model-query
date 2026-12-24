package com.rey.modelquery.tck.arch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import org.example.FaultFixture;
import org.junit.jupiter.api.Test;

/**
 * INV-7 layering (delivery/61 R-REL-03). Each rule passes on the real code and fails on a deliberately bad fixture
 * tree ({@code com.rey.modelquery.tck.arch.fixture}, compiled in test scope only), so a rule that silently stops
 * matching anything turns this test red.
 */
class LayeringTest {

    private static final String REAL_ROOT = "com.rey.modelquery";
    private static final String FIXTURE_ROOT = "com.rey.modelquery.tck.arch.fixture";

    private static final JavaClasses REAL = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(REAL_ROOT);

    private static final JavaClasses BAD = new ClassFileImporter().importPackages(FIXTURE_ROOT);
    private static final JavaClasses AUDIT = importAuditClasses();
    private static final JavaClasses PRODUCTION = importProductionClasses();

    // The real code fails on an empty match; the fixture may leave some sub-rules empty, so its tests assert the
    // intended violation by message instead.
    private static final LayeringRules REAL_RULES = new LayeringRules(REAL_ROOT, false);
    private static final LayeringRules BAD_RULES = new LayeringRules(FIXTURE_ROOT, true);

    private static final String F = FIXTURE_ROOT + ".";
    private static final String HARNESS = "com.rey.modelquery.tck.harness.";

    /** The rule passes on real code and fails on the fixture, naming each expected bad class and forbidden target. */
    private static void proves(Function<LayeringRules, ArchRule> rule, String... expectedInMessage) {
        assertThatCode(() -> rule.apply(REAL_RULES).check(REAL)).doesNotThrowAnyException();
        assertThatCode(() -> rule.apply(BAD_RULES).check(BAD))
                .isInstanceOf(AssertionError.class)
                .hasMessageContainingAll(expectedInMessage);
    }

    @Test
    void realCodeIsImported() {
        // Guards against vacuous passes: every module's classes must be on the TCK classpath.
        org.assertj.core.api.Assertions.assertThat(REAL.stream().map(c -> c.getPackageName()))
                .anyMatch(p -> p.startsWith(REAL_ROOT + ".annotations"))
                .anyMatch(p -> p.startsWith(REAL_ROOT + ".core"))
                .anyMatch(p -> p.startsWith(REAL_ROOT + ".test"))
                .anyMatch(p -> p.startsWith(REAL_ROOT + ".jpa"))
                .anyMatch(p -> p.startsWith(REAL_ROOT + ".hibernate"))
                .anyMatch(p -> p.startsWith(REAL_ROOT + ".graphql"))
                .anyMatch(p -> p.equals(REAL_ROOT + ".jackson"))
                .anyMatch(p -> p.equals(REAL_ROOT + ".jackson3"))
                .anyMatch(p -> p.startsWith(REAL_ROOT + ".portability"))
                .anyMatch(p -> p.startsWith(REAL_ROOT + ".processor"))
                .anyMatch(p -> p.startsWith(REAL_ROOT + ".spring.data"))
                .anyMatch(p -> p.startsWith(REAL_ROOT + ".spring.boot"));
    }

    @Test
    void ac_rel_02_coreImportsOnlyJakartaPersistenceAndJdk() {
        proves(
                LayeringRules::coreImportsOnlyJakartaPersistenceAndJdk,
                F + "core.BadCoreHibernate",
                "org.hibernate.Session",
                F + "core.BadCoreThirdPartyJavax",
                "javax.inject.fixturestub.Stub");
    }

    @Test
    void ac_rel_02_jpaDoesNotImportHibernate() {
        proves(LayeringRules::jpaDoesNotImportHibernate, F + "jpa.BadJpaHibernate", "org.hibernate.SessionFactory");
    }

    @Test
    void ac_rel_02_onlySpringModulesImportSpring() {
        proves(
                LayeringRules::onlySpringModulesImportSpring,
                F + "hibernate.BadSpringImport",
                "org.springframework.fixturestub.Stub");
    }

    @Test
    void ac_rel_02_onlyValidChangesImportsJakartaValidation() {
        proves(
                LayeringRules::onlyValidChangesImportsJakartaValidation,
                F + "hibernate.BadValidationImport",
                F + "jpa.BadJpaValidationImport",
                "jakarta.validation.fixturestub.Stub");
        assertThatCode(() -> BAD_RULES.onlyValidChangesImportsJakartaValidation().check(BAD))
                .hasMessageNotContaining(F + "jpa.ValidChangesValidator");
    }

    @Test
    void ac_proc_01_annotationsDependOnlyOnTheJdk() {
        proves(
                LayeringRules::annotationsDependOnlyOnJdk,
                F + "annotations.BadAnnotations",
                F + "core.GoodCore",
                F + "annotations.BadAnnotationsThirdParty",
                "javax.inject.fixturestub.Stub");
    }

    @Test
    void ac_rel_02_processorDependsOnlyOnAnnotationsAndJavaPoet() {
        proves(
                LayeringRules::processorDependsOnlyOnAnnotationsAndJavaPoet,
                F + "processor.BadProcessorModuleEdge",
                F + "jpa.GoodJpa",
                F + "processor.BadProcessorThirdPartyJavax",
                "javax.inject.fixturestub.Stub");
    }

    @Test
    void ac_ins_05_testDependsOnlyOnCoreAndAssertJ() {
        proves(
                LayeringRules::testDependsOnlyOnCoreAndAssertJ,
                F + "test.BadTestModuleEdge",
                F + "jpa.GoodJpa",
                F + "test.BadTestThirdParty",
                "javax.inject.fixturestub.Stub");
    }

    @Test
    void ac_ins_06_testUsesNoEngineFacingMember() {
        proves(
                LayeringRules::testUsesNoEngineFacingMember,
                F + "test.BadTestEngineFacingCall",
                F + "test.BadTestEngineFacingType",
                F + "core.EngineOnly",
                "ChildLoad.build(",
                "FetchPlan.enrichers()");
    }

    @Test
    void ac_rel_02_noLombok() {
        proves(LayeringRules::noLombok, F + "hibernate.BadLombokImport", "lombok.fixturestub.Stub");
    }

    @Test
    void ac_rel_02_dependenciesFlowOneWay() {
        proves(
                LayeringRules::dependenciesFlowOneWay,
                F + "annotations.BadAnnotations",
                F + "core.GoodCore",
                F + "processor.BadProcessorModuleEdge",
                F + "test.BadTestModuleEdge",
                F + "jpa.GoodJpa",
                F + "jpa.BadJpaPortability",
                F + "portability.GoodPortability",
                F + "jpa.BadJpaJackson",
                F + "jpa.BadJpaGraphQl",
                F + "graphql.BadGraphQl",
                F + "jpa.BadJpaAudit",
                F + "audit.GoodAudit");
    }

    @Test
    void ac_rel_02_jacksonDependsOnCoreAndJacksonOnly() {
        proves(LayeringRules::jacksonDependencies, F + "jackson.BadJackson",
                "com.rey.modelquery.jpa.ModelQueryExecutor");
        proves(LayeringRules::jacksonDependencies, F + "jackson.internal.BadShared",
                "tools.jackson.core.JsonGenerator");
        proves(LayeringRules::jacksonDependencies, F + "jackson.internal.BadSharedAdapter2",
                "com.rey.modelquery.jackson.ModelQueryJacksonModule");
        proves(LayeringRules::jacksonDependencies, F + "jackson.internal.BadSharedAdapter3",
                "com.rey.modelquery.jackson3.ModelQueryJacksonModule");
        proves(LayeringRules::jacksonDependencies, F + "jackson3.BadJackson3",
                "com.rey.modelquery.jpa.ModelQueryExecutor");
    }

    @Test
    void ac_rel_02_graphqlImportsNeitherHibernateNorSpring() {
        proves(LayeringRules::graphqlImportsNeitherHibernateNorSpring, F + "graphql.BadGraphQl",
                "org.hibernate.SessionFactory", "org.springframework.fixturestub.Stub");
    }

    @Test
    void ac_rel_02_graphqlUsesOnlyItsListedEngineSeams() {
        proves(LayeringRules::graphqlUsesOnlyItsEngineSeams,
                F + "graphql.BadGraphQlSeams",
                "EngineOnly.seam()",
                F + "core.EngineOnly$Internal",
                F + "jpa.JpaWithProtectedPart$Part",
                F + "jpa.vendor.VendorResolver");
    }

    private static JavaClasses importAuditClasses() {
        // Import the reactor output without putting the audit's session listener on the TCK runtime classpath.
        java.nio.file.Path classes = java.nio.file.Path.of("../model-query-select-audit/target/classes");
        org.assertj.core.api.Assertions.assertThat(classes).as("audit reactor classes directory").isDirectory();
        JavaClasses audit = new ClassFileImporter().importPath(classes);
        org.assertj.core.api.Assertions.assertThat(audit.contain("com.rey.modelquery.audit.AuditObserver"))
                .as("audit reactor classes must include AuditObserver; missing or empty input fails").isTrue();
        return audit;
    }

    private static JavaClasses importProductionClasses() {
        // Scan compiled library modules from the reactor, including classes outside the usual package prefix.
        try (var siblings = Files.list(Path.of(".."))) {
            var outputs = siblings.filter(module -> module.getFileName().toString().startsWith("model-query-"))
                    .filter(module -> Files.isDirectory(module.resolve("src/main/java")))
                    .map(module -> module.resolve("target/classes")).sorted().toList();
            assertThat(outputs).contains(Path.of("../model-query-jpa/target/classes"),
                    Path.of("../model-query-select-audit/target/classes"),
                    Path.of("../model-query-portability/target/classes"));
            outputs.forEach(output -> assertThat(output).as("reactor output for " + output).isDirectory());
            JavaClasses production = new ClassFileImporter().importPaths(outputs);
            for (String type : List.of(REAL_ROOT + ".jpa.EngineSwitches", REAL_ROOT + ".audit.AuditObserver",
                    REAL_ROOT + ".portability.PortabilityCheck")) {
                assertThat(production.contain(type)).as("reactor output includes " + type).isTrue();
            }
            return production;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Test
    void ac_qa_10_reference_switches_have_no_public_surface() {
        assertAll(() -> REAL_RULES.engineSwitchesAreInternal().check(REAL),
                () -> REAL_RULES.renderOptionsSwitchIsInternal().check(REAL));
    }

    @Test
    void ac_qa_10_public_render_options_switch_members_are_rejected() {
        proves(LayeringRules::renderOptionsSwitchIsInternal,
                "Field <" + F + "core.RenderOptions.childKeyWithoutJoin>",
                "Method <" + F + "core.RenderOptions.withChildKeyWithoutJoin(boolean)>");
    }

    @Test
    void ac_qa_10_only_the_exact_jpa_package_references_engine_switches() {
        var tests = new ClassFileImporter().importPath(Path.of("target/test-classes"));
        var rule = REAL_RULES.engineSwitchesOnlyInJpa();
        assertAll(() -> rule.check(PRODUCTION), () -> rule.check(tests));
    }

    @Test
    void ac_qa_10_production_has_no_fault_switches() {
        var rule = REAL_RULES.noProductionFaultSwitches();
        rule.check(PRODUCTION);
        var fixture = new ClassFileImporter().importClasses(FaultFixture.class);
        assertThatCode(() -> rule.check(fixture)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("org.example.FaultFixture has a fault name");
    }

    @Test
    void ac_rel_03_audit_obeys_its_inv_7_clause() {
        assertThatCode(() -> REAL_RULES.auditDependsOnlyOnJpa().check(AUDIT)).doesNotThrowAnyException();
        assertThatCode(() -> BAD_RULES.auditDependsOnlyOnJpa().check(BAD))
                .isInstanceOf(AssertionError.class)
                .hasMessageContainingAll(
                        F + "audit.BadAuditImports",
                        "org.hibernate.Session",
                        "org.assertj.core.api.Assertions",
                        F + "hibernate.BadSpringImport",
                        F + "audit.BadAuditNonPublicJpa",
                        F + "jpa.JpaWithProtectedPart$Part",
                        F + "audit.BadAuditVendorMembers",
                        F + "jpa.vendor.VendorResolver");
        assertThatCode(() -> BAD_RULES.auditDependsOnlyOnJpa().check(BAD))
                .hasMessageNotContaining(F + "audit.GoodAudit");
    }

    @Test
    void ac_ins_10_portabilityDependsOnlyOnJpa() {
        proves(
                LayeringRules::portabilityDependsOnlyOnJpa,
                F + "portability.BadPortabilityImports",
                "org.hibernate.Session",
                "org.junit.jupiter.api.Test",
                "org.assertj.core.api.Assertions",
                F + "hibernate.BadSpringImport",
                F + "portability.BadPortabilityNonPublicJpa",
                F + "jpa.JpaWithProtectedPart$Part");
        assertThatCode(() -> BAD_RULES.portabilityDependsOnlyOnJpa().check(BAD))
                .hasMessageNotContaining(F + "portability.GoodPortability");
    }

    @Test
    void ac_rel_02_portability_calls_only_the_d139_vendor_members() {
        proves(LayeringRules::portabilityDependsOnlyOnJpa,
                F + "portability.BadPortabilityVendorMembers",
                F + "jpa.vendor.InlineCountFallback.decided",
                F + "jpa.vendor.InlineCountFallback.<init>",
                F + "jpa.vendor.TrustedKeyScans.answeredOffline",
                F + "jpa.vendor.ChildStatements$Runner.runChildLoad",
                F + "jpa.vendor.VendorResolver.other",
                F + "jpa.vendor.ResolvedVendor.other");
        assertThatCode(() -> BAD_RULES.portabilityDependsOnlyOnJpa().check(BAD))
                .hasMessageNotContaining(F + "portability.GoodPortability");
    }

    @Test
    void ac_qa_05_coreAndJpaHibernateEdgesFail() {
        proves(
                LayeringRules::coreImportsOnlyJakartaPersistenceAndJdk,
                F + "core.BadCoreHibernate",
                "org.hibernate.Session");
        proves(LayeringRules::jpaDoesNotImportHibernate, F + "jpa.BadJpaHibernate", "org.hibernate.SessionFactory");
    }

    @Test
    void ac_vnd_01_onlyProfilesAndDetectionNameADatabaseVendor() {
        proves(LayeringRules::databaseVendorOnlyInProfilesAndDetection, F + "jpa.BadVendorCheck",
                F + "jpa.spi.DatabaseVendor");
        assertThatCode(() -> BAD_RULES.databaseVendorOnlyInProfilesAndDetection().check(BAD))
                .hasMessageNotContaining(F + "portability.GoodPortability");
    }

    @Test
    void ac_wrt_42_onlyMutationAdaptersImportHibernateInternals() {
        proves(LayeringRules::onlyMutationAdaptersImportHibernateInternals, F + "hibernate.BadHibernateInternalImport",
                "org.hibernate.query.sqm.internal.DomainParameterXref");
    }

    /**
     * No test class outside the harness knows which vendor it runs on (R-QA-03, AC-QA-02): the TCK sources are the
     * same for every vendor, and only the snapshot directory chosen by {@code SqlSnapshots} differs.
     */
    private static ArchRule noVendorOutside(String... exemptPackages) {
        String[] outside = new String[exemptPackages.length + 1];
        outside[0] = "..tck.harness..";
        System.arraycopy(exemptPackages, 0, outside, 1, exemptPackages.length);
        return ArchRuleDefinition.noClasses()
                .that()
                .resideInAPackage("com.rey.modelquery.tck..")
                .and()
                .resideOutsideOfPackages(outside)
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName(HARNESS + "TckVendor")
                .orShould()
                .callMethod(HARNESS + "TckDatabase", "vendor")
                .orShould()
                .callMethod(HARNESS + "TckTarget", "vendor");
    }

    @Test
    void ac_qa_02_onlyTheHarnessAndSnapshotDirectoryChoiceKnowTheVendor() {
        JavaClasses tck = new ClassFileImporter().importPackages("com.rey.modelquery.tck");
        // SqlSnapshots picks src/test/resources/sql/<vendor>/, the one difference R-QA-03 allows; the vendor tests
        // expect each database's own profile, the difference R-VND-04 and vendor/41 §2 allow.
        assertThatCode(() -> noVendorOutside("..tck.sql..", "..tck.vnd..").check(tck)).doesNotThrowAnyException();
        // Not vacuous: without that exemption the rule finds SqlSnapshots.
        assertThatCode(() -> noVendorOutside().check(tck))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("com.rey.modelquery.tck.sql.SqlSnapshots");
    }

    @Test
    void ac_src_25_tupleReadsStayInTheCheckSite() {
        proves(LayeringRules::tupleReadsStayInTheCheckSite, F + "jpa.BadTupleRead", "getResultList");
        proves(LayeringRules::tupleReadsStayInTheCheckSite, F + "jpa.BadTupleReadInCheckSiteName", "getResultList");
    }
}
