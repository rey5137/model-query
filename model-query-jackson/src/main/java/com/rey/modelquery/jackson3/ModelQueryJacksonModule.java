package com.rey.modelquery.jackson3;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.ObjectIdGenerators;
import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.jackson.internal.Selections.Model;
import com.rey.modelquery.jackson.internal.Selections.Path;
import com.rey.modelquery.jackson.internal.Selections.Property;
import com.rey.modelquery.jackson.internal.Selections.Scope;
import com.rey.modelquery.jackson.internal.Selections;
import java.lang.reflect.Member;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.Version;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.SerializationConfig;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.cfg.MapperBuilder;
import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.Annotated;
import tools.jackson.databind.introspect.AnnotatedClass;
import tools.jackson.databind.introspect.AnnotatedMember;
import tools.jackson.databind.introspect.AnnotatedMethod;
import tools.jackson.databind.introspect.BeanPropertyDefinition;
import tools.jackson.databind.introspect.NopAnnotationIntrospector;
import tools.jackson.databind.introspect.VirtualAnnotatedMember;
import tools.jackson.databind.jsontype.TypeSerializer;
import tools.jackson.databind.ser.BeanPropertyWriter;
import tools.jackson.databind.ser.BeanSerializer;
import tools.jackson.databind.ser.PropertyFilter;
import tools.jackson.databind.ser.SerializerFactory;
import tools.jackson.databind.ser.Serializers;
import tools.jackson.databind.ser.UnrolledBeanSerializer;
import tools.jackson.databind.ser.ValueSerializerModifier;
import tools.jackson.databind.ser.VirtualBeanPropertyWriter;
import tools.jackson.databind.ser.bean.BeanAsArraySerializer;
import tools.jackson.databind.ser.bean.UnrolledBeanAsArraySerializer;
import tools.jackson.databind.ser.bean.BeanSerializerBase;
import tools.jackson.databind.ser.impl.ObjectIdWriter;
import tools.jackson.databind.ser.std.StdDelegatingSerializer;
import tools.jackson.databind.util.NameTransformer;
import tools.jackson.databind.util.SimpleBeanPropertyDefinition;

/** Jackson 3 serialization following the effective selection of registered models (R-JSN-01, R-JSN-07). */
@Incubating
public final class ModelQueryJacksonModule extends JacksonModule {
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
    public Object getRegistrationId() {
        return this;
    }

    @Override
    public void setupModule(SetupContext context) {
        var builder = (MapperBuilder<?, ?>) context.getOwner();
        // An intervening module can replace the factory without removing the registration (D-362).
        if (builder.annotationIntrospector().allIntrospectors().stream().anyMatch(Annotations.class::isInstance)
                || builder.serializerFactory() instanceof GuardedFactory) {
            throw new IllegalArgumentException("Merge Model Query registrations into one builder");
        }
        context.addSerializerModifier(new Guard(registrations));
        builder.serializerFactory(new GuardedFactory(builder.serializerFactory(), registrations));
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
        public Object findSerializer(MapperConfig<?> config, Annotated annotated) {
            var spec = annotated.getAnnotation(JsonSerialize.class);
            return spec == null ? null : claim(annotated, spec.using());
        }

        @Override
        public Object findContentSerializer(MapperConfig<?> config, Annotated annotated) {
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
        protected Object value(Object bean, JsonGenerator output, SerializationContext provider)
                throws DatabindException {
            Class<?> runtime = bean.getClass();
            if (registry.claims(runtime)) {
                throw DatabindException.from(provider, "Model Query's guard is not active for "
                        + runtime.getName() + ": the serializer factory changed after the module was registered");
            }
            return null;
        }

        @Override
        public void serializeAsProperty(Object bean, JsonGenerator output, SerializationContext provider)
                throws Exception {
            value(bean, output, provider);
        }

        @Override
        public void serializeAsElement(Object bean, JsonGenerator output, SerializationContext provider)
                throws Exception {
            value(bean, output, provider);
        }

        @Override
        public void serializeAsOmittedProperty(Object bean, JsonGenerator output, SerializationContext provider)
                throws Exception {
            value(bean, output, provider);
        }

        @Override
        public void serializeAsOmittedElement(Object bean, JsonGenerator output, SerializationContext provider)
                throws Exception {
            value(bean, output, provider);
        }
    }

    // Instantiates the annotated serializer the way Jackson would, then hands over to its gate.
    private static final class Claimed extends ValueSerializer<Object> {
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
        public void resolve(SerializationContext provider) throws DatabindException {
            if (gate == null) {
                var bean = (BeanSerializerBase) provider.serializerInstance(annotated, type);
                String origin = annotated instanceof AnnotatedClass ? "class" : "property";
                gate = new ScopedBean(bean, registry, null, "@JsonSerialize bean serializer " + type.getName()
                        + " on the " + origin);
            }
        }

        @Override
        public ValueSerializer<?> createContextual(SerializationContext provider, BeanProperty property)
                throws DatabindException {
            resolve(provider);
            return gate.createContextual(provider, property);
        }

        @Override
        public Class<?> handledType() {
            return gate == null ? Object.class : gate.handledType();
        }

        @Override
        public boolean isEmpty(SerializationContext provider, Object value) {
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
        public ValueSerializer<Object> unwrappingSerializer(NameTransformer transformer) {
            return gate.unwrappingSerializer(transformer);
        }

        @Override
        public ValueSerializer<?> withFilterId(Object id) {
            return gate.withFilterId(id);
        }

        @Override
        public ValueSerializer<?> withFormatOverrides(SerializationConfig config, JsonFormat.Value format) {
            return gate.withFormatOverrides(config, format);
        }

        @Override
        public ValueSerializer<?> withIgnoredProperties(Set<String> names) {
            return gate.withIgnoredProperties(names);
        }

        @Override
        public ValueSerializer<?> getDelegatee() {
            return gate;
        }

        @Override
        public ValueSerializer<Object> replaceDelegatee(ValueSerializer<?> delegate) {
            return gate.replaceDelegatee(delegate);
        }

        @Override
        public void serialize(Object value, JsonGenerator output, SerializationContext provider) {
            gate.serialize(value, output, provider);
        }

        @Override
        public void serializeWithType(Object value, JsonGenerator output, SerializationContext provider,
                TypeSerializer typed) {
            gate.serializeWithType(value, output, provider, typed);
        }
    }

    // A modifier can assign a serializer to a property, where modifySerializer never sees it.
    private static final class Assigned extends BeanPropertyWriter {
        private static final long serialVersionUID = 1L;

        Assigned(BeanPropertyWriter source, ValueSerializer<Object> serializer) {
            super(source);
            _serializer = serializer;
        }
    }

    private static boolean needsGuard(BeanSerializerBase bean, Selections registry) {
        return !(bean instanceof ScopedBean scoped && scoped.registry == registry);
    }

    // Jackson 3 hides modifier order. Gate the result of the complete chain, including earlier modules.
    private static final class GuardedFactory extends SerializerFactory {
        private final SerializerFactory delegate;
        private final Selections registry;

        GuardedFactory(SerializerFactory delegate, Selections registry) {
            this.delegate = delegate;
            this.registry = registry;
        }

        @Override
        public ValueSerializer<Object> createSerializer(SerializationContext context, JavaType type,
                BeanDescription.Supplier bean, JsonFormat.Value format) {
            var result = delegate.createSerializer(context, type, bean, format);
            if (result instanceof BeanSerializerBase base && needsGuard(base, registry)) {
                return new ScopedBean(base, registry, bean.get(), null);
            }
            // Jackson builds a class converter's delegate inside the factory. A later modifier may have
            // replaced our gate there too. Custom serializer subclasses own their output.
            if (result instanceof StdDelegatingSerializer converter
                    && converter.getClass() == StdDelegatingSerializer.class
                    && converter.getDelegatee() instanceof BeanSerializerBase output && needsGuard(output, registry)) {
                JavaType target = converter.getConverter().getOutputType(context.getTypeFactory());
                var description = context.lazyIntrospectBeanDescription(target);
                return new StdDelegatingSerializer(converter.getConverter(), target,
                        new ScopedBean(output, registry, description.get(), null), null);
            }
            return result;
        }

        @Override
        public ValueSerializer<Object> createKeySerializer(SerializationContext context, JavaType type) {
            return delegate.createKeySerializer(context, type);
        }

        @Override
        public SerializerFactory withAdditionalSerializers(Serializers value) {
            return new GuardedFactory(delegate.withAdditionalSerializers(value), registry);
        }

        @Override
        public SerializerFactory withAdditionalKeySerializers(Serializers value) {
            return new GuardedFactory(delegate.withAdditionalKeySerializers(value), registry);
        }

        @Override
        public SerializerFactory withSerializerModifier(ValueSerializerModifier value) {
            return new GuardedFactory(delegate.withSerializerModifier(value), registry);
        }

        @Override
        public SerializerFactory withNullKeySerializer(ValueSerializer<?> value) {
            return new GuardedFactory(delegate.withNullKeySerializer(value), registry);
        }

        @Override
        public SerializerFactory withNullValueSerializer(ValueSerializer<?> value) {
            return new GuardedFactory(delegate.withNullValueSerializer(value), registry);
        }

        @Override
        public ValueSerializer<Object> getDefaultNullKeySerializer() {
            return delegate.getDefaultNullKeySerializer();
        }

        @Override
        public ValueSerializer<Object> getDefaultNullValueSerializer() {
            return delegate.getDefaultNullValueSerializer();
        }
    }

    private static final class Guard extends ValueSerializerModifier {
        private final Selections registry;

        Guard(Selections registry) {
            this.registry = registry;
        }

        // Class-level converters build their output serializer inside the delegate factory.
        @Override
        public ValueSerializer<?> modifySerializer(SerializationConfig config, BeanDescription.Supplier bean,
                ValueSerializer<?> serializer) {
            return serializer instanceof BeanSerializerBase base
                    ? new ScopedBean(base, registry, bean.get(), null) : serializer;
        }

        // All changeProperties callbacks have completed before ordering begins.
        @Override
        public List<BeanPropertyWriter> orderProperties(SerializationConfig config, BeanDescription.Supplier bean,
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
                        && needsGuard(assigned, registry)) {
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
            if (serializer.getClass() == BeanSerializer.class
                    || serializer.getClass() == UnrolledBeanSerializer.class) {
                return null;
            }
            if (isArrayShape(serializer)) {
                return "array shape " + serializer.getClass().getName();
            }
            return "unsupported bean serializer " + serializer.getClass().getName();
        }

        private static boolean isArrayShape(BeanSerializerBase serializer) {
            return serializer instanceof BeanAsArraySerializer || serializer instanceof UnrolledBeanAsArraySerializer;
        }

        @Override
        public void resolve(SerializationContext provider) throws DatabindException {
            try {
                ordinary.resolve(provider);
                validateRoot(provider);
            } catch (DatabindException invalid) {
                // Jackson can retain a serializer whose resolution failed.
                failure = invalid.getOriginalMessage();
                throw invalid;
            }
        }

        // A model reached again with another contextual writer set can expose edges not yet validated.
        private record Validation(Set<Visit> ancestors) {}

        private void validateRoot(SerializationContext provider) throws DatabindException {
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

        private void validate(SerializationContext provider, Model model, Path path, Set<Visit> ancestors)
                throws DatabindException {
            if (handledType() != model.type()) {
                return;
            }
            if (isArrayShape(ordinary)) {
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

        private GuardedBean guard(Model model, SerializationContext provider) {
            GuardedBean result = guarded;
            if (result == null) {
                result = new GuardedBean(ordinary, registry, model, description, provider.getConfig(),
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
        public ValueSerializer<?> createContextual(SerializationContext provider, BeanProperty property)
                throws DatabindException {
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
                var info = provider.getAnnotationIntrospector()
                    .findObjectIdInfo(provider.getConfig(), property.getMember());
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
        public ValueSerializer<Object> unwrappingSerializer(NameTransformer transformer) {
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
        public ValueSerializer<?> withFormatOverrides(SerializationConfig config, JsonFormat.Value format) {
            var result = ordinary.withFormatOverrides(config, format);
            return result instanceof BeanSerializerBase bean ? copy(bean) : result;
        }

        @Override
        public ValueSerializer<?> withIgnoredProperties(Set<String> names) {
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

        // These three extension points do not derive bean copies. Keep the full serializer-returning
        // surface explicit so the reflection pin catches new copy methods on either Jackson line.
        @Override
        public ValueSerializer<?> getDelegatee() {
            return super.getDelegatee();
        }

        @Override
        public ValueSerializer<Object> replaceDelegatee(ValueSerializer<?> delegate) {
            return super.replaceDelegatee(delegate);
        }

        @Override
        protected ValueSerializer<Object> findConvertingSerializer(SerializationContext provider,
                BeanPropertyWriter writer)
                throws DatabindException {
            return super.findConvertingSerializer(provider, writer);
        }

        // An uncontrolled value keeps the original emptiness check. A controlled one is never read here:
        // serialize guards or refuses it.
        @Override
        public boolean isEmpty(SerializationContext provider, Object value) {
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
        public void serialize(Object value, JsonGenerator output, SerializationContext provider) {
            write(value, output, provider, null);
        }

        @Override
        public void serializeWithType(Object value, JsonGenerator output, SerializationContext provider,
                TypeSerializer type) {
            write(value, output, provider, type);
        }

        private void write(Object value, JsonGenerator output, SerializationContext provider, TypeSerializer type) {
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
                throw DatabindException.from(output, invalid.getMessage(), invalid);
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

    // Guard before view/filter delegation. The provider carries a join through containers for one call only.
    private static final class GuardedBean extends BeanSerializer {
        private final Selections registry;
        private final Model model;
        private final Property[] mapping;
        private final Class<?>[] bounds;
        private final Visit visit;

        GuardedBean(BeanSerializerBase source, Selections registry, Model model,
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

        // Separately delegated accessors may have no entry in findProperties().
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

        void validate(SerializationContext provider, Path path, Set<Visit> ancestors) throws DatabindException {
            for (int i = 0; i < mapping.length; i++) {
                var property = mapping[i];
                var next = Path.descend(path, model, property);
                Model target = registry.target(property);
                if (target == null) {
                    continue;
                }
                var writer = _props[i];
                var custom = writer.getAnnotation(JsonSerialize.class);
                if (custom != null && (custom.using() != ValueSerializer.None.class
                        || custom.contentUsing() != ValueSerializer.None.class
                        || custom.converter() != tools.jackson.databind.util.Converter.None.class
                        || custom.contentConverter() != tools.jackson.databind.util.Converter.None.class)) {
                    continue;
                }
                // Validate the gate assigned to this edge, else the contextual bean Jackson resolves for it,
                // including ignorals.
                var nested = writer.getSerializer() instanceof ScopedBean assigned && assigned.registry == registry
                        ? assigned : provider.findPrimaryPropertySerializer(target.type(), writer);
                if (nested instanceof ScopedBean bean) {
                    bean.validate(provider, target, next, ancestors);
                }
            }
        }

        @Override
        protected void _serializePropertiesNoView(Object bean, JsonGenerator output, SerializationContext provider,
                BeanPropertyWriter[] writers) {
            writeProperties(bean, output, provider, null);
        }

        @Override
        protected void _serializePropertiesMaybeView(Object bean, JsonGenerator output, SerializationContext provider,
                BeanPropertyWriter[] writers) {
            writeProperties(bean, output, provider, null);
        }

        @Override
        protected void _serializePropertiesFiltered(Object bean, JsonGenerator output, SerializationContext provider,
                Object filterId) {
            writeProperties(bean, output, provider, findPropertyFilter(provider, filterId, bean));
        }

        private void writeProperties(Object bean, JsonGenerator output, SerializationContext provider,
                PropertyFilter filter) {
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
                        writer.serializeAsProperty(bean, output, provider);
                    } else {
                        filter.serializeAsProperty(bean, output, provider, writer);
                    }
                    if (previous != next) {
                        provider.setAttribute(registry, previous);
                    }
                }
            } catch (Exception failure) {
                if (i < 0 || i == writers.length) {
                    throw DatabindException.from(output, failure.getMessage(), failure);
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
