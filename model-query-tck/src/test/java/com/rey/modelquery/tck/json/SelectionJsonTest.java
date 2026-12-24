package com.rey.modelquery.tck.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIdentityInfo;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIncludeProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonTypeId;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.annotation.ObjectIdGenerators;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.Selected;
import com.rey.modelquery.core.ChildQuery;
import com.rey.modelquery.core.Enricher;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.JoinField;
import com.rey.modelquery.core.JoinScope;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.RowSelection;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.Row;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.jackson.ModelQueryJacksonModule;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.TaggedCardEntity;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

public class SelectionJsonTest {
    @QueryModel(root = TaggedCardEntity.class)
    public record Review(@PrimaryKey Long id, String name) {}

    @QueryModel(root = TaggedCardEntity.class)
    public record Author(@PrimaryKey Long id, String name,
            @Join(attribute = "holder") Optional<Review> editor,
            @Child(foreignKey = "holder.id") List<Review> reviews,
            @Child(correlated = true) List<Review> later,
            @Child(through = "tags") List<String> tags,
            @Child(through = "labels") Map<String, String> labels,
            @Selected SelectSet<Author> picked) {}

    @QueryModel(root = TaggedCardEntity.class)
    public record Book(@PrimaryKey Long id, @JsonProperty("title") String name,
            @Join(attribute = "holder") Optional<Author> author,
            @Child(foreignKey = "id") List<Author> reviews,
            @Selected SelectSet<Book> selection) {}

    @QueryModel(root = TaggedCardEntity.class)
    public record Pair(@PrimaryKey Long id, @Join Optional<Review> holder,
            @Join(attribute = "holder") Optional<Review> other, @Selected SelectSet<Pair> picked) {}

    @QueryModel(root = TaggedCardEntity.class)
    public static class Cover {
        static final AtomicInteger READS = new AtomicInteger();
        @PrimaryKey private Long id;
        private String name = "initial";
        @Selected private SelectSet<Cover> picked;

        public Long getId() { return id; }
        public void setId(Long value) { id = value; }
        public String getName() { READS.incrementAndGet(); return name; }
        public void setName(String value) { name = value; }
        public void setPicked(SelectSet<Cover> value) { picked = value; }
        public String getDerived() { return getName(); }
    }

    interface HideDerived {
        @JsonIgnore String getDerived();
    }

    static ObjectMapper mapper() {
        return new ObjectMapper().registerModule(new Jdk8Module()).registerModule(ModelQueryJacksonModule.builder()
                .model(QBook.fields()).model(QAuthor.fields()).model(QPair.fields()).model(QCover.fields()).build());
    }

    static void execute(Consumer<ModelQueryExecutor<TaggedCardEntity>> action) {
        var data = JoinTestSupport.dataSource(TckDatabases.get(TckTarget.h2()));
        try (var sessions = JoinTestSupport.sessionFactory(data)) {
            sessions.inSession(em -> action.accept(ModelQueryExecutor.create(em, TaggedCardEntity.class,
                    ModelQueryConfig.defaults())));
        }
    }

    private static Book book(SelectSet<Book> fields, Author author) {
        return new Book(1L, null, Optional.ofNullable(author), List.of(), fields);
    }

    private static Author author(SelectSet<Author> fields) {
        return new Author(2L, null, Optional.of(new Review(3L, "hidden")), List.of(), List.of(),
                List.of(), Map.of(), fields);
    }

    static class Flags {
        static int reads;
        boolean active;
        boolean isActive;
        public boolean isActive() { reads++; return active; }
    }

    @Test
    void ac_jsn_01_selected_null_uses_wire_name_and_omitted_class_initializer_stays_hidden() throws Exception {
        var json = mapper().addMixIn(Cover.class, HideDerived.class);
        assertThat(json.writeValueAsString(book(SelectSet.of(QBook.NAME), null))).isEqualTo("{\"title\":null}");
        execute(executor -> {
            var cover = executor.one(QCover.query().select(SelectSet.of(QCover.ID)).build(), 1L).orElseThrow();
            assertThat(json.valueToTree(cover).toString()).isEqualTo("{\"id\":1}");
        });
        var invalid = new ObjectMapper().registerModule(ModelQueryJacksonModule.builder()
                .model(FieldIndex.builder(Flags.class)
                        .selected("picked", row -> SelectSet.of()).build()).build());
        assertThatThrownBy(() -> invalid.getSerializerProviderInstance().findValueSerializer(Flags.class))
                .isInstanceOf(JsonMappingException.class)
                .hasMessageContaining("Flags.isActive").hasMessageContaining("ambiguous");
        assertThat(Flags.reads).isZero();
    }

    @Test
    void ac_jsn_02_each_join_requires_its_key_and_passes_selected_nulls() throws Exception {
        var json = mapper();
        var keys = SelectSet.of(QBook.AUTHOR_ID, QBook.AUTHOR_NAME);
        assertThat(json.writeValueAsString(book(keys, null))).isEqualTo("{\"author\":null}");
        var nested = author(QAuthor.ALL.with(QAuthor.EDITOR_ID));
        assertThat(json.writeValueAsString(book(SelectSet.of(QBook.AUTHOR_NAME), nested))).isEqualTo("{}");
        assertThat(json.valueToTree(book(keys, nested)).at("/author").size()).isEqualTo(2);
        assertThat(json.valueToTree(book(keys, nested)).at("/author/name").isNull()).isTrue();
        assertThat(json.valueToTree(book(keys, nested)).at("/author/editor").isMissingNode()).isTrue();
        var deep = keys.with(QBook.AUTHOR_EDITOR_ID);
        assertThat(json.valueToTree(book(deep, nested)).at("/author/editor").toString()).isEqualTo("{\"id\":3}");
        assertThat(json.valueToTree(book(deep, author(SelectSet.of(QAuthor.ID)))).at("/author").toString())
                .isEqualTo("{\"id\":2}");
    }

    @Test
    void ac_jsn_03_children_follow_marks_including_empty_results() {
        var json = mapper();
        execute(executor -> {
            var reviews = FetchPlan.of(QReview.ALL);
            var plan = FetchPlan.of(SelectSet.of(QAuthor.ID)).child(QAuthor.REVIEWS, reviews)
                    .child(QAuthor.LATER, reviews, (f, outer) -> f.compare(QReview.ID, Op.GT,
                            outer.column(QAuthor.ID)), ChildQuery::unbounded)
                    .values(QAuthor.TAGS).map(QAuthor.LABELS);
            var row = executor.one(QAuthor.query().fetch(plan).build(), 5L).orElseThrow();
            JsonNode loaded = json.valueToTree(row);
            assertThat(loaded.toString()).isEqualTo("{\"id\":5,\"reviews\":[],\"later\":[],\"tags\":[],\"labels\":{}}");
            var copy = QAuthor.REVIEWS.with(row, List.of(new Review(6L, "plain")));
            assertThat(json.valueToTree(copy).at("/reviews/0/name").asText()).isEqualTo("plain");
            assertThat(json.valueToTree(author(SelectSet.of(QAuthor.ID))).toString()).isEqualTo("{\"id\":2}");
        });
    }

    @Test
    void ac_jsn_03_unknown_marks_retain_the_load_failure() {
        var fields = QBook.ALL.selectedIn(new Row() {
            public <T> T get(SelectField<?, T> field) { throw new AssertionError(); }
            public Object raw(SelectField<?, ?> field) { throw new AssertionError(); }
            public boolean isSelected(SelectField<?, ?> field) { return true; }
            public Row scoped(JoinScope scope) { throw new AssertionError(); }
        });
        assertThatThrownBy(() -> mapper().writeValueAsString(book(fields, null)))
                .isInstanceOf(JsonMappingException.class).hasCauseInstanceOf(IllegalStateException.class)
                .hasMessageContaining("reviews");
    }

    @Test
    void ac_jsn_04_same_type_joins_and_same_named_child_loads_have_separate_scopes() {
        var json = mapper();
        var review = Optional.of(new Review(7L, "visible"));
        var pair = new Pair(1L, review, review, SelectSet.of(QPair.HOLDER_ID, QPair.OTHER_ID, QPair.OTHER_NAME));
        JsonNode tree = json.valueToTree(pair);
        assertThat(tree.at("/holder").toString()).isEqualTo("{\"id\":7}");
        assertThat(tree.at("/other/name").asText()).isEqualTo("visible");
        execute(executor -> {
            var plan = FetchPlan.of(SelectSet.of(QBook.ID))
                    .join(QBook.AUTHOR_JOIN, FetchPlan.of(SelectSet.of(QAuthor.NAME)))
                    .child(QBook.REVIEWS, FetchPlan.of(SelectSet.of(QAuthor.ID)));
            var row = executor.one(QBook.query().fetch(plan).build(), 3L).orElseThrow();
            JsonNode result = json.valueToTree(row);
            assertThat(result.at("/author/id").isNumber()).isTrue();
            assertThat(result.at("/author/name").isTextual()).isTrue();
            assertThat(result.at("/author/reviews").isMissingNode()).isTrue();
            assertThat(result.at("/reviews").toString()).isEqualTo("[{\"id\":3}]");
            var nested = FetchPlan.of(SelectSet.of(QAuthor.ID)).child(QAuthor.REVIEWS, FetchPlan.of(QReview.ALL));
            var joined = FetchPlan.of(SelectSet.of(QBook.ID)).join(QBook.AUTHOR_JOIN, nested);
            var loaded = executor.one(QBook.query().fetch(joined).build(), 3L).orElseThrow();
            JsonNode inverse = json.valueToTree(loaded);
            assertThat(inverse.at("/author/reviews").isArray()).isTrue();
            assertThat(inverse.at("/reviews").isMissingNode()).isTrue();
        });
    }

    @Test
    void ac_jsn_05_copies_keep_only_original_marks_and_enrichers_do_not_create_them() {
        var json = mapper();
        assertThat(json.valueToTree(author(SelectSet.of())).toString()).isEqualTo("{}");
        assertThatThrownBy(() -> json.writeValueAsString(author(null))).isInstanceOf(JsonMappingException.class)
                .hasMessageContaining("Author.picked");
        execute(executor -> {
            var id = SelectSet.of(QAuthor.ID);
            var query = QAuthor.query().fetch(FetchPlan.of(id).values(QAuthor.TAGS)).finisher(row -> {
                assertThat(row.picked().loaded(QAuthor.TAGS)).isTrue();
                return new Author(row.id(), row.name(), row.editor(), row.reviews(), row.later(), row.tags(),
                        row.labels(), row.picked());
            }).build();
            var result = executor.one(query, 1L).orElseThrow();
            assertThat(json.valueToTree(result).has("tags")).isTrue();
            var marked = result.picked();
            for (var rebuilt : List.of(id, marked.with(QAuthor.NAME), marked.without(QAuthor.ID))) {
                assertThat(json.valueToTree(author(rebuilt)).has("tags")).isFalse();
            }
            var plan = FetchPlan.of(id).enrich(Enricher.of(page -> page.stream()
                    .map(row -> QAuthor.TAGS.with(row, List.of("manual"))).toList()));
            var filled = executor.one(QAuthor.query().fetch(plan).build(), 1L).orElseThrow();
            assertThat(filled.tags()).containsExactly("manual");
            assertThat(json.valueToTree(filled).has("tags")).isFalse();
        });
    }

    interface PublicView {}

    interface Wire {
        @JsonProperty("number")
        @com.fasterxml.jackson.annotation.JsonView(PublicView.class)
        @com.fasterxml.jackson.databind.annotation.JsonSerialize(
                using = com.fasterxml.jackson.databind.ser.std.ToStringSerializer.class)
        Long id();

        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        String name();
    }

    @Test
    void ac_jsn_01_mixins_views_inclusion_and_value_serializers_keep_their_effect() throws Exception {
        var json = mapper().addMixIn(Author.class, Wire.class);
        var row = author(QAuthor.ALL);
        assertThat(json.writerWithView(PublicView.class).writeValueAsString(row)).isEqualTo("{\"number\":\"2\"}");
        assertThat(json.writerWithView(Wire.class).writeValueAsString(row)).isEqualTo("{}");
        var narrowed = new ObjectMapper().registerModule(ModelQueryJacksonModule.builder()
                .model(QCover.fields().only(List.of("id"))).build());
        assertThatThrownBy(() -> narrowed.writeValueAsString(new Cover())).isInstanceOf(JsonMappingException.class)
                .hasMessageContaining("Cover.name").hasMessageContaining("unresolved");
    }

    @Test
    void ac_jsn_09_a_joined_model_with_a_null_set_is_refused_naming_model_and_path() {
        var json = mapper();
        var keys = SelectSet.of(QBook.AUTHOR_ID, QBook.AUTHOR_NAME);
        assertThatThrownBy(() -> json.writeValueAsString(book(keys, author(null))))
                .isInstanceOf(JsonMappingException.class)
                .hasMessageContaining("Author.picked: null @Selected set")
                .hasMessageContaining("Book[\"author\"]");
    }

    @JsonIncludeProperties("reviews")
    interface OnlyReviews {}

    record Cabinet(Author author, SelectSet<Cabinet> picked) {}

    @Test
    void ac_jsn_09_a_joined_model_with_a_child_and_no_selected_member_is_refused_before_its_child() {
        var table = TableField.<TaggedCardEntity, TaggedCardEntity>join(TableField.root(TaggedCardEntity.class),
                "holder", jakarta.persistence.criteria.JoinType.LEFT).named("author")
                .presentBy(com.rey.modelquery.core.PrimaryKey.of(QAuthor.ID));
        var id = QAuthor.ID.withTable(Cabinet.class, table);
        var bare = FieldIndex.builder(Author.class).select(QAuthor.ID).child(QAuthor.REVIEWS).build();
        var fields = FieldIndex.builder(Cabinet.class).select(id).nestedIndex("author", () -> bare)
                .selected("picked", Cabinet::picked).build();
        var json = new ObjectMapper().registerModule(ModelQueryJacksonModule.builder().model(fields).build())
                .addMixIn(Author.class, OnlyReviews.class);
        assertThatThrownBy(() -> json.writeValueAsString(new Cabinet(author(null), SelectSet.of(id))))
                .isInstanceOf(JsonMappingException.class)
                .hasMessageContaining("Author.reviews: child requires @Selected");
    }

    record Edition(Review review, SelectSet<Edition> picked) {}

    @Test
    void ac_jsn_02_partial_composite_key_on_a_copy_hides_the_join() {
        var table = TableField.<TaggedCardEntity, TaggedCardEntity>join(TableField.root(TaggedCardEntity.class),
                "holder", jakarta.persistence.criteria.JoinType.LEFT).named("review")
                .presentBy(com.rey.modelquery.core.PrimaryKey.composite(QReview.ID, QReview.NAME));
        var id = QReview.ID.withTable(Edition.class, table);
        var name = QReview.NAME.withTable(Edition.class, table);
        var fields = FieldIndex.builder(Edition.class).select(id, name).nestedIndex("review", QReview::fields)
                .selected("picked", Edition::picked).build();
        var json = new ObjectMapper().registerModule(ModelQueryJacksonModule.builder().model(fields).build());
        var full = new Edition(new Review(1L, "one"), SelectSet.of(id, name));
        assertThat(json.valueToTree(full).at("/review/name").asText()).isEqualTo("one");
        var partial = new Edition(full.review(), full.picked().without(name));
        assertThat(json.valueToTree(partial).toString()).isEqualTo("{}");
    }

    record Alias(String name, TableField<?, ?> table) implements JoinField<Book, Author> {
        public Class<Book> model() { return Book.class; }
        public Optional<Author> get(Book value) { return value.author(); }
        public Book with(Book value, Author nested) {
            return new Book(value.id(), value.name(), Optional.ofNullable(nested), value.reviews(), value.selection());
        }
    }

    @Test
    void ac_jsn_03_conflicting_unnamed_loads_keep_mq1703_as_the_cause() {
        var table = TableField.<TaggedCardEntity, TaggedCardEntity>join(TableField.root(TaggedCardEntity.class),
                "holder", jakarta.persistence.criteria.JoinType.LEFT);
        var nested = FetchPlan.of(SelectSet.of(QAuthor.ID));
        var plan = FetchPlan.of(SelectSet.of(QBook.ID)).join(new Alias("first", table), nested)
                .join(new Alias("second", table), nested.values(QAuthor.TAGS));
        var data = JoinTestSupport.dataSource(TckDatabases.get(TckTarget.h2()));
        Row row;
        try (var sessions = JoinTestSupport.sessionFactory(data); var session = sessions.openSession()) {
            var tuple = session.createQuery("select c.id as id from TaggedCardEntity c where c.id = 1",
                    jakarta.persistence.Tuple.class).getSingleResult();
            row = RowSelection.of(List.of(QAuthor.ID.withTable(Book.class, table))).withPlan(plan).row(tuple);
        }
        var ambiguous = author(QAuthor.ALL.selectedIn(row.scoped(table)));
        assertThatThrownBy(() -> mapper().writeValueAsString(ambiguous)).isInstanceOf(JsonMappingException.class)
                .hasCauseInstanceOf(ModelQueryDefinitionException.class).hasMessageContaining("MQ1703");
    }

    @Test
    void ac_jsn_08_concurrent_rows_after_a_failed_nested_write() {
        var json = mapper();
        var key = SelectSet.of(QBook.AUTHOR_ID);
        assertThatThrownBy(() -> json.writeValueAsString(book(key, author(null))))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("Author.picked");
        var visible = book(key, author(SelectSet.of(QAuthor.ID)));
        var hidden = book(SelectSet.of(QBook.ID), visible.author().orElseThrow());
        IntStream.range(0, 256).parallel().forEach(i -> {
            boolean even = i % 2 == 0;
            assertThat(json.valueToTree(even ? visible : hidden).toString())
                    .isEqualTo(even ? "{\"author\":{\"id\":2}}" : "{\"id\":1}");
        });
    }

    @QueryModel(root = TaggedCardEntity.class)
    public static class Publisher {
        @PrimaryKey private Long id = 8L;
        @com.rey.modelquery.annotations.Column(attribute = "name") private String url;
        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String extra() { return "ordinary"; }
        public void setUrl(String url) { this.url = url; }
        @JsonProperty("site") public String getURL() { throw new AssertionError("excluded"); }
    }

    static class Branch extends Publisher {}
    static class Extended extends Publisher {
        public String getExtra() { throw new AssertionError("subtype read"); }
    }
    static class Regional extends Extended {}

    @QueryModel(root = TaggedCardEntity.class)
    public record Imprint(@PrimaryKey Long id, @Join Optional<Publisher> holder,
            @Selected SelectSet<Imprint> chosen) {}

    @Test
    void ac_jsn_08_join_subtypes_cannot_add_properties_even_through_an_intermediate_class() throws Exception {
        var json = new ObjectMapper().registerModule(new Jdk8Module()).registerModule(
                ModelQueryJacksonModule.builder().model(QImprint.fields()).build());
        var fields = SelectSet.of(QImprint.HOLDER_ID);
        var branch = new Imprint(1L, Optional.of(new Branch()), fields);
        assertThatThrownBy(() -> json.writeValueAsString(branch)).isInstanceOf(JsonMappingException.class)
                .hasMessageContaining("Publisher")
                .hasMessageContaining("holder").hasMessageContaining("Branch");
        var invalid = new Imprint(1L, Optional.of(new Regional()), fields);
        assertThatThrownBy(() -> json.writeValueAsString(invalid)).isInstanceOf(JsonMappingException.class)
                .hasMessageContaining("Publisher")
                .hasMessageContaining("Regional");
    }

    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    interface ArrayShape {}

    @JsonIdentityInfo(generator = ObjectIdGenerators.PropertyGenerator.class, property = "id")
    interface Identity {}

    interface Flatten {
        @JsonUnwrapped Optional<Review> editor();
    }

    interface Any {
        @JsonAnyGetter Map<String, String> labels();
    }

    interface Type {
        @JsonTypeId Long id();
    }

    interface Value {
        @JsonValue Long id();
    }

    @Test
    void ac_jsn_08_rejects_bypasses_and_preserves_json_value() throws Exception {
        var model = author(SelectSet.of());
        Map<Class<?>, String> invalid = Map.of(ArrayShape.class, "array shape", Identity.class, "id",
                Flatten.class, "editor", Any.class, "labels", Type.class, "id");
        invalid.forEach((mixin, property) -> {
            var json = mapper().addMixIn(Author.class, mixin);
            assertThatThrownBy(() -> json.writeValueAsString(model)).as(mixin.getName())
                    .isInstanceOf(JsonMappingException.class).hasMessageContaining("Author")
                    .hasMessageContaining(property);
        });
        assertThat(mapper().addMixIn(Author.class, Value.class).writeValueAsString(model)).isEqualTo("2");
    }

    record Envelope(@JsonFormat(shape = JsonFormat.Shape.ARRAY)
            @com.fasterxml.jackson.annotation.JsonIgnoreProperties("picked") Author author) {}

    @Test
    void ac_jsn_08_contextual_array_after_ignores_is_refused() {
        assertThatThrownBy(() -> mapper().writeValueAsString(new Envelope(author(SelectSet.of(QAuthor.ID)))))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("array shape");
    }

    private static ObjectMapper imprintMapper() {
        return new ObjectMapper().registerModule(new Jdk8Module()).registerModule(
                ModelQueryJacksonModule.builder().model(QImprint.fields()).build());
    }

    private static Imprint imprint(Publisher publisher) {
        return new Imprint(1L, Optional.of(publisher), SelectSet.of(QImprint.HOLDER_ID));
    }

    abstract static class Parent {
        public Optional<Publisher> getHolder() { return ((Inherited) this).holder; }
    }

    @QueryModel(root = TaggedCardEntity.class)
    public static class Inherited extends Parent {
        @PrimaryKey private Long id;
        @Join private Optional<Publisher> holder;
        @Selected private SelectSet<Inherited> picked;

        public void setId(Long id) { this.id = id; }
        public void setHolder(Optional<Publisher> holder) { this.holder = holder; }
        public void setPicked(SelectSet<Inherited> picked) { this.picked = picked; }
    }

    @Test
    void ac_jsn_04_inherited_getter_keeps_declared_edge() throws Exception {
        var json = new ObjectMapper().registerModule(new Jdk8Module()).registerModule(
                ModelQueryJacksonModule.builder()
                .model(QInherited.fields()).build());
        var row = new Inherited();
        row.setHolder(Optional.of(new Publisher()));
        row.setPicked(SelectSet.of(QInherited.HOLDER_ID));
        assertThat(json.writeValueAsString(row)).isEqualTo("{\"holder\":{\"id\":8}}");
    }

    static class Replacement extends Publisher {
        @Override @JsonIgnore public String getURL() { throw new AssertionError(); }
        @JsonProperty("site") public String getSecret() { throw new AssertionError("replacement read"); }
    }

    @Test
    void ac_jsn_08_replacement_getter_cannot_reuse_a_wire_name() {
        assertThatThrownBy(() -> imprintMapper().writeValueAsString(imprint(new Replacement())))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("Publisher")
                .hasMessageContaining("Replacement");
    }

    static class StaticBranch extends Extended {
        @Override public Long getId() { throw new AssertionError("early id read"); }
    }

    @Test
    void ac_jsn_08_static_typing_validates_the_actual_join_before_reads() {
        var json = com.fasterxml.jackson.databind.json.JsonMapper.builder()
                .enable(com.fasterxml.jackson.databind.MapperFeature.USE_STATIC_TYPING)
                .addModule(new Jdk8Module())
                .addModule(ModelQueryJacksonModule.builder().model(QImprint.fields()).build()).build();
        assertThatThrownBy(() -> json.writeValueAsString(imprint(new StaticBranch())))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("Publisher")
                .hasMessageContaining("StaticBranch");
    }

    static class TypedBranch extends Extended {
        @JsonTypeId public String getTag() { throw new AssertionError("early type id read"); }
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME)
    interface Typed {}

    @Test
    void ac_jsn_08_validates_the_join_before_polymorphic_type_ids() {
        var json = imprintMapper().addMixIn(Publisher.class, Typed.class);
        assertThatThrownBy(() -> json.writeValueAsString(imprint(new TypedBranch())))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("Publisher")
                .hasMessageContaining("TypedBranch");
    }

    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    static class ArrayCover extends Cover {}

    @Test
    void ac_jsn_08_unregistered_subclass_keeps_ordinary_root_serializer() throws Exception {
        var row = new ArrayCover();
        var ordinary = new ObjectMapper().writeValueAsString(row);
        assertThat(ordinary).startsWith("[");
        assertThat(mapper().writeValueAsString(row)).isEqualTo(ordinary);
    }

    @QueryModel(root = TaggedCardEntity.class)
    public static class Renamed {
        @PrimaryKey private Long id;
        @Join private Optional<Publisher> holder;
        @Join(attribute = "holder") private Optional<Publisher> other;
        @Selected private SelectSet<Renamed> picked;

        public void setId(Long id) { this.id = id; }
        public void setHolder(Optional<Publisher> holder) { this.holder = holder; }
        public void setOther(Optional<Publisher> other) { this.other = other; }
        public void setPicked(SelectSet<Renamed> picked) { this.picked = picked; }
        @JsonProperty("other") public Optional<Publisher> getHolder() { return holder; }
        @JsonProperty("second") public Optional<Publisher> getOther() { return other; }
    }

    @Test
    void ac_jsn_01_contextual_names_are_java_names_before_renaming() throws Exception {
        var json = new ObjectMapper().registerModule(new Jdk8Module()).registerModule(
                ModelQueryJacksonModule.builder()
                .model(QRenamed.fields()).build());
        var row = new Renamed();
        row.setHolder(Optional.of(new Publisher()));
        row.setOther(Optional.of(new Publisher()));
        row.setPicked(SelectSet.of(QRenamed.HOLDER_ID));
        assertThat(json.writeValueAsString(row)).isEqualTo("{\"other\":{\"id\":8}}");
    }

    @Test
    void ac_jsn_08_missing_nested_column_is_named_during_construction() {
        var narrowed = QPair.fields().only(List.of("id", "holder.id", "other.id"));
        var json = new ObjectMapper().registerModule(new Jdk8Module()).registerModule(
                ModelQueryJacksonModule.builder().model(narrowed).build());
        assertThatThrownBy(() -> json.getSerializerProviderInstance().findValueSerializer(Pair.class))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("Pair.holder.name");
    }

    @QueryModel(root = TaggedCardEntity.class)
    public record Annotated(@PrimaryKey Long id, @Selected SelectSet<Annotated> picked) {
        @JsonAnyGetter public Map<String, String> metadata() { return Map.of("extra", "here"); }
    }

    @Test
    void ac_jsn_01_preserves_derived_any_getter() throws Exception {
        var json = new ObjectMapper().registerModule(new Jdk8Module()).registerModule(
                ModelQueryJacksonModule.builder()
                .model(QAnnotated.fields()).build());
        assertThat(json.writeValueAsString(new Annotated(1L, SelectSet.of()))).isEqualTo("{\"extra\":\"here\"}");
    }

    @QueryModel(root = TaggedCardEntity.class)
    public record CollectionOwner(@PrimaryKey Long id, @Child(foreignKey = "id") List<Author> reviews,
            @Selected SelectSet<CollectionOwner> picked) {}

    @Test
    void ac_jsn_04_discovers_selected_child_without_join_or_registration() {
        var json = new ObjectMapper().registerModule(new Jdk8Module()).registerModule(
                ModelQueryJacksonModule.builder().model(QCollectionOwner.fields()).build());
        execute(executor -> {
            var plan = FetchPlan.of(SelectSet.of(QCollectionOwner.ID))
                    .child(QCollectionOwner.REVIEWS, FetchPlan.of(SelectSet.of(QAuthor.ID)));
            var row = executor.one(QCollectionOwner.query().fetch(plan).build(), 3L).orElseThrow();
            assertThat(json.valueToTree(row).at("/reviews").toString()).isEqualTo("[{\"id\":3}]");
        });
    }

    @Test
    void ac_jsn_04_declared_join_wins_over_separately_indexed_subtype() throws Exception {
        var json = new ObjectMapper().registerModule(new Jdk8Module()).registerModule(ModelQueryJacksonModule.builder()
                .model(QImprint.fields())
                .model(FieldIndex.builder(Branch.class).selected("picked", row -> SelectSet.of()).build()).build());
        assertThatThrownBy(() -> json.writeValueAsString(imprint(new Branch())))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("Publisher")
                .hasMessageContaining("Branch");
    }

    @Test
    void ac_jsn_01_standard_naming_guards_acronyms() throws Exception {
        var json = com.fasterxml.jackson.databind.json.JsonMapper.builder()
                .enable(com.fasterxml.jackson.databind.MapperFeature.USE_STD_BEAN_NAMING)
                .addModule(new Jdk8Module())
                .addModule(ModelQueryJacksonModule.builder().model(QImprint.fields()).build())
                .build();
        assertThat(json.writeValueAsString(imprint(new Publisher()))).isEqualTo("{\"holder\":{\"id\":8}}");
    }

    static class AmbiguousUrl {
        private String URL;
        private String url;
        public String getURL() { throw new AssertionError("ambiguous getter"); }
    }

    @Test
    void ac_jsn_01_acronym_getter_must_match_only_one_model_field() {
        var json = new ObjectMapper().registerModule(ModelQueryJacksonModule.builder()
                .model(FieldIndex.builder(AmbiguousUrl.class)
                        .selected("picked", row -> SelectSet.of()).build()).build());
        assertThatThrownBy(() -> json.getSerializerProviderInstance().findValueSerializer(AmbiguousUrl.class))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("AmbiguousUrl.getURL")
                .hasMessageContaining("ambiguous").hasMessageContaining("url");
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME)
    interface UrlId {
        @JsonTypeId String getURL();
    }

    @Test
    void ac_jsn_08_acronym_type_id_is_refused_before_read() {
        var json = new ObjectMapper().registerModule(ModelQueryJacksonModule.builder()
                .model(QImprint.fields()).build()).addMixIn(Publisher.class, UrlId.class);
        assertThatThrownBy(() -> json.getSerializerProviderInstance().findValueSerializer(Imprint.class))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("getURL");
    }

    static class Promoted extends Publisher {
        @Override @JsonProperty public String extra() { throw new AssertionError("subtype read"); }
    }

    @Test
    void ac_jsn_08_override_becoming_a_property_is_refused() {
        assertThatThrownBy(() -> imprintMapper().writeValueAsString(imprint(new Promoted())))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("Publisher")
                .hasMessageContaining("Promoted");
    }

    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    static class Plain extends Publisher {
        @Override public String getURL() { return "plain"; }
    }

    @QueryModel(root = TaggedCardEntity.class)
    public record Shelf(@PrimaryKey Long id, @Join Optional<Publisher> holder,
            @Child(foreignKey = "id") List<Publisher> reviews, @Selected SelectSet<Shelf> picked) {}

    @Test
    void ac_jsn_04_unmarked_child_keeps_array_shape_even_when_also_a_join() {
        var json = new ObjectMapper().registerModule(new Jdk8Module()).registerModule(
                ModelQueryJacksonModule.builder().model(QShelf.fields()).build());
        execute(executor -> {
            var plan = FetchPlan.of(SelectSet.of(QShelf.ID))
                    .child(QShelf.REVIEWS, FetchPlan.of(SelectSet.of(QPublisher.ID)));
            var row = executor.one(QShelf.query().fetch(plan).build(), 3L).orElseThrow();
            JsonNode tree = json.valueToTree(QShelf.REVIEWS.with(row, List.of(new Plain())));
            assertThat(tree.at("/reviews/0").isArray()).isTrue();
            assertThat(tree.at("/reviews/0").toString()).contains("plain");
            var joined = new Shelf(3L, Optional.of(new Plain()), List.of(), SelectSet.of(QShelf.HOLDER_ID));
            assertThatThrownBy(() -> json.writeValueAsString(joined)).isInstanceOf(JsonMappingException.class)
                    .hasMessageContaining("Publisher").hasMessageContaining("Plain")
                    .hasMessageContaining("array shape");
        });
    }

    @Test
    void ac_jsn_04_narrowed_columns_retain_join_indexes() throws Exception {
        var narrowed = QPair.fields().only(List.of("id", "holder.id", "holder.name", "other.id", "other.name"));
        assertThat(narrowed.nestedIndex("holder")).isPresent();
        assertThat(narrowed.nestedIndex("other")).isPresent();
        var json = new ObjectMapper().registerModule(new Jdk8Module()).registerModule(
                ModelQueryJacksonModule.builder().model(narrowed).build());
        var review = Optional.of(new Review(7L, "hidden"));
        var pair = new Pair(1L, review, review, SelectSet.of(QPair.HOLDER_ID, QPair.OTHER_ID));
        assertThat(json.writeValueAsString(pair)).isEqualTo("{\"holder\":{\"id\":7},\"other\":{\"id\":7}}");
    }

    @QueryModel(root = TaggedCardEntity.class)
    public record Unmarked(@PrimaryKey Long id, @Child(foreignKey = "id") List<Review> reviews) {}

    @QueryModel(root = TaggedCardEntity.class)
    public record Container(@PrimaryKey Long id, @Join Optional<Unmarked> holder,
            @Selected SelectSet<Container> picked) {}

    @Test
    void ac_jsn_08_join_without_selection_cannot_control_children() {
        var json = new ObjectMapper().registerModule(ModelQueryJacksonModule.builder()
                .model(QContainer.fields()).build());
        assertThatThrownBy(() -> json.getSerializerProviderInstance().findValueSerializer(Container.class))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("Unmarked.reviews")
                .hasMessageContaining("child requires @Selected");
    }
}
