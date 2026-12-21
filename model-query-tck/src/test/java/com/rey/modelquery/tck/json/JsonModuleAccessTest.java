package com.rey.modelquery.tck.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.processor.ModelQueryProcessor;
import java.io.File;
import java.lang.module.ModuleFinder;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JsonModuleAccessTest {
    @Test
    void ac_jsn_07_external_binding_needs_private_access_only_for_setter_only_models(@TempDir Path dir)
            throws Exception {
        check(dir.resolve("closed"), false, false);
        check(dir.resolve("open"), true, false);
        check(dir.resolve("getter"), false, true);
    }

    @SuppressWarnings("unchecked")
    private static void check(Path dir, boolean open, boolean getter) throws Exception {
        var models = Files.createDirectories(dir.resolve("models"));
        var binding = Files.createDirectories(dir.resolve("binding"));
        var descriptor = Files.writeString(dir.resolve("module-info.java"),
                "module library { exports books;" + (open ? " opens books;" : "") + " }");
        var book = Files.writeString(dir.resolve("Book.java"), """
                package books;
                import com.rey.modelquery.annotations.*;
                import com.rey.modelquery.core.SelectSet;
                public class Book {
                    @PrimaryKey private Long id;
                    @Selected private SelectSet<Book> picked;
                    public void setId(Long value) { id = value; }
                    public void setPicked(SelectSet<Book> value) { picked = value; }
                    %s
                }
                """.formatted(getter ? "public SelectSet<Book> getPicked() { return picked; }" : ""));
        var javac = ToolProvider.getSystemJavaCompiler();
        var cp = System.getProperty("java.class.path");
        assertThat(javac.run(null, null, null, "-proc:none", "-classpath", cp, "-d", models.toString(),
                "--add-reads", "library=ALL-UNNAMED", descriptor.toString(), book.toString())).isZero();
        var source = Files.writeString(dir.resolve("Models.java"), """
                package binding;
                import com.rey.modelquery.annotations.BindQueryModel;
                import jakarta.persistence.*;
                @Entity class BookEntity { @Id Long id; }
                @BindQueryModel(model = books.Book.class, root = BookEntity.class)
                class Models {}
                """);
        assertThat(javac.run(null, null, null, "-classpath", models + File.pathSeparator + cp,
                "-processor", ModelQueryProcessor.class.getName(), "-d", binding.toString(),
                source.toString())).isZero();

        var parent = ModuleLayer.boot();
        var config = parent.configuration().resolve(ModuleFinder.of(models), ModuleFinder.of(), Set.of("library"));
        var controller = ModuleLayer.defineModulesWithOneLoader(config, java.util.List.of(parent),
                JsonModuleAccessTest.class.getClassLoader());
        var layer = controller.layer();
        controller.addReads(layer.findModule("library").orElseThrow(), SelectSet.class.getModule());
        var loader = layer.findLoader("library");
        try (var child = new URLClassLoader(new URL[] {binding.toUri().toURL()}, loader)) {
            var type = loader.loadClass("books.Book");
            var row = type.getConstructor().newInstance();
            var picked = SelectSet.of();
            type.getMethod("setPicked", SelectSet.class).invoke(row, picked);
            var fields = child.loadClass("binding.QBook").getMethod("fields").invoke(null);
            var index = (FieldIndex<Object>) fields;
            if (open || getter) {
                assertThat(index.selectedIn(row).orElseThrow()).isSameAs(picked);
            } else {
                assertThatThrownBy(() -> index.selectedIn(row)).isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("Book").hasMessageContaining("picked")
                        .hasCauseInstanceOf(IllegalAccessException.class);
            }
        }
    }
}
