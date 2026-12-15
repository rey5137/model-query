package com.rey.modelquery.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.bytebuddy.jar.asm.ClassWriter;
import net.bytebuddy.jar.asm.Opcodes;
import org.junit.jupiter.api.Test;

/**
 * A loaded type whose superclass the agent can't read (a Groovy call site, whose loader defines its supertype without
 * serving its class file) is no seam: it loads unhooked and logs no hook failure.
 */
class UnresolvableSupertypeTest {
    private static final String HIDDEN = "org.example.generated.MetaMethodSite";
    private static final String CALL_SITE = "org.example.generated.List$toArray$4";

    @Test
    void a_type_with_an_unreadable_superclass_loads_without_a_hook_failure() throws Exception {
        List<LogRecord> warnings = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warnings.add(record);
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger logger = Logger.getLogger(ReadTransformer.class.getName());
        logger.addHandler(handler);
        try {
            Class<?> callSite = Class.forName(CALL_SITE, true, new CallSiteLoader());
            assertThat(callSite.getSuperclass().getName()).isEqualTo(HIDDEN);
        } finally {
            logger.removeHandler(handler);
        }
        assertThat(warnings).extracting(LogRecord::getMessage).noneMatch(m -> m.contains(CALL_SITE));
    }

    private static byte[] type(String name, String superName) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, superName, null);
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** Defines both types from bytes and serves neither class file, as Groovy's call-site loader does. */
    private static final class CallSiteLoader extends ClassLoader {
        private final Map<String, byte[]> types = Map.of(
                HIDDEN, type(HIDDEN, "java/lang/Object"),
                CALL_SITE, type(CALL_SITE, HIDDEN.replace('.', '/')));

        CallSiteLoader() {
            super(UnresolvableSupertypeTest.class.getClassLoader());
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = types.get(name);
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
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
