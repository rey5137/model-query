package com.rey.modelquery.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.audit.test.AuditCustomerView;
import com.rey.modelquery.audit.test.AuditOrderView;
import com.rey.modelquery.audit.test.QAuditOrderView;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import net.bytebuddy.jar.asm.ClassWriter;
import net.bytebuddy.jar.asm.Opcodes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** AC-INS-34: A model whose reads were not recorded is reported with its cause and no unread column. */
class AcIns34Test extends AuditTestBase {

    private record Unannotated(Long id) {}

    @BeforeEach
    void clear() {
        ReadEvents.clear();
    }

    @SuppressWarnings("unchecked")
    private static AtomicBoolean hooked(Class<?> model) throws ReflectiveOperationException {
        Field field = ReadTransformer.class.getDeclaredField("HOOKED");
        field.setAccessible(true);
        return ((ClassValue<AtomicBoolean>) field.get(null)).get(model);
    }

    private static void load() {
        try (EntityManager em = sessions.createEntityManager()) {
            var query = QAuditOrderView.query()
                    .select(QAuditOrderView.ALL.with(QAuditOrderView.CUSTOMER))
                    .where(f -> f.eq(QAuditOrderView.ID, 1L)).build();
            orderExecutor(em).one(query).orElseThrow();
        }
    }

    private static void loadUnhooked(Class<?> model) throws ReflectiveOperationException {
        AtomicBoolean status = hooked(model);
        status.set(false);
        try {
            load();
        } finally {
            status.set(true);
        }
    }

    /** The unread columns listed after each call site. */
    private static List<String> unreadColumns(String report) {
        return report.lines().dropWhile(line -> !line.equals("UNREAD COLUMNS (warning)")).skip(1)
                .takeWhile(line -> line.startsWith("  ")).filter(line -> !line.startsWith("    "))
                .flatMap(line -> Stream.of(line.substring(line.lastIndexOf(": ") + 2).split(", "))).toList();
    }

    private static String summaryDuring(Path dir) throws IOException {
        var records = new ArrayList<LogRecord>();
        Logger logger = Logger.getLogger(SelectAuditReport.class.getName());
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        logger.addHandler(handler);
        try {
            SelectAuditReport.writeForkReport(dir);
        } finally {
            logger.removeHandler(handler);
        }
        return records.get(0).getMessage();
    }

    @Test
    void ac_ins_34_an_unobserved_nested_model_has_no_unread_line_and_its_owner_keeps_its_own(@TempDir Path dir)
            throws Exception {
        loadUnhooked(AuditCustomerView.class);
        String report = SelectAuditReport.render();
        List<String> unread = unreadColumns(report);
        assertThat(unread).contains("AuditOrderView.notes")
                .allMatch(column -> column.startsWith("AuditOrderView."));
        assertThat(summaryDuring(dir)).contains(unread.size() + " unread columns");
    }

    @Test
    void ac_ins_34_an_unobserved_owner_has_no_unread_line_and_is_not_counted(@TempDir Path dir) throws Exception {
        loadUnhooked(AuditOrderView.class);
        List<String> unread = unreadColumns(SelectAuditReport.render());
        assertThat(unread).contains("AuditCustomerView.name")
                .noneMatch(column -> column.startsWith("AuditOrderView."));
        assertThat(summaryDuring(dir)).contains(unread.size() + " unread columns");
    }

    @Test
    void ac_ins_34_one_fork_that_did_not_observe_leaves_no_unread_line_in_the_merge(@TempDir Path dir)
            throws Exception {
        String previous = System.getProperty("surefire.forkNumber");
        try {
            // One line loads in both forks, so both record the same call site.
            for (String fork : List.of("1", "2")) {
                System.setProperty("surefire.forkNumber", fork);
                ReadEvents.clear();
                AtomicBoolean status = hooked(AuditOrderView.class);
                status.set(!fork.equals("2"));
                try {
                    load();
                } finally {
                    status.set(true);
                }
                SelectAuditReport.writeForkReport(dir);
            }
        } finally {
            if (previous == null) {
                System.clearProperty("surefire.forkNumber");
            } else {
                System.setProperty("surefire.forkNumber", previous);
            }
        }
        assertThat(unreadColumns(SelectAuditReport.merge(dir)))
                .noneMatch(column -> column.startsWith("AuditOrderView."));
    }

    @Test
    @SuppressWarnings("unchecked")
    void ac_ins_34_each_cause_is_told_apart() throws Exception {
        Field field = ReadTransformer.class.getDeclaredField("LOADS");
        field.setAccessible(true);
        Map<String, Boolean> loads = ((Map<ClassLoader, Map<String, Boolean>>) field.get(null))
                .get(AuditOrderView.class.getClassLoader());
        assertThat(ReadTransformer.missingHookCause(AuditOrderView.class)).isEqualTo("its hook failed or was removed");
        Boolean known = loads.remove(AuditOrderView.class.getName());
        try {
            assertThat(ReadTransformer.missingHookCause(AuditOrderView.class)).isEqualTo("loaded before the agent");
        } finally {
            loads.put(AuditOrderView.class.getName(), known);
        }
        Class<?> noClassFile = Proxy.newProxyInstance(AcIns34Test.class.getClassLoader(),
                new Class<?>[] {Runnable.class}, (proxy, method, args) -> null).getClass();
        assertThat(ReadTransformer.missingHookCause(noClassFile)).isEqualTo("hook missing");
        assertThat(ReadTransformer.missingHookCause(Unannotated.class))
                .isEqualTo("no model-query annotation in its class file");
    }

    @Test
    void ac_ins_34_every_cause_and_a_refused_join_survive_a_merge(@TempDir Path dir) throws Exception {
        List<String> causes = List.of("loaded before the agent", "no model-query annotation in its class file",
                "its hook failed or was removed", "hook missing");
        causes.forEach(cause -> ReadEvents.recordMissingHook("a.Model" + cause.charAt(0), "",
                "Service.load:1", "list", cause));
        ReadEvents.recordMissingHook("a.Owner", "join", "Service.load:2", "child x select a: b",
                "not accessible by reflection");
        ReadEvents.recordMissingHook("a.Owner", "join", "Service.load:2", "child x select a: b",
                "not accessible by reflection");
        String rendered = SelectAuditReport.render();
        assertThat(rendered).contains("  Owner.join  model of Service.load:2 child x select a: b x2"
                + ": not accessible by reflection; reads not recorded");
        SelectAuditReport.writeForkReport(dir);
        String merged = SelectAuditReport.merge(dir);
        assertThat(merged.lines().sorted()).containsExactlyElementsOf(rendered.lines().sorted().toList());
    }

    @Test
    void ac_ins_35_a_test_name_with_a_comma_counts_once_across_forks(@TempDir Path dir) throws Exception {
        Tag tag = new Tag("Service.load:3", "list", null, "ALL", "a.Model", new java.util.BitSet(),
                Map.of("name", 0), java.util.Set.of("name"), Map.of(), List.of("name"));
        String previous = System.getProperty("surefire.forkNumber");
        try {
            System.setProperty("surefire.forkNumber", "1");
            ReadEvents.recordCall(tag, "load(1, 2)");
            SelectAuditReport.writeForkReport(dir);
            System.setProperty("surefire.forkNumber", "2");
            ReadEvents.clear();
            Tag again = new Tag("Service.load:3", "list", null, "ALL", "a.Model", new java.util.BitSet(),
                    Map.of("name", 0), java.util.Set.of("name"), Map.of(), List.of("name"));
            ReadEvents.recordCall(again, "load(1, 2)");
            ReadEvents.recordCall(again, "other");
            SelectAuditReport.writeForkReport(dir);
        } finally {
            if (previous == null) {
                System.clearProperty("surefire.forkNumber");
            } else {
                System.setProperty("surefire.forkNumber", previous);
            }
        }
        assertThat(SelectAuditReport.merge(dir)).contains("never read in 3 calls across 2 tests");
    }

    @Test
    void ac_ins_33_a_join_reflection_may_not_reach_is_refused_without_throwing() {
        assertThat(ModelProperties.read(List.of(1), "size")).isSameAs(ModelProperties.INACCESSIBLE);
    }

    @Test
    void ac_ins_33_a_refused_join_is_listed_with_its_cause_at_hand_off() {
        assertThat(AuditObserver.readJoin(List.of(1), "size", "Service.load:4", "list"))
                .isSameAs(ModelProperties.INACCESSIBLE);
        assertThat(SelectAuditReport.render()).contains("MODELS NOT OBSERVED")
                .contains("  List12.size  model of Service.load:4 list: not accessible by reflection; "
                        + "reads not recorded");
    }

    @Test
    void ac_ins_34_a_hook_that_fails_at_load_is_named_without_the_class_becoming_known() throws Exception {
        Class<?> model = Class.forName(BROKEN, false, new BrokenModelLoader());
        assertThat(ReadTransformer.missingHookCause(model)).isEqualTo("its hook failed or was removed");
        Field field = ReadTransformer.class.getDeclaredField("LOADS");
        field.setAccessible(true);
        Object loads = ((Map<?, ?>) field.get(null)).get(model.getClassLoader());
        assertThat(loads == null || !((Map<?, ?>) loads).containsKey(BROKEN)).isTrue();
    }

    private static final String BROKEN = "org.example.generated.BrokenModel";

    /**
     * Defines an annotated model whose superclass no class file backs, so hooking its superclasses throws, and serves
     * neither class file.
     */
    private static final class BrokenModelLoader extends ClassLoader {
        private static final String BASE = "org.example.generated.HiddenBase";

        BrokenModelLoader() {
            super(AcIns34Test.class.getClassLoader());
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (!name.equals(BASE) && !name.equals(BROKEN)) {
                throw new ClassNotFoundException(name);
            }
            ClassWriter writer = new ClassWriter(0);
            writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null,
                    name.equals(BASE) ? "java/lang/Object" : BASE.replace('.', '/'), null);
            if (name.equals(BROKEN)) {
                writer.visitAnnotation("Lcom/rey/modelquery/annotations/QueryModel;", false).visitEnd();
            }
            writer.visitEnd();
            byte[] bytes = writer.toByteArray();
            return defineClass(name, bytes, 0, bytes.length);
        }

        @Override
        public URL getResource(String name) {
            return name.startsWith("org/example/generated/") ? null : super.getResource(name);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            return name.startsWith("org/example/generated/") ? null : super.getResourceAsStream(name);
        }
    }
}
