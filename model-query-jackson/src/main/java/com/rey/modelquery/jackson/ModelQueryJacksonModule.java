package com.rey.modelquery.jackson;

import com.fasterxml.jackson.annotation.ObjectIdGenerators;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.Version;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.Module;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.cfg.MapperConfig;
import com.fasterxml.jackson.databind.introspect.Annotated;
import com.fasterxml.jackson.databind.introspect.AnnotatedClass;
import com.fasterxml.jackson.databind.introspect.AnnotatedMember;
import com.fasterxml.jackson.databind.introspect.AnnotatedMethod;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import com.fasterxml.jackson.databind.introspect.NopAnnotationIntrospector;
import com.fasterxml.jackson.databind.introspect.VirtualAnnotatedMember;
import com.fasterxml.jackson.databind.jsontype.TypeSerializer;
import com.fasterxml.jackson.databind.ser.BasicSerializerFactory;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.BeanSerializer;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;
import com.fasterxml.jackson.databind.ser.ContextualSerializer;
import com.fasterxml.jackson.databind.ser.DefaultSerializerProvider;
import com.fasterxml.jackson.databind.ser.PropertyFilter;
import com.fasterxml.jackson.databind.ser.ResolvableSerializer;
import com.fasterxml.jackson.databind.ser.VirtualBeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.impl.BeanAsArraySerializer;
import com.fasterxml.jackson.databind.ser.impl.ObjectIdWriter;
import com.fasterxml.jackson.databind.ser.std.BeanSerializerBase;
import com.fasterxml.jackson.databind.util.NameTransformer;
import com.fasterxml.jackson.databind.util.SimpleBeanPropertyDefinition;
import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.jackson.internal.Selections;
import com.rey.modelquery.jackson.internal.Selections.Model;
import com.rey.modelquery.jackson.internal.Selections.Path;
import com.rey.modelquery.jackson.internal.Selections.Property;
import com.rey.modelquery.jackson.internal.Selections.Scope;
import java.io.IOException;
import java.lang.reflect.Member;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Jackson 2 serialization following the effective selection of registered models (R-JSN-01, R-JSN-07). */
@Incubating
public final class ModelQueryJacksonModule extends Module {
    private static final String DUPLICATE_MODULE = "Merge Model Query registrations into one builder";
    private final Selections registrations;

    private ModelQueryJacksonModule(Selections registrations) {
        this.registrations = registrations;
    }

    /** Start an explicit set of model registrations (R-JSN-02). */
    public static Builder builder() {
        return new Builder();
    }

    /** Collects root indexes before mapper configuration (R-JSN-02). */
    @Incubating
    public static final class Builder {
        private final Map<Class<?>, FieldIndex<?>> roots = new HashMap<>();

        private Builder() {}

        /** Register a generated index and its reachable models (R-JSN-02). */
        public <M> Builder model(FieldIndex<M> index) {
            if (roots.putIfAbsent(index.model(), index) != null) {
                throw new IllegalArgumentException("Duplicate model " + index.model().getName());
            }
            return this;
        }

        /** Snapshot the registrations for reuse across mappers (R-JSN-01). */
        public ModelQueryJacksonModule build() {
            return new ModelQueryJacksonModule(new Selections(roots.values()));
        }
    }

    @Override
    public String getModuleName() {
        return "ModelQuery";
    }

    @Override
    public Version version() {
        return Version.unknownVersion();
    }

    @Override
    public Object getTypeId() {
        return this;
    }

    @Override
    public void setupModule(SetupContext context) {
        ObjectMapper mapper = context.getOwner();
        // Replacing the factory loses the modifier, but not the registration (D-362). Inspect the chain
        // even when annotations are disabled, without changing the mapper's configuration.
        var config = mapper.getSerializationConfig().with(MapperFeature.USE_ANNOTATIONS);
        for (var introspector : config.getAnnotationIntrospector().allIntrospectors()) {
            if (introspector instanceof Annotations prior && prior.registry != registrations) {
                throw new IllegalArgumentException(DUPLICATE_MODULE);
            }
        }
        if (!(mapper.getSerializerFactory() instanceof BasicSerializerFactory factory)) {
            throw new IllegalArgumentException("Model Query requires a Jackson factory with ordered bean modifiers");
        }
        var existing = new ArrayDeque<BeanSerializerModifier>();
        for (var modifier : factory.getFactoryConfig().serializerModifiers()) {
            if (modifier instanceof Guard guard) {
                if (guard.registry == registrations) {
                    return;
                }
                throw new IllegalArgumentException(DUPLICATE_MODULE);
            }
            existing.push(modifier);
        }
        // A serializer cached before registration would bypass the guard (D-363). An ObjectWriter created
        // earlier but not used yet cannot be seen here (R-JSN-01).
        if (mapper.getSerializerProvider() instanceof DefaultSerializerProvider provider
                && provider.cachedSerializersCount() > 0) {
            throw new IllegalStateException("Register Model Query before the mapper serialises or creates an"
                    + " ObjectWriter: its serializer cache is not empty");
        }
        // Jackson prepends new modifiers and moves existing ones to the front by identity.
        // Preserve their order and gate the final serializer, including after later module registrations.
        context.addBeanSerializerModifier(new Guard(registrations));
        existing.forEach(context::addBeanSerializerModifier);
        context.insertAnnotationIntrospector(new Annotations(registrations));
    }

    // Jackson builds a serializer named by @JsonSerialize before any modifier runs. Gate a bean-family one there
    // so the value decides; any other serializer passes through and owns its output (D-360, R-JSN-07).
    private static final class Annotations extends NopAnnotationIntrospector {
        private static final long serialVersionUID = 1L;
        private final transient Selections registry;

        Annotations(Selections registry) {
            this.registry = registry;
        }

        @Override
        public Object findSerializer(Annotated annotated) {
            var spec = annotated.getAnnotation(JsonSerialize.class);
            return spec == null ? null : claim(annotated, spec.using());
        }

        @Override
        public Object findContentSerializer(Annotated annotated) {
            var spec = annotated.getAnnotation(JsonSerialize.class);
            return spec == null ? null : claim(annotated, spec.contentUsing());
        }

        private Object claim(Annotated annotated, Class<?> type) {
            return BeanSerializerBase.class.isAssignableFrom(type) ? new Claimed(registry, annotated, type) : null;
        }

        // Claim every related bean serializer: the Guard removes this property, so it survives only
        // when the Guard was dropped after registration, e.g. by a replaced serializer factory (D-363).
        @Override
        public void findAndAddVirtualProperties(MapperConfig<?> config, AnnotatedClass type,
                List<BeanPropertyWriter> writers) {
            if (registry.needsTripwire(type.getRawType(), !writers.isEmpty())) {
                writers.add(0, Tripwire.of(config, type, registry));
            }
        }
    }

    // A supertype serializer can also serve unrelated values. Never emit a field or an array slot.
    private static final class Tripwire extends VirtualBeanPropertyWriter {
        private static final long serialVersionUID = 1L;
        private static final String NAME = "@modelQueryGuard";
        private final transient Selections registry;

        private Tripwire(BeanPropertyDefinition definition, AnnotatedClass type, JavaType declared,
                Selections registry) {
            // Included in every view, so an active view cannot filter it out.
            super(definition, type.getAnnotations(), declared, null, null, null, definition.findInclusion(),
                    new Class<?>[] {Object.class});
            this.registry = registry;
            // Jackson copies internal settings even when a modifier copies this into a plain writer.
            setInternalSetting(Tripwire.class, registry);
        }

        static Tripwire of(MapperConfig<?> config, AnnotatedClass type, Selections registry) {
            JavaType declared = config.constructType(Object.class);
            var member = new VirtualAnnotatedMember(type, type.getRawType(), NAME, declared);
            return new Tripwire(SimpleBeanPropertyDefinition.construct(config, member), type, declared, registry);
        }

        @Override
        public VirtualBeanPropertyWriter withConfig(MapperConfig<?> config, AnnotatedClass type,
                BeanPropertyDefinition definition, JavaType declared) {
            return new Tripwire(definition, type, declared, registry);
        }

        @Override
        protected Object value(Object bean, JsonGenerator output, SerializerProvider provider)
                throws JsonMappingException {
            Class<?> runtime = bean.getClass();
            if (registry.claims(runtime)) {
                throw JsonMappingException.from(provider, "Model Query's guard is not active for "
                        + runtime.getName() + ": the serializer factory changed after the module was registered");
            }
            return null;
        }

        @Override
        public void serializeAsField(Object bean, JsonGenerator output, SerializerProvider provider)
                throws Exception {
            value(bean, output, provider);
        }

        @Override
        public void serializeAsElement(Object bean, JsonGenerator output, SerializerProvider provider)
                throws Exception {
            value(bean, output, provider);
        }

        @Override
        public void serializeAsOmittedField(Object bean, JsonGenerator output, SerializerProvider provider)
                throws Exception {
            value(bean, output, provider);
        }

        @Override
        public void serializeAsPlaceholder(Object bean, JsonGenerator output, SerializerProvider provider)
                throws Exception {
            value(bean, output, provider);
        }
    }

    // Instantiates the annotated serializer the way Jackson would, then hands over to its gate.
    private static final class Claimed extends JsonSerializer<Object>
            implements ResolvableSerializer, ContextualSerializer {
        private final Selections registry;
        private final Annotated annotated;
        private final Class<?> type;
        private ScopedBean gate;

        Claimed(Selections registry, Annotated annotated, Class<?> type) {
            this.registry = registry;
            this.annotated = annotated;
            this.type = type;
        }

        @Override
        public void resolve(SerializerProvider provider) throws JsonMappingException {
            if (gate == null) {
                var bean = (BeanSerializerBase) provider.serializerInstance(annotated, type);
                String origin = annotated instanceof AnnotatedClass ? "class" : "property";
                gate = new ScopedBean(bean, registry, null, "@JsonSerialize bean serializer " + type.getName()
                        + " on the " + origin);
            }
        }

        @Override
        public JsonSerializer<?> createContextual(SerializerProvider provider, BeanProperty property)
                throws JsonMappingException {
            resolve(provider);
            return gate.createContextual(provider, property);
        }

        @Override
        public Class<Object> handledType() {
            return gate == null ? Object.class : gate.handledType();
        }

        @Override
        public boolean isEmpty(SerializerProvider provider, Object value) {
            return gate.isEmpty(provider, value);
        }

        @Override
        public boolean usesObjectId() {
            return gate.usesObjectId();
        }

        @Override
        public boolean isUnwrappingSerializer() {
            return gate.isUnwrappingSerializer();
        }

        @Override
        public JsonSerializer<Object> unwrappingSerializer(NameTransformer transformer) {
            return gate.unwrappingSerializer(transformer);
        }

        @Override
        public JsonSerializer<?> withFilterId(Object id) {
            return gate.withFilterId(id);
        }

        @Override
        public JsonSerializer<?> withIgnoredProperties(Set<String> names) {
            return gate.withIgnoredProperties(names);
        }

        @Override
        public JsonSerializer<?> getDelegatee() {
            return gate;
        }

        @Override
        public JsonSerializer<Object> replaceDelegatee(JsonSerializer<?> delegate) {
            return gate.replaceDelegatee(delegate);
        }

        @Override
        public void serialize(Object value, JsonGenerator output, SerializerProvider provider) throws IOException {
            gate.serialize(value, output, provider);
        }

        @Override
        public void serializeWithType(Object value, JsonGenerator output, SerializerProvider provider,
                TypeSerializer typed) throws IOException {
            gate.serializeWithType(value, output, provider, typed);
        }
    }

    // A modifier can assign a serializer to a property, where modifySerializer never sees it.
    private static final class Assigned extends BeanPropertyWriter {
        private static final long serialVersionUID = 1L;

        Assigned(BeanPropertyWriter source, JsonSerializer<Object> serializer) {
            super(source);
            _serializer = serializer;
        }
    }

    private static final class Guard extends BeanSerializerModifier {
        private final Selections registry;

        Guard(Selections registry) {
            this.registry = registry;
        }

        @Override
        public JsonSerializer<?> modifySerializer(SerializationConfig config, BeanDescription bean,
                JsonSerializer<?> serializer) {
            // A subtype can introduce an unrelated interface view. Only the value and its edge
            // determine whether a bean is controlled, never the serializer's target alone.
            if (!(serializer instanceof BeanSerializerBase beanSerializer)) {
                return serializer;
            }
            return new ScopedBean(beanSerializer, registry, bean, null);
        }

        // Runs after every other modifier's changeProperties, so a bean serializer assigned there is final.
        @Override
        public List<BeanPropertyWriter> changeProperties(SerializationConfig config, BeanDescription bean,
                List<BeanPropertyWriter> writers) {
            List<BeanPropertyWriter> result = writers;
            if (writers.stream().anyMatch(writer -> writer.getInternalSetting(Tripwire.class) == registry)) {
                result = new ArrayList<>(writers);
                result.removeIf(writer -> writer.getInternalSetting(Tripwire.class) == registry);
            }
            for (int i = 0; i < result.size(); i++) {
                var writer = result.get(i);
                if (writer.getClass() == BeanPropertyWriter.class && writer.hasSerializer()
                        && writer.getSerializer() instanceof BeanSerializerBase assigned
                        && !(assigned instanceof ScopedBean scoped && scoped.registry == registry)) {
                    if (result == writers) {
                        result = new ArrayList<>(writers);
                    }
                    result.set(i, new Assigned(writer, new ScopedBean(assigned, registry, null,
                            "bean serializer " + assigned.getClass().getName() + " assigned to the property")));
                }
            }
            return result;
        }
    }

    // The cached serializer also serves uncontrolled values. Preserve the original for those calls,
    // including after contextualisation or a copy requested by another serializer (D-360).
    private static final class ScopedBean extends BeanSerializer {
        private final BeanSerializerBase ordinary;
        private final Selections registry;
        private final BeanDescription description;
        private final String unsupported;
        private volatile GuardedBean guarded;
        private volatile String failure;
        // Property-level identity names its id property only on the incoming property, not on the writers left.
        private String identity;

        ScopedBean(BeanSerializerBase ordinary, Selections registry, BeanDescription description, String inherited) {
            super(ordinary);
            this.ordinary = ordinary;
            this.registry = registry;
            this.description = description;
            unsupported = inherited != null ? inherited : unsupported(ordinary);
        }

        private static String unsupported(BeanSerializerBase serializer) {
            if (serializer.getClass() == BeanSerializer.class) {
                return null;
            }
            if (serializer instanceof BeanAsArraySerializer) {
                return "array shape " + serializer.getClass().getName();
            }
            return "unsupported bean serializer " + serializer.getClass().getName();
        }

        @Override
        public void resolve(SerializerProvider provider) throws JsonMappingException {
            try {
                ordinary.resolve(provider);
                validateRoot(provider);
            } catch (JsonMappingException invalid) {
                // Jackson can retain a serializer whose resolution failed.
                failure = invalid.getOriginalMessage();
                throw invalid;
            }
        }

        // A model reached again with another contextual writer set can expose edges not yet validated.
        private record Validation(Set<Visit> ancestors) {}

        private void validateRoot(SerializerProvider provider) throws JsonMappingException {
            Model root = registry.root(handledType());
            if (root == null) {
                return;
            }
            var active = (Validation) provider.getAttribute(Validation.class);
            var traversal = active == null ? new Validation(new HashSet<>()) : active;
            if (active == null) {
                provider.setAttribute(Validation.class, traversal);
            }
            try {
                validate(provider, root, null, traversal.ancestors());
            } catch (IllegalArgumentException | IllegalStateException invalid) {
                provider.reportBadDefinition(handledType(), invalid.getMessage());
            } finally {
                if (active == null) {
                    provider.setAttribute(Validation.class, null);
                }
            }
        }

        private void validate(SerializerProvider provider, Model model, Path path, Set<Visit> ancestors)
                throws JsonMappingException {
            if (handledType() != model.type()) {
                return;
            }
            if (ordinary instanceof BeanAsArraySerializer) {
                throw model.error("@JsonFormat", unsupported);
            }
            if (unsupported != null) {
                return;
            }
            // Even a back edge can introduce new restrictions on its contextual serializer.
            var bean = guard(model, provider);
            if (ancestors.add(bean.visit)) {
                try {
                    bean.validate(provider, path, ancestors);
                } finally {
                    ancestors.remove(bean.visit);
                }
            }
        }

        private GuardedBean guard(Model model, SerializerProvider provider) {
            GuardedBean result = guarded;
            if (result == null) {
                result = new GuardedBean((BeanSerializer) ordinary, registry, model, description, provider.getConfig(),
                        identity);
                guarded = result;
            }
            return result;
        }

        private ScopedBean copy(BeanSerializerBase serializer) {
            if (serializer == ordinary || serializer == this) {
                return this;
            }
            var copy = new ScopedBean(serializer, registry, description, unsupported);
            copy.failure = failure;
            copy.identity = identity;
            return copy;
        }

        @Override
        public JsonSerializer<?> createContextual(SerializerProvider provider, BeanProperty property)
                throws JsonMappingException {
            if (failure != null) {
                return provider.reportBadDefinition(handledType(), failure);
            }
            var contextual = ordinary.createContextual(provider, property);
            if (!(contextual instanceof BeanSerializerBase bean)) {
                return contextual;
            }
            var result = copy(bean);
            if (result == this) {
                return this;
            }
            if (bean.usesObjectId() && property != null && property.getMember() != null) {
                var info = provider.getAnnotationIntrospector().findObjectIdInfo(property.getMember());
                if (info != null) {
                    result.identity = info.getPropertyName().getSimpleName();
                }
            }
            // An active traversal validates the contextual copy at the incoming edge.
            if (provider.getAttribute(Validation.class) == null) {
                result.validateRoot(provider);
            }
            return result;
        }

        @Override
        public JsonSerializer<Object> unwrappingSerializer(NameTransformer transformer) {
            var unwrapped = (BeanSerializerBase) ordinary.unwrappingSerializer(transformer);
            return new ScopedBean(unwrapped, registry, description, "@JsonUnwrapped loses the selection scope");
        }

        @Override
        public boolean isUnwrappingSerializer() {
            return ordinary.isUnwrappingSerializer();
        }

        @Override
        public BeanSerializerBase withObjectIdWriter(ObjectIdWriter writer) {
            return copy(ordinary.withObjectIdWriter(writer));
        }

        @Override
        public BeanSerializerBase withFilterId(Object id) {
            return copy(ordinary.withFilterId(id));
        }

        @Override
        public JsonSerializer<?> withIgnoredProperties(Set<String> names) {
            return copy((BeanSerializerBase) ordinary.withIgnoredProperties(names));
        }

        @Override
        protected BeanSerializerBase withByNameInclusion(Set<String> ignored, Set<String> included) {
            return copy(super.withByNameInclusion(ignored, included));
        }

        @Override
        protected BeanSerializerBase withProperties(BeanPropertyWriter[] properties, BeanPropertyWriter[] filtered) {
            return copy(super.withProperties(properties, filtered));
        }

        @Override
        protected BeanSerializerBase asArraySerializer() {
            return copy(super.asArraySerializer());
        }

        @Override
        protected BeanSerializerBase withIgnorals(Set<String> ignored) {
            return withByNameInclusion(ignored, null);
        }

        @Override
        protected BeanSerializerBase withIgnorals(String[] ignored) {
            return withIgnorals(new HashSet<>(Arrays.asList(ignored)));
        }

        // These three extension points do not derive bean copies. Keep the full serializer-returning
        // surface explicit so the reflection pin catches new copy methods on either Jackson line.
        @Override
        public JsonSerializer<?> getDelegatee() {
            return super.getDelegatee();
        }

        @Override
        public JsonSerializer<Object> replaceDelegatee(JsonSerializer<?> delegate) {
            return super.replaceDelegatee(delegate);
        }

        @Override
        protected JsonSerializer<Object> findConvertingSerializer(SerializerProvider provider,
                BeanPropertyWriter writer)
                throws JsonMappingException {
            return super.findConvertingSerializer(provider, writer);
        }

        // An uncontrolled value keeps the original emptiness check. A controlled one is never read here:
        // serialize guards or refuses it.
        @Override
        public boolean isEmpty(SerializerProvider provider, Object value) {
            if (value == null) {
                return ordinary.isEmpty(provider, null);
            }
            try {
                if (registry.gate(value.getClass(), handledType(), provider.getAttribute(registry), unsupported)
                        != null) {
                    return false;
                }
            } catch (IllegalArgumentException | IllegalStateException refused) {
                return false;
            }
            return ordinary.isEmpty(provider, value);
        }

        @Override
        public void serialize(Object value, JsonGenerator output, SerializerProvider provider) throws IOException {
            write(value, output, provider, null);
        }

        @Override
        public void serializeWithType(Object value, JsonGenerator output, SerializerProvider provider,
                TypeSerializer type) throws IOException {
            write(value, output, provider, type);
        }

        private void write(Object value, JsonGenerator output, SerializerProvider provider, TypeSerializer type)
                throws IOException {
            if (failure != null) {
                provider.reportBadDefinition(handledType(), failure);
            }
            Object previous = provider.getAttribute(registry);
            BeanSerializerBase delegate = ordinary;
            try {
                Model model = registry.gate(value.getClass(), handledType(), previous, unsupported);
                if (model != null) {
                    delegate = guard(model, provider);
                    provider.setAttribute(registry, model.enter(value, previous));
                }
            } catch (IllegalArgumentException | IllegalStateException invalid) {
                throw JsonMappingException.from(output, invalid.getMessage(), invalid);
            }
            try {
                if (type == null) {
                    delegate.serialize(value, output, provider);
                } else {
                    delegate.serializeWithType(value, output, provider, type);
                }
            } finally {
                if (delegate != ordinary) {
                    provider.setAttribute(registry, previous);
                }
            }
        }
    }

    private record Visit(Model model, List<String> writers) {}

    // Before Jackson 2.19 any-getters were separate from the property array. An empty copy lets the
    // installed version run that final delegation, including filters, without accessing version-specific fields.
    private static final class AnyProperties extends BeanSerializer {
        AnyProperties(BeanSerializer source) {
            super(source, new BeanPropertyWriter[0], null);
        }

        void write(Object bean, JsonGenerator output, SerializerProvider provider) throws IOException {
            if (_propertyFilterId == null) {
                super.serializeFields(bean, output, provider);
            } else {
                super.serializeFieldsFiltered(bean, output, provider);
            }
        }
    }

    // Guard before view/filter delegation. The provider carries a join through containers for one call only.
    private static final class GuardedBean extends BeanSerializer {
        private final Selections registry;
        private final Model model;
        private final Property[] mapping;
        private final Class<?>[] bounds;
        private final AnyProperties anyProperties;
        private final Visit visit;

        GuardedBean(BeanSerializer source, Selections registry, Model model,
                BeanDescription description, SerializationConfig config, String identity) {
            super(source);
            this.registry = registry;
            this.model = model;
            var logical = new HashMap<Member, String>();
            for (var property : description.findProperties()) {
                if (property.getAccessor() != null) {
                    logical.put(property.getAccessor().getMember(), property.getInternalName());
                }
            }
            var id = description.getObjectIdInfo();
            if (id != null && ObjectIdGenerators.PropertyGenerator.class.isAssignableFrom(id.getGeneratorType())) {
                throw model.error(id.getPropertyName().getSimpleName(), "property-based @JsonIdentityInfo");
            }
            var any = description.findAnyGetter();
            if (any != null && resolveSpecial(any, logical, description, config) != null) {
                throw model.error(any.getName(), "mapped @JsonAnyGetter");
            }
            if (_typeId != null && resolveSpecial(_typeId, logical, description, config) != null) {
                throw model.error(_typeId.getName(), "mapped @JsonTypeId");
            }
            if (_objectIdWriter != null && _objectIdWriter.generator instanceof ObjectIdGenerators.PropertyGenerator) {
                throw model.error(identity == null ? "<object id>" : identity, "property-based @JsonIdentityInfo");
            }
            mapping = new Property[_props.length];
            bounds = new Class<?>[_props.length];
            anyProperties = any == null ? null : new AnyProperties(source);
            var names = new ArrayList<String>(_props.length);
            for (int i = 0; i < mapping.length; i++) {
                var writer = _props[i];
                if (writer.isUnwrapping()) {
                    throw model.error(writer.getName(), "@JsonUnwrapped");
                }
                Member member = writer.getMember() == null ? null : writer.getMember().getMember();
                mapping[i] = model.resolve(member, logical.get(member));
                bounds[i] = bound(writer.getType());
                names.add(writer.getName());
            }
            visit = new Visit(model, List.copyOf(names));
        }

        // Java typing bounds every value the edge itself hands over, or each element of a container.
        private static Class<?> bound(JavaType type) {
            JavaType content = type.isContainerType() || type.isReferenceType() ? type.getContentType() : null;
            return (content == null ? type : content).getRawClass();
        }

        // Separately delegated accessors may have no entry in findProperties() (Jackson 2.18).
        private Property resolveSpecial(AnnotatedMember member, Map<Member, String> logical,
                BeanDescription description, SerializationConfig config) {
            String name = logical.get(member.getMember());
            if (name == null && member instanceof AnnotatedMethod method) {
                var naming = description.getBeanClass().isRecord()
                        ? config.getAccessorNaming().forRecord(config, description.getClassInfo())
                        : config.getAccessorNaming().forPOJO(config, description.getClassInfo());
                name = naming.findNameForRegularGetter(method, method.getName());
                if (name == null) {
                    name = naming.findNameForIsGetter(method, method.getName());
                }
            }
            return model.resolve(member.getMember(), name);
        }

        void validate(SerializerProvider provider, Path path, Set<Visit> ancestors) throws JsonMappingException {
            for (int i = 0; i < mapping.length; i++) {
                var property = mapping[i];
                var next = Path.descend(path, model, property);
                Model target = registry.target(property);
                if (target == null) {
                    continue;
                }
                var writer = _props[i];
                var custom = writer.getAnnotation(JsonSerialize.class);
                if (custom != null && (custom.using() != JsonSerializer.None.class
                        || custom.contentUsing() != JsonSerializer.None.class
                        || custom.converter() != com.fasterxml.jackson.databind.util.Converter.None.class
                        || custom.contentConverter() != com.fasterxml.jackson.databind.util.Converter.None.class)) {
                    continue;
                }
                // Validate the gate assigned to this edge, else the contextual bean Jackson resolves for it,
                // including ignorals.
                var nested = writer.getSerializer() instanceof ScopedBean assigned && assigned.registry == registry
                        ? assigned : provider.findValueSerializer(target.type(), writer);
                if (nested instanceof ScopedBean bean) {
                    bean.validate(provider, target, next, ancestors);
                }
            }
        }

        @Override
        protected void serializeFields(Object bean, JsonGenerator output, SerializerProvider provider)
                throws IOException {
            writeProperties(bean, output, provider, null);
        }

        @Override
        protected void serializeFieldsFiltered(Object bean, JsonGenerator output, SerializerProvider provider)
                throws IOException {
            writeProperties(bean, output, provider, findPropertyFilter(provider, _propertyFilterId, bean));
        }

        private void writeProperties(Object bean, JsonGenerator output, SerializerProvider provider,
                PropertyFilter filter) throws IOException {
            Object previous = provider.getAttribute(registry);
            var writers = provider.getActiveView() != null && _filteredProps != null ? _filteredProps : _props;
            int i = -1;
            try {
                var scope = (Scope) previous;
                for (i = 0; i < writers.length; i++) {
                    var writer = writers[i];
                    if (writer == null || !scope.allows(mapping[i])) {
                        continue;
                    }
                    Object next = scope.context(mapping[i], bounds[i]);
                    if (previous != next) {
                        provider.setAttribute(registry, next);
                    }
                    if (filter == null) {
                        writer.serializeAsField(bean, output, provider);
                    } else {
                        filter.serializeAsField(bean, output, provider, writer);
                    }
                    if (previous != next) {
                        provider.setAttribute(registry, previous);
                    }
                }
                if (anyProperties != null) {
                    provider.setAttribute(registry, null);
                    anyProperties.write(bean, output, provider);
                }
            } catch (Exception failure) {
                if (i < 0 || i == writers.length) {
                    throw JsonMappingException.from(output, failure.getMessage(), failure);
                }
                wrapAndThrow(provider, failure, bean, _props[i].getName());
            } finally {
                if (provider.getAttribute(registry) != previous) {
                    provider.setAttribute(registry, previous);
                }
            }
        }
    }
}
