package com.rey.modelquery.sample.springboot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.Selected;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.sample.springboot.h2.BookEntity;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootVersion;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class JsonHttpTest {
    @QueryModel(root = BookEntity.class)
    public record Book(@PrimaryKey Long id, String title, @Selected SelectSet<Book> picked) {}

    record Other(Long id, String title) {}

    @RestController
    static class Books {
        @GetMapping("/book")
        Book book() {
            return new Book(7L, "hidden", SelectSet.of(QBook.ID));
        }

        @GetMapping("/other")
        Other other() {
            return new Other(7L, "visible");
        }
    }

    @Test
    void ac_jsn_07_boot_installs_the_module_on_its_http_mapper() throws Exception {
        // Boot 4 moved auto-configuration and switched the mapper and MVC converter together.
        boolean modern = SpringBootVersion.getVersion().startsWith("4.");
        String adapter = modern ? "jackson3" : "jackson";
        String auto = modern ? "jackson.autoconfigure" : "autoconfigure.jackson";
        String mapper = modern
                ? "tools.jackson.databind.json.JsonMapper" : "com.fasterxml.jackson.databind.ObjectMapper";
        String converter = modern ? "JacksonJsonHttpMessageConverter" : "MappingJackson2HttpMessageConverter";
        var type = Class.forName("com.rey.modelquery." + adapter + ".ModelQueryJacksonModule");
        var builder = type.getMethod("builder").invoke(null);
        builder.getClass().getMethod("model", FieldIndex.class).invoke(builder, QBook.fields());
        try (var context = new AnnotationConfigApplicationContext()) {
            var module = builder.getClass().getMethod("build").invoke(builder);
            context.getBeanFactory().registerSingleton("selection", module);
            context.register(Class.forName("org.springframework.boot." + auto + ".JacksonAutoConfiguration"));
            context.refresh();
            var json = Class.forName(mapper);
            var http = Class.forName("org.springframework.http.converter.json." + converter)
                    .getConstructor(json).newInstance(context.getBean(json));
            var mvc = MockMvcBuilders.standaloneSetup(new Books())
                    .setMessageConverters((HttpMessageConverter<?>) http).build();
            var book = mvc.perform(get("/book")).andExpect(status().isOk()).andReturn().getResponse();
            var other = mvc.perform(get("/other")).andExpect(status().isOk()).andReturn().getResponse();
            assertThat(book.getContentAsString()).isEqualTo("{\"id\":7}");
            assertThat(other.getContentAsString()).isEqualTo("{\"id\":7,\"title\":\"visible\"}");
        }
    }
}
