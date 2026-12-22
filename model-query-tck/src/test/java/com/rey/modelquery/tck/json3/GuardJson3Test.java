package com.rey.modelquery.tck.json3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIdentityInfo;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonIncludeProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.annotation.ObjectIdGenerators;
import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Column;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.Selected;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.jackson3.ModelQueryJacksonModule;
import com.rey.modelquery.tck.col.SkuProductEntity;
import com.rey.modelquery.tck.col.TaggedCardEntity;
import com.rey.modelquery.tck.json3.SelectionJson3Test.Author;
import com.rey.modelquery.tck.json3.SelectionJson3Test.Book;
import com.rey.modelquery.tck.json3.SelectionJson3Test.Pair;
import com.rey.modelquery.tck.json3.SelectionJson3Test.Review;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.AnnotationIntrospector;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.ser.Serializers;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.exc.InvalidDefinitionException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationConfig;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.cfg.MapperBuilder;
import tools.jackson.databind.cfg.SerializerFactoryConfig;
import tools.jackson.databind.introspect.DefaultAccessorNamingStrategy;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.TypeSerializer;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.BeanPropertyWriter;
import tools.jackson.databind.ser.BeanSerializer;
import tools.jackson.databind.ser.BeanSerializerFactory;
import tools.jackson.databind.ser.ValueSerializerModifier;
import tools.jackson.databind.ser.bean.BeanSerializerBase;
import tools.jackson.databind.util.StdConverter;

public class GuardJson3Test {
    interface HasName {
        String getName();
    }

    public static class EmptyBase {}

    public static class Base extends EmptyBase {
        int reads;
        public Long getId() { reads++; return 7L; }
        public String getName() { reads++; return "secret"; }
    }

    @QueryModel(root = TaggedCardEntity.class)
    @JsonIgnoreProperties("secret")
    public static class Person extends Base implements HasName {
        @PrimaryKey private Long id;
        private String name;
        @Selected private SelectSet<Person> picked = SelectSet.of(QPerson.ID);
        public void setId(Long value) { id = value; }
        public void setName(String value) { name = value; }
        public void setPicked(SelectSet<Person> value) { picked = value; }
        public String readName() { return getName(); }
        public String getSecret() { reads++; return "secret"; }
    }

    @QueryModel(root = TaggedCardEntity.class)
    public record Directory(@PrimaryKey Long id, @Join Optional<Person> holder,
            @Child(foreignKey = "id") List<Person> people, @Selected SelectSet<Directory> picked) {
        Directory(Person person) {
            this(1L, Optional.of(person), List.of(), SelectSet.of(QDirectory.HOLDER_ID));
        }
    }

    @QueryModel(root = TaggedCardEntity.class)
    public static class Entry {
        @PrimaryKey private Long id;
        @Join private Optional<Person> holder;
        @Selected private SelectSet<Entry> picked = SelectSet.of(QEntry.HOLDER_ID);
        public void setId(Long value) { id = value; }
        public void setHolder(Optional<Person> value) { holder = value; }
        public void setPicked(SelectSet<Entry> value) { picked = value; }
        @com.fasterxml.jackson.annotation.JsonIgnore public Optional<Person> getHolder() { return holder; }
        @JsonProperty("holder") @JsonSerialize(as = Base.class)
        public Person isHolder() { return holder.orElseThrow(); }
    }

    private static ModelQueryJacksonModule module(FieldIndex<?> index) {
        return ModelQueryJacksonModule.builder().model(index).build();
    }

    private static ObjectMapper mapper(FieldIndex<?> index) {
        return JsonMapper.builder().addModule(module(index)).build();
    }

    interface View {
        @JsonSerialize(contentAs = Base.class) Optional<Person> holder();
        @JsonSerialize(contentAs = Base.class) List<Person> people();
    }

    @JsonSerialize(as = Base.class)
    interface AsBase {}

    private static void refused(ObjectMapper mapper, Object row, Person person, String path, Class<?> offending) {
        assertThatThrownBy(() -> mapper.writeValueAsString(row)).isInstanceOf(DatabindException.class)
                .hasMessageContaining("Person").hasMessageContaining(path).hasMessageContaining(offending.getName());
        assertThat(person.reads).isZero();
    }

    @Test
    void ac_jsn_08_optional_supertype() {
        var person = new Person();
        var json = mapper(QDirectory.fields()).rebuild().addMixIn(Directory.class, View.class).build();
        refused(json, new Directory(person), person, "holder", Base.class);
    }

    @Test
    void ac_jsn_08_getter_supertype() {
        var person = new Person();
        var row = new Entry();
        row.setHolder(Optional.of(person));
        refused(mapper(QEntry.fields()), row, person, "holder", Base.class);
    }

    private static void childRefused(Person person, ObjectMapper json, Class<?> offending) {
        SelectionJson3Test.execute(executor -> {
            var plan = FetchPlan.of(SelectSet.of(QDirectory.ID))
                    .child(QDirectory.PEOPLE, FetchPlan.of(SelectSet.of(QPerson.ID)));
            var row = executor.one(QDirectory.query().fetch(plan).build(), 3L).orElseThrow();
            refused(json, QDirectory.PEOPLE.with(row, List.of(person)), person, "people", offending);
        });
    }

    @Test
    void ac_jsn_08_child_supertype() {
        childRefused(new Person(), mapper(QDirectory.fields()).rebuild()
                .addMixIn(Directory.class, View.class).build(), Base.class);
    }

    @Test
    void ac_jsn_08_class_supertype_on_join() {
        var person = new Person();
        var json = mapper(QDirectory.fields()).rebuild().addMixIn(Person.class, AsBase.class).build();
        refused(json, new Directory(person), person, "holder", Base.class);
    }

    @Test
    void ac_jsn_08_class_supertype_on_root() {
        var person = new Person();
        refused(mapper(QPerson.fields()).rebuild().addMixIn(Person.class, AsBase.class).build(),
                    person, person, "Person", Base.class);
    }

    interface Rename {
        @JsonProperty("wire") String readName();
    }

    @Test
    void ac_jsn_01_custom_getter_prefix() throws Exception {
        for (boolean infer : List.of(true, false)) {
            var json = JsonMapper.builder().accessorNaming(new DefaultAccessorNamingStrategy.Provider()
                    .withGetterPrefix("read")).configure(MapperFeature.INFER_PROPERTY_MUTATORS, infer)
                    .addModule(module(QPerson.fields())).addMixIn(Person.class, Rename.class).build();
            var person = new Person();
            person.setPicked(SelectSet.of());
            assertThat(json.writeValueAsString(person)).isEqualTo("{}");
            assertThat(person.reads).isZero();
        }
    }

    static class More extends Person {
        @JsonAnyGetter public Map<String, String> metadata() { reads++; return Map.of("extra", "secret"); }
    }

    @Test
    void ac_jsn_08_subtype_any_getter() {
        var person = new More();
        refused(mapper(QDirectory.fields()), new Directory(person), person, "holder", More.class);
    }

    @JsonIgnoreProperties(value = "secret", allowGetters = true)
    static class Visible extends Person {}

    @Test
    void ac_jsn_08_subtype_enables_ignored_getter() {
        var person = new Visible();
        assertThat(new ObjectMapper().valueToTree(new Visible()).has("secret")).isTrue();
        var json = mapper(QDirectory.fields());
        refused(json, new Directory(person), person, "holder", Visible.class);
    }

    static class Copy extends Person {}

    @Test
    void ac_jsn_08_child_subtype() {
        childRefused(new Copy(), mapper(QDirectory.fields()), Copy.class);
    }

    private static ObjectMapper narrow() {
        return mapper(QPair.fields().only(List.of("id", "holder.id", "other.id")));
    }

    private static Pair pair() {
        return new Pair(1L, Optional.of(new Review(7L, "secret")), Optional.empty(), SelectSet.of(QPair.HOLDER_ID));
    }

    @JsonIgnoreProperties("name")
    interface IdOnly {}

    interface NarrowEdges {
        @JsonIgnoreProperties("name") Optional<Review> holder();
        @JsonIgnoreProperties("name") Optional<Review> other();
    }

    @Test
    void ac_jsn_08_ignored_nested_property() throws Exception {
        var json = narrow().rebuild().addMixIn(Review.class, IdOnly.class).build();
        assertThat(json.writeValueAsString(pair())).isEqualTo("{\"holder\":{\"id\":7}}");
    }

    @Test
    void ac_jsn_08_contextually_ignored_nested_property() throws Exception {
        var json = narrow().rebuild().addMixIn(Pair.class, NarrowEdges.class).build();
        assertThat(json.writeValueAsString(pair())).isEqualTo("{\"holder\":{\"id\":7}}");
    }

    @Test
    void ac_jsn_08_nested_value() throws Exception {
        var json = narrow().rebuild().addMixIn(Review.class, SelectionJson3Test.Value.class).build();
        assertThat(json.writeValueAsString(pair())).isEqualTo("{\"holder\":7}");
    }

    record Wrapped(@JsonUnwrapped Author author) {}
    record ViaValue(Author author) {
        @JsonValue @JsonIgnoreProperties("x") public Author value() { return author; }
    }

    private static Author empty() {
        return new Author(2L, "secret", Optional.empty(), List.of(), List.of(), List.of(), Map.of(), SelectSet.of());
    }

    @Test
    void ac_jsn_08_repeat_unwrapped_refusal() {
        var json = mapper(QAuthor.fields());
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> json.writeValueAsString(new Wrapped(empty())))
                    .isInstanceOf(DatabindException.class).hasMessageContaining("Unwrapped");
        }
    }

    @Test
    void ac_jsn_08_json_value_copy_keeps_guard() throws Exception {
        assertThat(mapper(QAuthor.fields()).writeValueAsString(new ViaValue(empty()))).isEqualTo("{}");
    }

    @Test
    void ac_jsn_08_serializer_copy_methods_are_overridden() throws Exception {
        var provider = mapper(QPerson.fields())._serializationContext();
        var gate = provider.findValueSerializer(Person.class).getClass();
        for (var type : List.of(ValueSerializer.class, BeanSerializerBase.class, BeanSerializer.class)) {
            for (var method : type.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) && !Modifier.isPrivate(method.getModifiers())
                        && ValueSerializer.class.isAssignableFrom(method.getReturnType())) {
                    assertThat(gate.getDeclaredMethod(method.getName(), method.getParameterTypes())).isNotNull();
                }
            }
        }
        // An annotated bean serializer is held by a forwarding gate until contextualisation.
        var claimed = mapper(QPerson.fields()).rebuild().addMixIn(Person.class, ClonedClass.class).build()
                ._serializationContext().findValueSerializer(Person.class).getClass();
        assertThat(claimed).isNotEqualTo(gate);
        for (var method : ValueSerializer.class.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers()) && !Modifier.isPrivate(method.getModifiers())
                    && ValueSerializer.class.isAssignableFrom(method.getReturnType())) {
                assertThat(claimed.getDeclaredMethod(method.getName(), method.getParameterTypes())).isNotNull();
            }
        }
    }

    @Test
    void ac_jsn_08_filter_and_object_id_copies_keep_guard() throws Exception {
        var json = mapper(QPerson.fields());
        var provider = json._serializationContext();
        var bean = (BeanSerializerBase) provider.findValueSerializer(Person.class);
        var person = new Person();
        person.setPicked(SelectSet.of());
        for (var copy : List.of(bean.withFilterId(null), bean.withObjectIdWriter(null))) {
            var output = new java.io.StringWriter();
            try (var generator = json.createGenerator(output)) {
                copy.serialize(person, generator, provider);
            }
            assertThat(output.toString()).isEqualTo("{}");
            assertThat(person.reads).isZero();
        }
    }

    static class Substitute extends BeanSerializer {
        Substitute(BeanSerializerBase bean) { super(bean); }
    }

    private static SimpleModule substitute() {
        return new SimpleModule().setSerializerModifier(new ValueSerializerModifier() {
            @Override
            public ValueSerializer<?> modifySerializer(SerializationConfig config, BeanDescription.Supplier bean,
                    ValueSerializer<?> serializer) {
                return bean.get().getBeanClass() == Person.class
                    ? new Substitute((BeanSerializerBase) serializer) : serializer;
            }
        });
    }

    @Test
    void ac_jsn_08_substituted_bean() {
        var substitute = substitute();
        var person = new Person();
        person.setPicked(SelectSet.of());
        refused(mapper(QPerson.fields()).rebuild().addModule(substitute).build(), person,
                    person, "Person", Substitute.class);
        refused(JsonMapper.builder().addModule(substitute).addModule(module(QPerson.fields())).build(),
                person, person, "Person", Substitute.class);
    }

    @Test
    void ac_jsn_08_class_converter_rejects_substituted_delegate_in_either_order() {
        var person = new Person();
        var reference = new Reference(person);
        for (var json : List.of(
                JsonMapper.builder().addModule(substitute()).addModule(module(QPerson.fields())).build(),
                JsonMapper.builder().addModule(module(QPerson.fields())).addModule(substitute()).build())) {
            refused(json, reference, person, "Person", Substitute.class);
        }
    }

    @Test
    void ac_jsn_08_invalid_nested_configuration_even_when_absent() throws Exception {
        var json = mapper(QBook.fields()).rebuild().addMixIn(Author.class, SelectionJson3Test.Any.class).build();
        var row = new Book(1L, null, Optional.empty(), List.of(), SelectSet.of());
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> json.writeValueAsString(row)).isInstanceOf(DatabindException.class)
                    .hasMessageContaining("Author.labels").hasMessageContaining("JsonAnyGetter");
        }
        assertThat(json.readTree(json.writeValueAsString(empty())).get("id").asLong()).isEqualTo(2);
    }

    private static final class Replacement extends SimpleModule {
        private AnnotationIntrospector chain;

        @Override
        public void setupModule(SetupContext context) {
            var builder = (MapperBuilder<?, ?>) context.getOwner();
            builder.serializerFactory(BeanSerializerFactory.instance);
            chain = builder.annotationIntrospector();
        }
    }

    @Test
    void ac_jsn_08_replaced_factory_preserves_registration() {
        var replacement = new Replacement();
        var builder = JsonMapper.builder().addModule(module(QPerson.fields())).addModule(replacement)
                .addModule(module(QAuthor.fields()));
        assertThatThrownBy(builder::build)
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("one builder");
        assertThat(builder.serializerFactory()).isSameAs(BeanSerializerFactory.instance)
                .extracting("_factoryConfig").isInstanceOfSatisfying(SerializerFactoryConfig.class,
                        config -> assertThat(config.serializerModifiers()).isEmpty());
        assertThat(builder.annotationIntrospector()).isSameAs(replacement.chain);

        // Jackson saves builder state before setup and skips the modules on the second build.
        var json = builder.build();
        var person = new Person();
        assertThatThrownBy(() -> json.writeValueAsString(person)).isInstanceOf(DatabindException.class)
                .hasMessageContaining("guard is not active").hasMessageContaining(Person.class.getName());
        assertThat(person.reads).isZero();
    }

    @Test
    void ac_jsn_07_unrelated_empty_supertype_keeps_plain_output() throws Exception {
        var replaced = JsonMapper.builder().addModule(module(QPerson.fields()))
                .addModule(new Replacement()).build();
        for (var json : List.of(JsonMapper.builder().build(), mapper(QPerson.fields()), replaced)) {
            var strict = json.writer().with(SerializationFeature.FAIL_ON_EMPTY_BEANS);
            for (var value : List.of(new Object(), new EmptyBase())) {
                assertThat(json.writeValueAsString(value)).isEqualTo("{}");
                assertThatThrownBy(() -> strict.writeValueAsString(value))
                        .isInstanceOf(InvalidDefinitionException.class);
            }
        }
        var person = new Person();
        var writer = replaced.writerFor(EmptyBase.class);
        assertThat(writer.writeValueAsString(person)).isEqualTo("{}");
        assertThatThrownBy(() -> writer.with(SerializationFeature.FAIL_ON_EMPTY_BEANS).writeValueAsString(person))
                .isInstanceOf(InvalidDefinitionException.class);
        assertThat(person.reads).isZero();
    }

    @Test
    void ac_jsn_08_disabled_annotations_lose_the_dropped_guard_check() throws Exception {
        var json = JsonMapper.builder().disable(MapperFeature.USE_ANNOTATIONS)
                .addModule(module(QPerson.fields()))
                .addModule(new Replacement()).build();
        var tree = json.readTree(json.writeValueAsString(new Person()));
        assertThat(tree.get("id").asLong()).isEqualTo(7);
        assertThat(tree.get("name").asString()).isEqualTo("secret");
        assertThat(tree.get("secret").asString()).isEqualTo("secret");
    }

    @Test
    void ac_jsn_08_failed_build_requires_a_fresh_builder() {
        var authors = module(QAuthor.fields());
        var builder = JsonMapper.builder().addModule(module(QPerson.fields())).addModule(authors);
        assertThatThrownBy(builder::build)
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("one builder");

        var retry = builder.build();
        assertThat(retry.writeValueAsString(new Person())).isEqualTo("{\"id\":7}");
        assertThat(retry.writeValueAsString(empty()))
                .isEqualTo(JsonMapper.builder().build().writeValueAsString(empty()));
        var fresh = JsonMapper.builder().addModule(authors).build();
        assertThat(fresh.writeValueAsString(empty())).isEqualTo("{}");
    }

    @Test
    void ac_jsn_08_disabled_annotations_do_not_hide_a_registration() {
        var builder = JsonMapper.builder().disable(MapperFeature.USE_ANNOTATIONS)
                .addModule(module(QPerson.fields())).addModule(new Replacement()).addModule(module(QAuthor.fields()));
        assertThatThrownBy(builder::build)
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("one builder");
        assertThat(builder.isEnabled(MapperFeature.USE_ANNOTATIONS)).isFalse();
    }

    @JsonIncludeProperties({"id", "name"})
    interface IdAndName {}

    @Test
    void ac_jsn_08_include_properties_can_hide_the_dropped_guard_check() {
        var guarded = JsonMapper.builder().addModule(module(QPerson.fields()))
                .addMixIn(Person.class, IdAndName.class).build();
        assertThat(guarded.writeValueAsString(new Person())).isEqualTo("{\"id\":7}");
        var json = guarded.rebuild().addModule(new Replacement()).build();
        var person = new Person();
        assertThat(json.writeValueAsString(person)).isEqualTo("{\"id\":7,\"name\":\"secret\"}");
        assertThat(person.reads).isEqualTo(2);
    }

    @Test
    void ac_jsn_08_replaced_factory_fails_closed() {
        var json = JsonMapper.builder().addModule(module(QPerson.fields())).addModule(new Replacement()).build();
        var person = new Person();
        assertThatThrownBy(() -> json.writeValueAsString(person)).isInstanceOf(DatabindException.class)
                .hasMessageContaining("guard is not active").hasMessageContaining(Person.class.getName());
        assertThat(person.reads).isZero();
    }

    @Test
    void ac_jsn_06_replaced_factory_checks_class_and_interface_views_before_reads() throws Exception {
        var json = JsonMapper.builder().addModule(module(QPerson.fields())).addModule(new Replacement()).build();
        for (var view : List.of(Base.class, HasName.class)) {
            var writer = json.writerFor(view);
            for (var person : List.of(new Person(), new Copy())) {
                assertThatThrownBy(() -> writer.writeValueAsString(person)).isInstanceOf(DatabindException.class)
                        .hasMessageContaining("guard is not active").hasMessageContaining(person.getClass().getName());
                assertThat(person.reads).isZero();
            }
        }
    }

    @Test
    void ac_jsn_07_unrelated_supertype_keeps_object_and_array_shape() throws Exception {
        var plain = JsonMapper.builder().build();
        var expectedObject = plain.writerFor(Base.class).writeValueAsString(new Base());
        var expectedArray = JsonMapper.builder().addMixIn(Base.class, ShortArray.class).build()
                .writerFor(Base.class).writeValueAsString(new Base());
        assertThat(plain.readTree(expectedObject).isObject()).isTrue();
        assertThat(plain.readTree(expectedArray).isArray()).isTrue();
        assertThat(plain.readTree(expectedArray).size()).isEqualTo(2);
        for (boolean replace : List.of(false, true)) {
            var object = JsonMapper.builder().addModule(module(QPerson.fields()));
            var array = JsonMapper.builder().addModule(module(QPerson.fields())).addMixIn(Base.class, ShortArray.class);
            if (replace) {
                object.addModule(new Replacement());
                array.addModule(new Replacement());
            }
            assertThat(object.build().writerFor(Base.class).writeValueAsString(new Base()))
                    .isEqualTo(expectedObject);
            assertThat(array.build().writerFor(Base.class).writeValueAsString(new Base()))
                    .isEqualTo(expectedArray);
        }
    }

    record Token(@JsonProperty("@modelQueryGuard") String token, int id) {}

    interface GuardName {
        @JsonProperty("@modelQueryGuard") Long getId();
    }

    static class WriterCopy extends BeanPropertyWriter {
        WriterCopy(BeanPropertyWriter writer) { super(writer); }
    }

    private static SimpleModule copyWriters() {
        return new SimpleModule().setSerializerModifier(new ValueSerializerModifier() {
            @Override
            public List<BeanPropertyWriter> changeProperties(SerializationConfig config, BeanDescription.Supplier bean,
                    List<BeanPropertyWriter> writers) {
                writers.replaceAll(WriterCopy::new);
                return writers;
            }
        });
    }

    @Test
    void ac_jsn_01_tripwire_name_keeps_real_writers_even_after_copy() throws Exception {
        for (boolean copy : List.of(false, true)) {
            var builder = JsonMapper.builder().addModule(module(QPerson.fields()))
                    .addMixIn(Person.class, GuardName.class);
            if (copy) {
                builder.addModule(copyWriters());
            }
            var json = builder.build();
            var person = new Person();
            assertThat(json.writeValueAsString(person)).isEqualTo("{\"@modelQueryGuard\":7}");
            assertThat(person.reads).isOne();
            person.setPicked(SelectSet.of());
            assertThat(json.writeValueAsString(person)).isEqualTo("{}");
            assertThat(person.reads).isOne();
            assertThat(json.writeValueAsString(new Token("retained", 7)))
                    .isEqualTo("{\"@modelQueryGuard\":\"retained\",\"id\":7}");
        }
    }

    @Test
    void ac_jsn_08_two_modules() {
        var first = module(QPerson.fields());
        var json = JsonMapper.builder().addModule(first).addModule(first).build();
        assertThat(json.writeValueAsString(new Person())).isEqualTo("{\"id\":7}");
        assertThatThrownBy(() -> JsonMapper.builder().addModule(first).addModule(module(QAuthor.fields())).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("one builder");
        assertThat(json.rebuild().build().writeValueAsString(new Person())).isEqualTo("{\"id\":7}");
        assertThat(json.rebuild().addModule(first).build().writeValueAsString(new Person())).isEqualTo("{\"id\":7}");
        assertThatThrownBy(() -> json.rebuild().addModule(module(QAuthor.fields())).build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("one builder");
    }

    @Test
    void ac_jsn_08_duplicate_index() {
        var builder = ModelQueryJacksonModule.builder().model(QPerson.fields());
        assertThatThrownBy(() -> builder.model(QPerson.fields())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Person");
    }

    @Test
    void ac_jsn_08_unmarked_root() {
        var builder = ModelQueryJacksonModule.builder().model(QReview.fields());
        assertThatThrownBy(builder::build).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Review").hasMessageContaining("@Selected");
    }

    static class Scalar extends Person {
        @JsonValue public String value() { return "custom"; }
    }

    @Test
    void ac_jsn_04_non_bean_subtype_keeps_output() throws Exception {
        var json = mapper(QDirectory.fields());
        assertThat(json.writeValueAsString(new Directory(new Scalar()))).isEqualTo("{\"holder\":\"custom\"}");
    }

    @Test
    void ac_jsn_04_static_exact_and_dynamic_list() throws Exception {
        var json = JsonMapper.builder().enable(MapperFeature.USE_STATIC_TYPING)
                .addModule(module(QDirectory.fields())).build();
        var person = new Person();
        assertThat(json.writeValueAsString(new Directory(person))).isEqualTo("{\"holder\":{\"id\":7}}");
        var dynamic = mapper(QPerson.fields());
        var list = dynamic.getTypeFactory().constructCollectionType(List.class, Base.class);
        List<Base> values = List.of(person);
        assertThatThrownBy(() -> dynamic.writerFor(list).writeValueAsString(values))
                .isInstanceOf(DatabindException.class).hasMessageContaining(Base.class.getName());
        assertThat(dynamic.writeValueAsString(values)).isEqualTo("[{\"id\":7}]");
    }

    interface Named {
        String getName();
    }

    @JsonSerialize(as = Named.class)
    static class Other extends Person implements Named {}

    @Test
    void ac_jsn_08_subtype_only_interface() {
        var person = new Other();
        refused(mapper(QDirectory.fields()), new Directory(person), person, "holder", Named.class);
        childRefused(new Other(), mapper(QDirectory.fields()), Named.class);
    }

    @QueryModel(root = TaggedCardEntity.class)
    public static class Labelled {
        @PrimaryKey private Long id;
        @Child(through = "labels") private Map<String, String> labels = Map.of("secret", "leak");
        @Selected private SelectSet<Labelled> picked = SelectSet.of();
        public void setId(Long value) { id = value; }
        public void setLabels(Map<String, String> value) { labels = value; }
        public void setPicked(SelectSet<Labelled> value) { picked = value; }
        public Long readId() { return id; }
        public Map<String, String> getLabels() { return labels; }
        @JsonAnyGetter public Map<String, String> readLabels() { reads++; return labels; }
        static int reads;
    }

    @Test
    void ac_jsn_08_custom_any_getter() {
        var json = JsonMapper.builder()
                .accessorNaming(new DefaultAccessorNamingStrategy.Provider().withGetterPrefix("read"))
                .addModule(module(QLabelled.fields())).build();
        Labelled.reads = 0;
        assertThatThrownBy(() -> json.writeValueAsString(new Labelled())).isInstanceOf(DatabindException.class)
                .hasMessageContaining("JsonAnyGetter");
        assertThat(Labelled.reads).isZero();
    }

    @QueryModel(root = TaggedCardEntity.class)
    public record Section(@PrimaryKey Long id, String name,
            @JsonIgnoreProperties("name") @Child(foreignKey = "id") List<Volume> volumes,
            @Selected SelectSet<Section> picked) {}

    @QueryModel(root = TaggedCardEntity.class)
    public record Volume(@PrimaryKey Long id, String name,
            @JsonIgnoreProperties("name") @Child(foreignKey = "id") List<Section> sections,
            @Selected SelectSet<Volume> picked) {}

    @Test
    void ac_jsn_08_mutually_contextual_roots() throws Exception {
        var json = tools.jackson.databind.json.JsonMapper.builder().addModule(ModelQueryJacksonModule.builder()
                .model(QSection.fields()).model(QVolume.fields()).build()).build();
        assertThat(json.writeValueAsString(new Section(1L, "a", List.of(), SelectSet.of()))).isEqualTo("{}");
        assertThat(json.writeValueAsString(new Volume(2L, "b", List.of(), SelectSet.of()))).isEqualTo("{}");
    }

    @QueryModel(root = TaggedCardEntity.class)
    public record Self(@PrimaryKey Long id,
            @JsonIdentityInfo(generator = ObjectIdGenerators.PropertyGenerator.class, property = "id")
            @Child(foreignKey = "id") List<Self> kids, @Selected SelectSet<Self> picked) {}

    @Test
    void ac_jsn_08_recursive_property_id() {
        var json = mapper(QSelf.fields());
        var row = new Self(1L, List.of(), SelectSet.of());
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> json.writeValueAsString(row)).isInstanceOf(DatabindException.class)
                    .hasMessageContaining("Self.id").hasMessageContaining("JsonIdentityInfo");
        }
    }

    @QueryModel(root = SkuProductEntity.class)
    public record Place(@PrimaryKey Long id, @Column(attribute = "name") String land,
            @Column(attribute = "sku") String island, @Selected SelectSet<Place> picked) {}

    @Test
    void ac_jsn_01_lowercase_record_component() throws Exception {
        var row = new Place(1L, "coast", "hidden", SelectSet.of(QPlace.LAND));
        assertThat(mapper(QPlace.fields()).writeValueAsString(row)).isEqualTo("{\"land\":\"coast\"}");
    }

    private static BeanSerializerBase plain() {
        try {
            return (BeanSerializerBase) new ObjectMapper()._serializationContext()
                    .findValueSerializer(Person.class);
        } catch (DatabindException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SimpleModule assignHolder() {
        var plain = plain();
        return new SimpleModule().setSerializerModifier(new ValueSerializerModifier() {
            @Override
            public List<BeanPropertyWriter> changeProperties(SerializationConfig config, BeanDescription.Supplier bean,
                    List<BeanPropertyWriter> writers) {
                if (bean.get().getBeanClass() == Entry.class) {
                    writers.stream().filter(writer -> writer.getName().equals("holder"))
                            .forEach(writer -> writer.assignSerializer((ValueSerializer) plain));
                }
                return writers;
            }
        });
    }

    @Test
    void ac_jsn_08_bean_serializer_assigned_to_an_edge() {
        var person = new Person();
        var row = new Entry();
        row.setHolder(Optional.of(person));
        refused(mapper(QEntry.fields()).rebuild().addModule(assignHolder()).build(), row,
                    person, "holder", plain().getClass());
        refused(JsonMapper.builder().addModule(assignHolder())
                .addModule(module(QEntry.fields())).build(), row, person, "holder", plain().getClass());
    }

    public static class Cloned extends BeanSerializer {
        public Cloned() { super(plain()); }
    }

    @JsonSerialize(using = Cloned.class)
    interface ClonedClass {}

    interface ClonedContent {
        @JsonSerialize(contentUsing = Cloned.class) Optional<Person> holder();
    }

    @Test
    void ac_jsn_08_annotated_bean_serializer() throws Exception {
        var root = new Person();
        root.setPicked(SelectSet.of());
        refused(mapper(QPerson.fields()).rebuild().addMixIn(Person.class, ClonedClass.class).build(),
                    root, root, "Person",
                Cloned.class);
        var joined = new Person();
        var json = mapper(QDirectory.fields()).rebuild().addMixIn(Person.class, ClonedClass.class).build();
        refused(json, new Directory(joined), joined, "holder", Cloned.class);
        var content = new Person();
        refused(mapper(QDirectory.fields()).rebuild().addMixIn(Directory.class, ClonedContent.class)
                    .build(), new Directory(content),
                content, "holder", Cloned.class);
        // An uncontrolled Person keeps the annotated serializer.
        assertThat(json.writeValueAsString(new Person())).isEqualTo("{\"id\":7,\"name\":\"secret\"}");
    }

    @QueryModel(root = TaggedCardEntity.class)
    public static class Stray {
        static final Base BASE = new Base();
        @PrimaryKey private Long id;
        @Join private Optional<Person> holder;
        @Selected private SelectSet<Stray> picked = SelectSet.of(QStray.HOLDER_ID);
        public void setId(Long value) { id = value; }
        public void setHolder(Optional<Person> value) { holder = value; }
        public void setPicked(SelectSet<Stray> value) { picked = value; }
        @JsonIgnore public Optional<Person> getHolder() { return holder; }
        @JsonProperty("holder") public Base isHolder() { return BASE; }
    }

    @Test
    void ac_jsn_08_incompatible_value_keeps_its_edge() {
        assertThatThrownBy(() -> mapper(QStray.fields()).writeValueAsString(new Stray()))
                .isInstanceOf(DatabindException.class).hasMessageContaining("Person.holder")
                .hasMessageContaining(Base.class.getName());
        assertThat(Stray.BASE.reads).isZero();
    }

    public static class Label {
        public String text = "converted";
    }

    static class ToLabel extends StdConverter<Person, Label> {
        @Override
        public Label convert(Person value) { return new Label(); }
    }

    interface Converted {
        @JsonSerialize(contentConverter = ToLabel.class) Optional<Person> holder();
    }

    @Test
    void ac_jsn_04_converted_edge_owns_its_output() throws Exception {
        var person = new Person();
        var json = mapper(QDirectory.fields()).rebuild().addMixIn(Directory.class, Converted.class).build();
        assertThat(json.writeValueAsString(new Directory(person))).isEqualTo("{\"holder\":{\"text\":\"converted\"}}");
        assertThat(person.reads).isZero();
    }

    @QueryModel(root = TaggedCardEntity.class)
    public record Rack(@PrimaryKey Long id,
            @JsonIgnoreProperties("bad") @Child(foreignKey = "id") List<Bay> bins, @Selected SelectSet<Rack> picked) {}

    @QueryModel(root = TaggedCardEntity.class)
    public record Bay(@PrimaryKey Long id, @Child(foreignKey = "id") List<Bay> kids,
            @Child(foreignKey = "id") List<Badge> bad, @Selected SelectSet<Bay> picked) {}

    @QueryModel(root = TaggedCardEntity.class)
    public record Badge(@PrimaryKey Long id, @Child(through = "labels") Map<String, String> labels,
            @Selected SelectSet<Badge> picked) {}

    @Test
    void ac_jsn_08_repeated_model_with_new_writers_is_validated() {
        var json = mapper(QRack.fields()).rebuild().addMixIn(Badge.class, SelectionJson3Test.Any.class).build();
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> json.writeValueAsString(new Rack(1L, List.of(), SelectSet.of())))
                    .isInstanceOf(DatabindException.class).hasMessageContaining("Badge.labels")
                    .hasMessageContaining("JsonAnyGetter");
        }
    }

    @QueryModel(root = TaggedCardEntity.class)
    public record Lone(@PrimaryKey Long id,
            @JsonIdentityInfo(generator = ObjectIdGenerators.PropertyGenerator.class, property = "id")
            @JsonIgnoreProperties({"id", "kids", "picked"}) @Child(foreignKey = "id") List<Lone> kids,
            @Selected SelectSet<Lone> picked) {}

    @Test
    void ac_jsn_08_property_id_without_remaining_writers() {
        assertThatThrownBy(() -> mapper(QLone.fields()).writeValueAsString(new Lone(1L, List.of(), SelectSet.of())))
                .isInstanceOf(DatabindException.class).hasMessageContaining("Lone.id")
                .hasMessageContaining("JsonIdentityInfo");
    }

    @Test
    void ac_jsn_08_conflicting_presence_key_is_a_mapping_error() {
        var conflict = FieldIndex.builder(Entry.class).select(QEntry.ID, QEntry.HOLDER_ID)
                .selected("picked", entry -> entry.picked).nestedIndex("holder", QPerson::fields)
                .joinSet(QEntry.HOLDER_TABLE.as("other"), SelectSet.of(QEntry.ID)).build();
        assertThatThrownBy(() -> conflict.presenceKey("holder")).isInstanceOf(IllegalStateException.class);
        var json = mapper(conflict);
        var row = new Entry();
        row.setHolder(Optional.of(new Person()));
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> json.writeValueAsString(row)).isInstanceOf(DatabindException.class)
                    .hasMessageContaining("Entry.holder");
        }
    }

    public static class Box {
        public String label;
    }

    public static class Crate {
        @JsonInclude(JsonInclude.Include.NON_EMPTY) public Box box = new Box();
    }

    static class EmptyAware extends BeanSerializer {
        EmptyAware(BeanSerializerBase source) { super(source); }

        @Override
        public boolean isEmpty(SerializationContext provider, Object value) { return ((Box) value).label == null; }
    }

    @Test
    void ac_jsn_04_uncontrolled_emptiness_is_kept() throws Exception {
        var aware = new SimpleModule().setSerializerModifier(new ValueSerializerModifier() {
            @Override
            public ValueSerializer<?> modifySerializer(SerializationConfig config, BeanDescription.Supplier bean,
                    ValueSerializer<?> serializer) {
                return bean.get().getBeanClass() == Box.class
                    ? new EmptyAware((BeanSerializerBase) serializer) : serializer;
            }
        });
        assertThat(JsonMapper.builder().addModule(aware).build().writeValueAsString(new Crate())).isEqualTo("{}");
        assertThat(JsonMapper.builder().addModule(aware).addModule(module(QPerson.fields())).build()
                .writeValueAsString(new Crate())).isEqualTo("{}");
    }

    @JsonSerialize(converter = ToPerson.class)
    record Reference(Person person) {}

    public static class ToPerson extends StdConverter<Reference, Person> {
        @Override
        public Person convert(Reference value) {
            return value.person();
        }
    }

    @Test
    void ac_jsn_08_class_converter_keeps_registered_root_guard() throws Exception {
        var row = new Person();
        var json = mapper(QPerson.fields()).writeValueAsString(new Reference(row));
        assertThat(json).isEqualTo("{\"id\":7}");
        assertThat(row.reads).isOne();
    }

    @JsonSerialize(converter = ToText.class)
    record TextReference(String text) {}

    public static class ToText extends StdConverter<TextReference, String> {
        @Override
        public String convert(TextReference value) { return value.text(); }
    }

    @Test
    void ac_jsn_08_class_converter_keeps_non_bean_delegate() {
        var json = mapper(QPerson.fields()).writeValueAsString(new TextReference("retained"));
        assertThat(json).isEqualTo("\"retained\"");
    }

    @JsonFormat(shape = JsonFormat.Shape.ARRAY)
    interface ShortArray {}

    @Test
    void ac_jsn_08_unrolled_array_refused_even_on_absent_join() {
        var json = mapper(QDirectory.fields()).rebuild().enable(MapperFeature.DEFAULT_VIEW_INCLUSION)
                .addMixIn(Person.class, ShortArray.class).build();
        var row = new Directory(1L, Optional.empty(), List.of(), SelectSet.of(QDirectory.HOLDER_ID));
        assertThatThrownBy(() -> json.writeValueAsString(row)).isInstanceOf(DatabindException.class)
                .hasMessageContaining("Person").hasMessageContaining("array shape")
                .hasMessageContaining("UnrolledBeanAsArraySerializer");
    }

    record Money(int amount) {}
    record Price(@JsonFormat(shape = JsonFormat.Shape.STRING) Money price) {}

    @Test
    void ac_jsn_04_format_override_on_unregistered_property() {
        var formats = new SimpleModule() {
            @Override
            public void setupModule(SetupContext context) {
                context.addSerializers(new Serializers() {
                    @Override
                    public ValueSerializer<?> findSerializer(SerializationConfig config, JavaType type,
                            BeanDescription.Supplier bean, JsonFormat.Value format) {
                        if (!type.hasRawClass(Money.class) || format == null
                                || format.getShape() != JsonFormat.Shape.STRING) {
                            return null;
                        }
                        return new ValueSerializer<Money>() {
                            @Override
                            public void serialize(Money value, JsonGenerator output, SerializationContext provider) {
                                output.writeString(value.amount() + " EUR");
                            }
                        };
                    }
                });
            }
        };
        var plain = JsonMapper.builder().addModule(formats).build();
        var guarded = plain.rebuild().addModule(module(QPerson.fields())).build();
        var row = new Price(new Money(12));
        assertThat(plain.writeValueAsString(row)).isEqualTo("{\"price\":\"12 EUR\"}");
        assertThat(guarded.writeValueAsString(row)).isEqualTo(plain.writeValueAsString(row));
    }
}
