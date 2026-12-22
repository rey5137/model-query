package com.rey.modelquery.audit;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.ChildLoad;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.Row;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.jpa.vendor.HandOffObserver;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import net.bytebuddy.pool.TypePool;

/**
 * Observes models handed off by the JPA executor and tags them with their selected columns (RFC 0026, R-INS-18).
 */
@Incubating
public final class AuditObserver implements HandOffObserver {

    // @Child has class retention. Resolve it once at handoff, never while handling an unselected read.
    private static final ClassValue<Set<String>> CHILDREN = new ClassValue<>() {
        @Override
        protected Set<String> computeValue(Class<?> model) {
            var children = new HashSet<String>();
            var seen = new HashSet<String>();
            try {
                for (Class<?> type = model; type != null && type != Object.class; type = type.getSuperclass()) {
                    var description = TypePool.Default.of(type.getClassLoader()).describe(type.getName());
                    if (!description.isResolved()) {
                        break;
                    }
                    for (var field : description.resolve().getDeclaredFields()) {
                        if (seen.add(field.getName())
                                && field.getDeclaredAnnotations().isAnnotationPresent(Child.class)) {
                            children.add(field.getName());
                        }
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // A loader can define a valid model but serve an unreadable class file. Keep the ordinary remedy.
                return Set.of();
            }
            return Set.copyOf(children);
        }
    };

    private static final Logger LOG = System.getLogger(AuditObserver.class.getName());
    private static final AtomicBoolean WARNED_MISSING_AGENT = new AtomicBoolean();
    private static final WeakIdentityMap<Object, Tag> TAGS = new WeakIdentityMap<>();
    /** The cause found for each class without hooks, so it is read and logged once. */
    private static final Map<Class<?>, String> MISSING_HOOKS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Class<?>, Set<String>> REFUSED_JOINS = Collections.synchronizedMap(new WeakHashMap<>());

    /** Creates an audit observer. */
    @Incubating
    public AuditObserver() {
        this(CallSiteCapture::capture);
    }

    private final Supplier<CallSiteCapture.Site> capture;

    AuditObserver(Supplier<CallSiteCapture.Site> capture) {
        this.capture = capture;
    }

    /** Looks up the audit tag for {@code model}, or {@code null} if untagged. */
    static Tag tagOf(Object model) {
        return model != null ? TAGS.get(model) : null;
    }

    static void clearMissingHooks() {
        MISSING_HOOKS.clear();
        REFUSED_JOINS.clear();
    }

    private static final ThreadLocal<Call> CALL = new ThreadLocal<>();

    private record TagKey(String method, String prefix, Class<?> model, BitSet selected) {}

    private static final class Call {
        private final CallSiteCapture.Site site;
        private final IdentityHashMap<ModelQuery<?, ?, ?>, Map<TagKey, Tag>> tags = new IdentityHashMap<>();

        private Call(CallSiteCapture.Site site) {
            this.site = site;
        }
    }

    private static void restore(Call previous) {
        if (previous == null) {
            CALL.remove();
        } else {
            CALL.set(previous);
        }
    }

    /** Active only with the agent attached; without it, one warning and the executor keeps no rows (D-242). */
    @Override
    @Incubating
    public boolean active() {
        if (AuditAgent.isInstalled() && !AuditAgent.disabled()) {
            return true;
        }
        if (!AuditAgent.disabled()) {
            warnMissingAgent();
        }
        return false;
    }

    private static void warnMissingAgent() {
        if (WARNED_MISSING_AGENT.compareAndSet(false, true)) {
            LOG.log(Level.WARNING, "model-query-select-audit is on the classpath without its agent; audit is disabled");
        }
    }

    @Override
    @Incubating
    public Scope openCall() {
        if (!AuditAgent.isInstalled()) {
            return Scope.NONE;
        }
        Call previous = CALL.get();
        Call opened = previous == null ? new Call(capture.get()) : previous;
        CALL.set(opened);
        return new Scope() {
            @Override
            @Incubating
            public Scope enter() {
                Call workerPrevious = CALL.get();
                CALL.set(opened);
                return () -> restore(workerPrevious);
            }

            @Override
            @Incubating
            public void close() {
                restore(previous);
                if (previous == null) {
                    synchronized (opened) {
                        opened.tags.clear();
                    }
                }
            }
        };
    }

    @Override
    @Incubating
    public void handedOff(ModelQuery<?, ?, ?> query, Optional<ChildLoad<?, ?>> child, List<?> models,
            List<Row> rows) {
        if (!AuditAgent.isInstalled()) {
            warnMissingAgent();
            return;
        }
        String unapplied = ReadTransformer.unappliedSeams();
        if (unapplied != null) {
            throw new IllegalStateException("select-audit engine seams loaded without their hooks (D-241): "
                    + unapplied + "; a core or jpa refactor renamed one, or the agent attached after the class loaded");
        }
        if (models.isEmpty()) {
            return;
        }
        Call call = CALL.get();
        if (call == null) {
            call = new Call(capture.get());
        }
        if (call.site == null) {
            return;
        }
        ModelProperties props = ModelProperties.of(query, models.get(0).getClass());
        if (props == null) {
            return;
        }
        String method = child.map(load -> "child " + load.field().name() + " select "
                + props.describeSelect(query.select())).orElse(call.site.method());
        SelectField<?, ?> engineKey = child.flatMap(load -> load.field().foreignKey()).orElse(null);
        synchronized (call) {
            Map<TagKey, Tag> tags = call.tags.computeIfAbsent(query, ignored -> new HashMap<>());
            for (int i = 0; i < models.size(); i++) {
                tagModel(models.get(i), rows.get(i), query, props, engineKey, tags, call.site.callSite(), method,
                        call.site.test());
            }
        }
    }

    private void tagModel(Object model, Row row, ModelQuery<?, ?, ?> query, ModelProperties props,
            SelectField<?, ?> engineKey, Map<TagKey, Tag> tags, String callSite, String method, String test) {
        TagKey key = new TagKey(method, props.prefix(), model.getClass(), props.selectionBitSet(query, row));
        Tag tag = tags.computeIfAbsent(key, ignored -> {
            Tag created = new Tag(callSite, method, query.select(), props.describeSelect(query.select()),
                    model.getClass().getName(), key.selected(), props.propertyBits(), props.mapped(),
                    props.constants(), props.requestedProperties(query, engineKey), CHILDREN.get(model.getClass()));
            ReadEvents.recordCall(created, test);
            return created;
        });
        props.recordMappingReads(tag, row);
        if (!ReadTransformer.hooked(model.getClass())) {
            notObserved(tag, model.getClass(), callSite, method);
        }
        for (String property : props.joins().keySet()) {
            if (!tag.isSelected(property)) {
                continue;
            }
            Object value = readJoin(model, property, callSite, method);
            if (value instanceof Optional<?> optional && optional.isPresent()) {
                Object nested = optional.get();
                tagModel(nested, row, query, props.nested(property, nested.getClass()), engineKey, tags, callSite,
                        method, test);
            }
        }
        TAGS.put(model, tag);
    }

    private static void notObserved(Tag tag, Class<?> model, String callSite, String method) {
        if (tag.callSiteStats() != null) {
            tag.callSiteStats().unobserved = true;
        }
        String cause = MISSING_HOOKS.get(model);
        if (cause == null) {
            cause = ReadTransformer.missingHookCause(model);
            if (MISSING_HOOKS.putIfAbsent(model, cause) == null) {
                warnNotObserved(model.getName(), callSite, method, cause);
            }
        }
        ReadEvents.recordMissingHook(model.getName(), "", callSite, method, cause);
    }

    /** The join's value without recording a read; a refused access is reported as not observed (R-INS-18). */
    static Object readJoin(Object model, String property, String callSite, String method) {
        Object value;
        ReadAccess.enterObjectMethod();
        try {
            value = ModelProperties.read(model, property);
        } finally {
            ReadAccess.exitObjectMethod();
        }
        if (value == ModelProperties.INACCESSIBLE) {
            joinRefused(model.getClass(), property, callSite, method);
        }
        return value;
    }

    private static void joinRefused(Class<?> owner, String join, String callSite, String method) {
        String cause = "not accessible by reflection";
        if (REFUSED_JOINS.computeIfAbsent(owner, ignored -> ConcurrentHashMap.newKeySet()).add(join)) {
            warnNotObserved(owner.getName() + "." + join, callSite, method, cause);
        }
        ReadEvents.recordMissingHook(owner.getName(), join, callSite, method, cause);
    }

    private static void warnNotObserved(String what, String callSite, String method, String cause) {
        LOG.log(Level.WARNING, "MODELS NOT OBSERVED (hook missing): " + what + " model of " + callSite + " " + method
                + ": " + cause + "; reads not recorded");
    }
}
