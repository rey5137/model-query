package com.rey.modelquery.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.bytebuddy.jar.asm.ClassWriter;
import net.bytebuddy.jar.asm.Opcodes;
import org.junit.jupiter.api.Test;

/**
 * A class whose class file can't be read (missing, malformed, or newer than the bundled ASM) leaves its generated
 * constants unaudited with one warning, and never fails the query being audited.
 */
class UnreadableClassFileTest {
    private static final String MALFORMED = "org.example.unreadable.QOrderView";
    private static final String MISSING = "org.example.unreadable.QLineView";

    @Test
    void a_malformed_class_file_yields_no_owners_and_warns_once() throws Exception {
        Class<?> type = Class.forName(MALFORMED, false,
                new ServingLoader(MALFORMED, () -> new ByteArrayInputStream(new byte[] {(byte) 0xCA, (byte) 0xFE})));
        List<String> warnings = warningsDuring(MALFORMED, () -> {
            assertThat(ModelProperties.staticOwners(type)).isEmpty();
            assertThat(ModelProperties.staticOwners(type)).isEmpty();
        });
        assertThat(warnings).hasSize(1).allMatch(m -> m.contains("cannot be read"));
    }

    @Test
    void a_missing_class_file_yields_no_owners_and_warns_once() throws Exception {
        Class<?> type = Class.forName(MISSING, false, new ServingLoader(MISSING, () -> null));
        List<String> warnings = warningsDuring(MISSING, () -> {
            assertThat(ModelProperties.staticOwners(type)).isEmpty();
            assertThat(ModelProperties.staticOwners(type)).isEmpty();
        });
        assertThat(warnings).hasSize(1).allMatch(m -> m.contains("not found"));
    }

    private static List<String> warningsDuring(String type, Runnable action) {
        List<String> warnings = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()
                        && record.getMessage().contains(type)) {
                    warnings.add(record.getMessage());
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger logger = Logger.getLogger(ModelProperties.class.getName());
        logger.addHandler(handler);
        try {
            action.run();
        } finally {
            logger.removeHandler(handler);
        }
        return warnings;
    }

    /** Defines {@code type} from valid bytes but serves its class file through {@code served}. */
    private static final class ServingLoader extends ClassLoader {
        private final String type;
        private final Supplier<InputStream> served;

        ServingLoader(String type, Supplier<InputStream> served) {
            super(UnreadableClassFileTest.class.getClassLoader());
            this.type = type;
            this.served = served;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (!name.equals(type)) {
                throw new ClassNotFoundException(name);
            }
            ClassWriter writer = new ClassWriter(0);
            writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, type.replace('.', '/'), null, "java/lang/Object", null);
            writer.visitEnd();
            byte[] bytes = writer.toByteArray();
            return defineClass(name, bytes, 0, bytes.length);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            return name.startsWith("org/example/unreadable/") ? served.get() : super.getResourceAsStream(name);
        }
    }
}
