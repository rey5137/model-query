package com.rey.modelquery.tck.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.tck.json.SelectionJsonTest.Cover;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

public class JacksonIsolationTest {
    @Test
    void ac_jsn_07_each_line_alone_and_together() throws Exception {
        check(true, false);
        check(false, true);
        check(true, true);
    }

    private static void check(boolean two, boolean three) throws Exception {
        var roots = new ArrayList<>(List.<Class<?>>of(JacksonIsolationTest.class, SelectSet.class,
                com.rey.modelquery.annotations.Selected.class, com.rey.modelquery.jackson.internal.Selections.class,
                jakarta.persistence.Entity.class, com.fasterxml.jackson.annotation.JsonProperty.class));
        if (two) {
            roots.add(com.fasterxml.jackson.core.JsonFactory.class);
            roots.add(com.fasterxml.jackson.databind.ObjectMapper.class);
        }
        if (three) {
            roots.add(tools.jackson.core.JsonGenerator.class);
            roots.add(tools.jackson.databind.ObjectMapper.class);
        }
        var urls = roots.stream().map(c -> c.getProtectionDomain().getCodeSource().getLocation())
                .distinct().toArray(URL[]::new);
        try (var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            var probe = JacksonIsolationTest.class.getName();
            if (two) {
                assertThat(loader.loadClass(probe + "$Two").getMethod("write").invoke(null))
                        .isEqualTo("{\"derived\":\"initial\"}");
            } else {
                assertThatThrownBy(() -> loader.loadClass("com.fasterxml.jackson.databind.ObjectMapper"))
                        .isInstanceOf(ClassNotFoundException.class);
            }
            if (three) {
                assertThat(loader.loadClass(probe + "$Three").getMethod("write").invoke(null))
                        .isEqualTo("{\"derived\":\"initial\"}");
            } else {
                assertThatThrownBy(() -> loader.loadClass("tools.jackson.databind.ObjectMapper"))
                        .isInstanceOf(ClassNotFoundException.class);
            }
        }
    }

    private static Cover cover() {
        var row = new Cover();
        row.setPicked(SelectSet.of());
        return row;
    }

    // Separate classes keep verification of one probe from resolving the other line's module.
    public static class Two {
        public static String write() throws Exception {
            var module = com.rey.modelquery.jackson.ModelQueryJacksonModule.builder().model(QCover.fields()).build();
            return new com.fasterxml.jackson.databind.ObjectMapper().registerModule(module).writeValueAsString(cover());
        }
    }

    public static class Three {
        public static String write() {
            var module = com.rey.modelquery.jackson3.ModelQueryJacksonModule.builder().model(QCover.fields()).build();
            return tools.jackson.databind.json.JsonMapper.builder().addModule(module).build()
                    .writeValueAsString(cover());
        }
    }
}
