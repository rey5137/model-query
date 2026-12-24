package com.rey.modelquery.tck.arch;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.members;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.lang.CompositeArchRule;
import java.util.Arrays;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The INV-7 dependency rules (delivery/61 R-REL-03). Every rule is parameterised by the root package, so the same
 * rules run on the real code ({@code com.rey.modelquery}) and on a deliberately bad fixture tree.
 */
final class LayeringRules {

    private static final String ENGINE_FACING = "com.rey.modelquery.core.EngineFacing";
    /** The check-site methods a raw query read is allowed in (AC-SRC-25, R-SRC-08). */
    private static final Set<String> CHECK_SITE = Set.of("rows", "single", "resultStream");
    /** The only classes whose check-site methods may read a result (AC-SRC-25). */
    private static final Set<String> CHECK_SITE_OWNERS =
            Set.of("com.rey.modelquery.jpa.DefaultModelQueryExecutor", "com.rey.modelquery.jpa.KeysetWrite");
    /** The provider hook that streams a raw result, a raw read like JPA's own. */
    private static final String PROVIDER_STREAM = "com.rey.modelquery.jpa.spi.ProviderSupport.resultStream";
    /** JPA's raw result reads, which the check site wraps. */
    private static final Set<String> RESULT_READS = Set.of("getResultList", "getSingleResult", "getResultStream");
    /** The package JPA's query interfaces live in, which is where a raw read is declared. */
    private static final String QUERY_PACKAGE = "jakarta.persistence.";
    /** The one {@code @EngineFacing} type {@code test} may hold: a fetch plan's child load (D-104). */
    private static final String CHILD_LOAD = "com.rey.modelquery.core.ChildLoad";
    private static final String VALUE_LOAD = "com.rey.modelquery.core.ValueLoad";
    private static final String MAP_LOAD = "com.rey.modelquery.core.MapLoad";
    /** The plan of a {@code @Join}ed model, which {@code test} may hold to assert what it loads (D-418). */
    private static final String JOIN_PLAN = "com.rey.modelquery.core.JoinPlan";
    /**
     * The {@code @EngineFacing} types {@code test} may hold: a child's, a value child's and a map child's load, and a
     * join plan.
     */
    private static final Set<String> LOADS = Set.of(CHILD_LOAD, VALUE_LOAD, MAP_LOAD, JOIN_PLAN);
    private static final Pattern FAULT_NAME = Pattern.compile("(^fault|Fault|(?:^|_)FAULT)");
    /**
     * The {@code @EngineFacing} members {@code test} may call: to assert a child query (D-104), a value or map load
     * (D-257), a correlated child's correlation (D-287), a child's cap (D-341), to build the lifted column
     * {@code outer(col)} matches (D-112, R-INS-08), and to reach the loads under a join plan (D-418).
     */
    private static final Set<String> ENGINE_READS = Set.of("com.rey.modelquery.core.FetchPlan.childLoads",
            CHILD_LOAD + ".field", CHILD_LOAD + ".query", CHILD_LOAD + ".maxPerParent", CHILD_LOAD + ".toString",
            CHILD_LOAD + ".correlation", CHILD_LOAD + ".firstPerParent",
            "com.rey.modelquery.core.FetchPlan.valueLoads", VALUE_LOAD + ".field", VALUE_LOAD + ".maxPerParent",
            VALUE_LOAD + ".toString", "com.rey.modelquery.core.FetchPlan.mapLoads", MAP_LOAD + ".field",
            MAP_LOAD + ".maxPerParent", MAP_LOAD + ".toString", "com.rey.modelquery.core.Outer.reference",
            "com.rey.modelquery.core.FetchPlan.joinPlans", JOIN_PLAN + ".field", JOIN_PLAN + ".plan");

    /**
     * The {@code @EngineFacing} members {@code graphql} may call: to project the application's fetch plan and read its
     * children's loads, caps and correlation (R-GQL-09, D-417).
     */
    private static final Set<String> GRAPHQL_READS = Set.of("com.rey.modelquery.core.FetchPlan.childLoads",
            "com.rey.modelquery.core.FetchPlan.joinPlans", "com.rey.modelquery.core.FetchPlan.enrichers",
            CHILD_LOAD + ".correlated", CHILD_LOAD + ".field", CHILD_LOAD + ".query", CHILD_LOAD + ".maxPerParent");

    private final String root;
    private final boolean allowEmptyShould;

    /**
     * @param allowEmptyShould {@code false} for the real code, so a rule that matches nothing fails instead of passing
     *     vacuously; {@code true} for the bad fixture, whose tests assert the intended violation by message instead
     */
    LayeringRules(String root, boolean allowEmptyShould) {
        this.root = root;
        this.allowEmptyShould = allowEmptyShould;
    }

    private String pkg(String module) {
        return root + "." + module + "..";
    }

    /**
     * {@code core} imports only {@code jakarta.persistence.*}, {@code annotations} and the JDK ({@code java.*}; no
     * {@code javax.*}).
     */
    ArchRule coreImportsOnlyJakartaPersistenceAndJdk() {
        return classes()
                .that()
                .resideInAPackage(pkg("core"))
                .should()
                .onlyDependOnClassesThat(
                        resideInAnyPackage(pkg("core"), pkg("annotations"), "java..", "jakarta.persistence.."))
                .as("core imports only jakarta.persistence, annotations and the JDK")
                .allowEmptyShould(allowEmptyShould);
    }

    /** {@code jpa} does not import {@code org.hibernate.*}. */
    ArchRule jpaDoesNotImportHibernate() {
        return noClasses()
                .that()
                .resideInAPackage(pkg("jpa"))
                .should()
                .dependOnClassesThat()
                .resideInAPackage("org.hibernate..")
                .as("jpa does not import org.hibernate")
                .allowEmptyShould(allowEmptyShould);
    }

    ArchRule engineSwitchesAreInternal() {
        return classes()
                .that().haveFullyQualifiedName(root + ".jpa.EngineSwitches")
                .should().notBePublic()
                .andShould(new ArchCondition<>("have no public members") {
                    @Override
                    public void check(JavaClass type, ConditionEvents events) {
                        for (var member : type.getMembers()) {
                            if (member.getModifiers().contains(JavaModifier.PUBLIC)) {
                                events.add(SimpleConditionEvent.violated(member, member.getFullName() + " is public"));
                            }
                        }
                    }
                })
                .allowEmptyShould(allowEmptyShould);
    }

    ArchRule renderOptionsSwitchIsInternal() {
        return members()
                .that().areDeclaredInClassesThat().haveFullyQualifiedName(root + ".core.RenderOptions")
                .and().haveNameMatching("childKeyWithoutJoin|withChildKeyWithoutJoin")
                .should().bePackagePrivate()
                .allowEmptyShould(allowEmptyShould);
    }

    ArchRule engineSwitchesOnlyInJpa() {
        return noClasses()
                .that().resideOutsideOfPackage(root + ".jpa")
                .should().dependOnClassesThat().haveFullyQualifiedName(root + ".jpa.EngineSwitches")
                .as("only the exact jpa package may depend on EngineSwitches")
                .allowEmptyShould(allowEmptyShould);
    }

    ArchRule noProductionFaultSwitches() {
        return classes().should(new ArchCondition<>("have no fault-named classes or members") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                if (FAULT_NAME.matcher(type.getSimpleName()).find()) {
                    events.add(SimpleConditionEvent.violated(type, type.getName() + " has a fault name"));
                }
                for (var member : type.getMembers()) {
                    if (FAULT_NAME.matcher(member.getName()).find()) {
                        events.add(SimpleConditionEvent.violated(member, member.getFullName() + " has a fault name"));
                    }
                }
            }
        }).allowEmptyShould(allowEmptyShould);
    }

    /** Only the {@code spring-*} modules import {@code org.springframework.*}. */
    ArchRule onlySpringModulesImportSpring() {
        return noClasses()
                .that()
                .resideOutsideOfPackage(pkg("spring"))
                .and()
                .resideInAPackage(root + "..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("org.springframework..")
                .as("only spring-* modules import org.springframework")
                .allowEmptyShould(allowEmptyShould);
    }

    /**
     * {@code jakarta.validation} is used only by {@code jpa}'s {@code @ValidChanges} and its validator, and by the
     * starter class that gives them the context's validator, so the rest runs without it (api/14 R-WRT-22).
     */
    ArchRule onlyValidChangesImportsJakartaValidation() {
        String validChanges = root + ".jpa.ValidChanges";
        String starter = root + ".spring.boot.ValidChangesContextValidator";
        return noClasses()
                .that()
                .resideInAPackage(root + "..")
                .and(describe("are not @ValidChanges, its validator or the starter's supplier of one",
                        c -> !c.getFullName().startsWith(validChanges) && !c.getFullName().equals(starter)))
                .should()
                .dependOnClassesThat()
                .resideInAPackage("jakarta.validation..")
                .as("only @ValidChanges, its validator and the starter's supplier import jakarta.validation")
                .allowEmptyShould(allowEmptyShould);
    }

    /**
     * {@code annotations} depends only on the JDK ({@code java.*}), so a model can be annotated in a module that has
     * neither JPA nor the engine (processor/30 R-PROC-01).
     */
    ArchRule annotationsDependOnlyOnJdk() {
        return classes()
                .that()
                .resideInAPackage(pkg("annotations"))
                .should()
                .onlyDependOnClassesThat(resideInAnyPackage(pkg("annotations"), "java.."))
                .as("annotations depends only on the JDK")
                .allowEmptyShould(allowEmptyShould);
    }

    /**
     * {@code processor} depends only on {@code annotations}, the JDK ({@code java.*} and the JDK's annotation
     * processing packages) and (shaded) JavaPoet. Other {@code javax.*} packages are third-party and not allowed.
     */
    ArchRule processorDependsOnlyOnAnnotationsAndJavaPoet() {
        return classes()
                .that()
                .resideInAPackage(pkg("processor"))
                .should()
                .onlyDependOnClassesThat(resideInAnyPackage(
                        pkg("processor"),
                        pkg("annotations"),
                        "java..",
                        "javax.annotation.processing..",
                        "javax.lang.model..",
                        "javax.tools..",
                        "com.squareup.javapoet.."))
                .as("processor depends only on annotations and JavaPoet")
                .allowEmptyShould(allowEmptyShould);
    }

    /**
     * {@code test} depends only on {@code core} (and the {@code annotations} it exposes), the JDK and AssertJ, so a
     * unit test needs no provider, Spring or other library to assert on a query (api/16 R-INS-06, D-98).
     */
    ArchRule testDependsOnlyOnCoreAndAssertJ() {
        return classes()
                .that()
                .resideInAPackage(pkg("test"))
                .should()
                .onlyDependOnClassesThat(resideInAnyPackage(
                        pkg("test"), pkg("core"), pkg("annotations"), "java..", "org.assertj.."))
                .as("test depends only on core and AssertJ")
                .allowEmptyShould(allowEmptyShould);
    }

    /**
     * {@code test} calls or accesses no member annotated {@code @EngineFacing} and uses no type annotated with it, so
     * an assertion reads the query's public view and never an engine seam (api/16 R-INS-06). Two exceptions: a child
     * query's assertion reads {@code FetchPlan.childLoads()} and a {@code ChildLoad}'s field, query, bound and name
     * (D-104), and {@code outer(col)} builds its lifted column through {@code Outer.reference} (D-112, R-INS-08).
     */
    ArchRule testUsesNoEngineFacingMember() {
        return noClasses()
                .that()
                .resideInAPackage(pkg("test"))
                .should(useEngineFacing(ENGINE_READS, LOADS))
                .as("test uses no @EngineFacing member or type")
                .allowEmptyShould(allowEmptyShould);
    }

    private static ArchCondition<JavaClass> useEngineFacing(Set<String> members, Set<String> types) {
        return new ArchCondition<>("use an @EngineFacing member or type") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                for (JavaAccess<?> access : origin.getAccessesFromSelf()) {
                    AccessTarget target = access.getTarget();
                    if (members.contains(target.getFullName().replaceFirst("\\(.*", ""))) {
                        continue;
                    }
                    boolean member = target.resolveMember().map(m -> m.isAnnotatedWith(ENGINE_FACING)).orElse(false);
                    if (member || target.getOwner().isAnnotatedWith(ENGINE_FACING)) {
                        events.add(SimpleConditionEvent.satisfied(access, access.getDescription()));
                    }
                }
                origin.getDirectDependenciesFromSelf().stream()
                        .filter(dependency -> dependency.getTargetClass().isAnnotatedWith(ENGINE_FACING))
                        .filter(dependency -> !types.contains(dependency.getTargetClass().getName()))
                        .forEach(dependency ->
                                events.add(SimpleConditionEvent.satisfied(dependency, dependency.getDescription())));
            }
        };
    }

    /**
     * In {@code jpa}, a {@code Tuple} read over a {@code BuiltQuery} goes through the one check site that reads a
     * source's checks from the statement's first row before returning a row (R-SRC-08, AC-SRC-25): the raw reads
     * {@code getResultList}, {@code getSingleResult} and {@code getResultStream} are called only from {@code rows},
     * {@code single} and {@code resultStream}. ArchUnit sees erased types, so it cannot tell a
     * {@code TypedQuery<Tuple>} from a {@code TypedQuery<Long>} at a call site: the rule is stated by method
     * (RFC 0014 §Unresolved questions, "AC-SRC-25's exact rule"). The fallback's other half, no untyped read of a
     * {@code BuiltQuery}'s statement, is the compiler's: the executor's {@code rows} and {@code single} without a
     * {@code BuiltQuery} take an entity or {@code Long} query, a typed value or map load, or a {@code TrustedKey}
     * for the audit scan (R-SRC-28).
     */
    ArchRule tupleReadsStayInTheCheckSite() {
        return noClasses()
                .that()
                .resideInAPackage(pkg("jpa"))
                .should(readAResultOutsideTheCheckSite())
                .as("Tuple reads happen only in the check site (rows, single and resultStream, or their lambdas) of "
                        + "DefaultModelQueryExecutor and KeysetWrite, and in ProviderSupport.resultStream")
                .allowEmptyShould(allowEmptyShould);
    }

    /** A check-site method, or the lambda javac compiles out of its body ({@code lambda$rows$0}). */
    private static boolean isCheckSite(String method) {
        return CHECK_SITE.contains(method)
                || CHECK_SITE.stream().anyMatch(site -> method.startsWith("lambda$" + site + "$"));
    }

    private static ArchCondition<JavaClass> readAResultOutsideTheCheckSite() {
        return new ArchCondition<>("read a query's result outside the check site") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                for (JavaMethodCall call : origin.getMethodCallsFromSelf()) {
                    String target = call.getTarget().getFullName().replaceFirst("\\(.*", "");
                    // Only a JPA query's own read counts: TypedQuery and the provider's query types declare it
                    // beside Query, so the owner is matched by package and name, not by one interface.
                    boolean providerStream = target.equals(PROVIDER_STREAM);
                    if (!providerStream
                            && (!target.startsWith(QUERY_PACKAGE)
                                    || RESULT_READS.stream().noneMatch(read -> target.endsWith("." + read)))) {
                        continue;
                    }
                    if (!isCheckSite(call.getOrigin().getName())
                            || !CHECK_SITE_OWNERS.contains(call.getOriginOwner().getName())) {
                        // A noClasses() rule negates this condition, so a bad call is the satisfied event, as in
                        // useEngineFacing(...) above.
                        events.add(SimpleConditionEvent.satisfied(call, call.getDescription()));
                    }
                }
            }
        };
    }

    /**
     * No Lombok anywhere in the library. Lombok's annotations are source-retained, so this only catches references
     * that survive into bytecode; the enforcer {@code bannedDependencies} rule in the root pom is the primary guard.
     */
    ArchRule noLombok() {
        return noClasses()
                .that()
                .resideInAPackage(root + "..")
                .should()
                .dependOnClassesThat(describe("belong to Lombok", c -> c.getPackageName().startsWith("lombok")))
                .as("no Lombok anywhere in the library")
                .allowEmptyShould(allowEmptyShould);
    }

    /**
     * Only profiles and vendor detection name a {@code DatabaseVendor} (INV-6, R-VND-01): {@code jpa.spi},
     * {@code jpa.vendor}, the configuration that sets one explicitly, the Hibernate provider support that maps a
     * dialect to one, the declared-target check that compares the detected vendor with
     * {@code targetVendors()} (R-VND-19), and the portability dry run, whose targets are vendors (R-INS-10).
     */
    ArchRule databaseVendorOnlyInProfilesAndDetection() {
        return noClasses()
                .that()
                .resideOutsideOfPackages(pkg("jpa.spi"), pkg("jpa.vendor"), pkg("portability"))
                .and()
                .doNotHaveFullyQualifiedName(root + ".jpa.ModelQueryConfig")
                .and()
                .doNotHaveFullyQualifiedName(root + ".jpa.TargetVendors") // vendor detection's target check, R-VND-19
                .and()
                .doNotHaveFullyQualifiedName(root + ".hibernate.HibernateProviderSupport")
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName(root + ".jpa.spi.DatabaseVendor")
                .as("only profiles and vendor detection name a DatabaseVendor")
                .allowEmptyShould(allowEmptyShould);
    }

    /**
     * Only {@code model-query-hibernate}'s two mutation adapters and two preflight adapters depend on a type in an
     * {@code org.hibernate..internal..} package (api/14 R-WRT-50, vendor/40 R-VND-17 and R-VND-26, RFC 0010
     * §Compatibility). This confines the internal packages alone: the module's other classes still call SPI types,
     * such as the SQL AST's statements, that may move between lines too; such a move is not caught here, but surfaces
     * as a {@code LinkageError} that {@code HibernateMutations} refuses with {@code MQ4011} (D-132) and the treat
     * preflight refuses with its reason (R-VND-26).
     */
    ArchRule onlyMutationAdaptersImportHibernateInternals() {
        return noClasses()
                .that()
                .resideInAPackage(root + "..")
                .and()
                .doNotHaveFullyQualifiedName(root + ".hibernate.Hibernate6Mutations")
                .and()
                .doNotHaveFullyQualifiedName(root + ".hibernate.Hibernate7Mutations")
                .and()
                .doNotHaveFullyQualifiedName(root + ".hibernate.Hibernate6Preflight")
                .and()
                .doNotHaveFullyQualifiedName(root + ".hibernate.Hibernate7Preflight")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("org.hibernate..internal..")
                .as("only the Hibernate mutation and preflight adapters import org.hibernate internals")
                .allowEmptyShould(allowEmptyShould);
    }

    /**
     * {@code portability} depends on {@code jpa} only (INV-7, RFC 0011): jakarta types, the JDK and the public types of
     * {@code jpa}, {@code core} and {@code annotations}; no provider, Spring, JUnit or AssertJ (a failed check throws
     * the JDK's {@code AssertionError}), and none of the {@code hibernate}, {@code spring}, {@code test} or
     * {@code processor} modules.
     */
    ArchRule portabilityDependsOnlyOnJpa() {
        ArchRule dependencies = noClasses()
                .that()
                .resideInAPackage(pkg("portability"))
                .should()
                .dependOnClassesThat(resideInAnyPackage("org.hibernate..", "org.springframework..", "org.junit..",
                        "org.assertj..", pkg("hibernate"), pkg("spring"), pkg("test"), pkg("processor"))
                        .or(nonPublicJpaTypes())
                        // jpa.vendor is not API (delivery/61 R-REL-10, D-139): only the members in use, via
                        // VendorResolver.productNameOf, resolve and withSupplied, ResolvedVendor.profile(),
                        // InlineCountFallback.observe (D-222), ChildStatements.run (D-224) and
                        // TrustedKeyScans.offline (D-277)
                        .or(jpaVendorTypesExcept("VendorResolver", "ResolvedVendor", "InlineCountFallback",
                                "TrustedKeyScans", "ChildStatements")))
                .as("portability depends on jpa only")
                .allowEmptyShould(allowEmptyShould);
        ArchRule members = noClasses().that().resideInAPackage(pkg("portability"))
                .should(useVendorMembersOutsideD139())
                .allowEmptyShould(allowEmptyShould);
        return CompositeArchRule.of(dependencies).and(members).as("portability depends on jpa only");
    }

    private DescribedPredicate<JavaClass> nonPublicJpaTypes() {
        return describe("are non-public jpa types",
                c -> c.getPackageName().startsWith(root + ".jpa") && !c.getModifiers().contains(JavaModifier.PUBLIC));
    }

    private DescribedPredicate<JavaClass> jpaVendorTypesExcept(String... allowed) {
        Set<String> names = Arrays.stream(allowed).map(name -> root + ".jpa.vendor." + name)
                .collect(Collectors.toSet());
        return describe("are jpa.vendor types outside " + Arrays.toString(allowed),
                c -> c.getPackageName().startsWith(root + ".jpa.vendor") && !names.contains(c.getName()));
    }

    /** The optional JSON adapter is a leaf on core (INV-7, R-JSN-01). */
    ArchRule jacksonDependencies() {
        var adapter = classes().that().resideInAPackage(pkg("jackson"))
                .and().resideOutsideOfPackage(pkg("jackson.internal"))
                .should().onlyDependOnClassesThat(resideInAnyPackage(
                        pkg("jackson"), pkg("core"), pkg("annotations"), "java..", "com.fasterxml.jackson.."));
        var adapter3 = classes().that().resideInAPackage(pkg("jackson3"))
                .should().onlyDependOnClassesThat(resideInAnyPackage(
                        pkg("jackson3"), pkg("jackson.internal"), pkg("core"), pkg("annotations"),
                        "java..", "tools.jackson..", "com.fasterxml.jackson.annotation.."))
                .allowEmptyShould(allowEmptyShould);
        var shared = classes().that().resideInAPackage(pkg("jackson.internal"))
                .should().onlyDependOnClassesThat(resideInAnyPackage(
                        pkg("jackson.internal"), pkg("core"), pkg("annotations"), "java.."))
                .allowEmptyShould(allowEmptyShould);
        return CompositeArchRule.of(adapter).and(adapter3).and(shared).allowEmptyShould(allowEmptyShould);
    }

    /** The adapter runs with plain graphql-java (R-GQL-09). */
    ArchRule graphqlImportsNeitherHibernateNorSpring() {
        return noClasses().that().resideInAPackage(pkg("graphql"))
                .should().dependOnClassesThat().resideInAnyPackage("org.hibernate..", "org.springframework..")
                .allowEmptyShould(allowEmptyShould);
    }

    /**
     * {@code graphql} uses the public types of {@code jpa} and {@code core} and no {@code jpa.vendor} type, and no
     * {@code @EngineFacing} member or type beyond those it reads off a fetch plan (R-GQL-09, INV-7, D-417).
     */
    ArchRule graphqlUsesOnlyItsEngineSeams() {
        ArchRule types = noClasses().that().resideInAPackage(pkg("graphql"))
                .should().dependOnClassesThat(nonPublicJpaTypes().or(jpaVendorTypesExcept()))
                .allowEmptyShould(allowEmptyShould);
        ArchRule seams = noClasses().that().resideInAPackage(pkg("graphql"))
                .should(useEngineFacing(GRAPHQL_READS, Set.of(CHILD_LOAD)))
                .allowEmptyShould(allowEmptyShould);
        return CompositeArchRule.of(types).and(seams).as("graphql uses only its listed engine seams");
    }

    /**
     * {@code select-audit} depends on {@code jpa} only (INV-7, D-230): jakarta types, the JDK, the public types of
     * {@code jpa}, {@code core} and {@code annotations}, Byte Buddy (shaded), and implements the not-API
     * {@code jpa.vendor.HandOffObserver}; no provider, Spring or AssertJ, and none of the {@code hibernate},
     * {@code spring}, {@code test}, {@code processor} or {@code portability} modules.
     */
    ArchRule auditDependsOnlyOnJpa() {
        return noClasses()
                .that()
                .resideInAPackage(pkg("audit"))
                .should()
                .dependOnClassesThat(resideInAnyPackage("org.hibernate..", "org.springframework..", "org.assertj..",
                        pkg("hibernate"), pkg("spring"), pkg("test"), pkg("processor"), pkg("portability"),
                        pkg("graphql"), pkg("jackson"), pkg("jackson3"))
                        .or(describe("are non-public jpa types outside HandOffObserver",
                                c -> c.getPackageName().startsWith(root + ".jpa")
                                        && !(c.getName().equals(root + ".jpa.vendor.HandOffObserver")
                                            || c.getName().startsWith(root + ".jpa.vendor.HandOffObserver$"))
                                        && !c.getModifiers().contains(JavaModifier.PUBLIC)))
                        .or(describe("are jpa.vendor types other than HandOffObserver",
                                c -> c.getPackageName().startsWith(root + ".jpa.vendor")
                                        && !(c.getName().equals(root + ".jpa.vendor.HandOffObserver")
                                            || c.getName().startsWith(root + ".jpa.vendor.HandOffObserver$")))))
                .as("select audit depends on jpa only")
                .allowEmptyShould(allowEmptyShould);
    }

    private ArchCondition<JavaClass> useVendorMembersOutsideD139() {
        Set<String> allowed = Set.of(root + ".jpa.vendor.VendorResolver.productNameOf",
                root + ".jpa.vendor.VendorResolver.resolve", root + ".jpa.vendor.VendorResolver.withSupplied",
                root + ".jpa.vendor.ResolvedVendor.profile", root + ".jpa.vendor.InlineCountFallback.observe",
                root + ".jpa.vendor.ChildStatements.run", root + ".jpa.vendor.TrustedKeyScans.offline");
        return new ArchCondition<>("use jpa.vendor members outside D-139") {
            @Override
            public void check(JavaClass origin, ConditionEvents events) {
                for (JavaAccess<?> access : origin.getAccessesFromSelf()) {
                    AccessTarget target = access.getTarget();
                    if (target.getOwner().getPackageName().startsWith(root + ".jpa.vendor")
                            && !allowed.contains(target.getOwner().getName() + "." + target.getName())) {
                        events.add(SimpleConditionEvent.satisfied(access, access.getDescription()));
                    }
                }
            }
        };
    }

    /**
     * The one-way order {@code annotations <- core <- jpa <- (hibernate, spring)}, with {@code processor} depending
     * only on {@code annotations}, {@code test} (a leaf beside {@code jpa}) only on {@code core},
     * {@code portability} (a leaf on {@code jpa}) on no module but {@code jpa}, and {@code select-audit} on no module
     * but {@code jpa}. No module may depend on a module that is later in the order or beside it, and no module depends
     * on {@code portability}, {@code select-audit} or {@code graphql}, each a leaf on {@code jpa}, or on
     * {@code jackson}, a leaf on {@code core}.
     */
    ArchRule dependenciesFlowOneWay() {
        return CompositeArchRule
                .of(forbid("annotations", "core", "jpa", "hibernate", "spring", "processor", "test", "portability",
                        "audit", "graphql", "jackson", "jackson3"))
                .and(forbid("core", "jpa", "hibernate", "spring", "processor", "test", "portability",
                        "audit", "graphql", "jackson", "jackson3"))
                .and(forbid("jpa", "hibernate", "spring", "processor", "test", "portability",
                        "audit", "graphql", "jackson", "jackson3"))
                .and(forbid("hibernate", "spring", "processor", "test", "portability",
                        "audit", "graphql", "jackson", "jackson3"))
                .and(forbid("spring", "hibernate", "processor", "test", "portability",
                        "audit", "graphql", "jackson", "jackson3"))
                .and(forbid("processor", "core", "jpa", "hibernate", "spring", "test", "portability",
                        "audit", "graphql", "jackson", "jackson3"))
                .and(forbid("test", "jpa", "hibernate", "spring", "processor", "portability",
                        "audit", "graphql", "jackson", "jackson3"))
                .and(forbid("portability", "hibernate", "spring", "processor", "test", "audit", "graphql",
                        "jackson", "jackson3"))
                .and(forbid("graphql", "hibernate", "spring", "processor", "test", "portability", "audit",
                        "jackson", "jackson3"))
                .as("dependencies flow one way (INV-7)")
                .allowEmptyShould(allowEmptyShould);
    }

    private ArchRule forbid(String from, String... to) {
        String[] targets = Arrays.stream(to).map(this::pkg).toArray(String[]::new);
        return noClasses()
                .that()
                .resideInAPackage(pkg(from))
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(targets)
                .allowEmptyShould(allowEmptyShould);
    }
}
