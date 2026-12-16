package com.rey.modelquery.audit;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/** Classifies the first application or serializer frame of a model read. */
final class ReadSite {
    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final List<String> SERIALIZERS = List.of("com.fasterxml.jackson.", "tools.jackson.",
            "jakarta.json.", "javax.json.");
    private static volatile Rules cachedRules = new Rules("", List.of());

    private record Rules(String config, List<Rule> entries) {}

    record Site(String location, boolean serializer, boolean ignored) {}

    /** Stack walks taken, so a test can show a selected read takes none. */
    static final LongAdder CAPTURES = new LongAdder();

    private ReadSite() {}

    static Site capture(Class<?> model, String property) {
        String config = System.getProperty("modelquery.selectAudit.ignore", "");
        Rules rules = cachedRules;
        if (!rules.config().equals(config)) {
            rules = new Rules(config, Arrays.stream(config.split(",")).map(String::trim)
                    .filter(s -> !s.isEmpty()).map(Rule::parse).toList());
            cachedRules = rules;
        }
        for (Rule rule : rules.entries()) {
            if (rule.matchesProperty(model, property)) {
                return new Site("", false, true);
            }
        }
        CAPTURES.increment();
        var frame = WALKER.walk(frames -> frames.filter(candidate -> {
            String name = candidate.getClassName();
            Class<?> declaring = candidate.getDeclaringClass();
            return declaring != ReadSite.class && declaring != ReadAccess.class && declaring != Tag.class
                    && !declaring.isAssignableFrom(model) && !declaring.isHidden() && !name.startsWith("java.")
                    && !name.startsWith("jdk.") && !name.startsWith("sun.") && !name.contains("$$")
                    && !name.contains("$Access4Jackson");
        }).findFirst().orElse(null));
        if (frame != null) {
            String name = frame.getClassName();
            if (rules.entries().stream().anyMatch(rule -> rule.matchesFrame(name, frame.getMethodName()))) {
                return new Site("", false, true);
            }
            boolean serializer = SERIALIZERS.stream().anyMatch(name::startsWith);
            String source = frame.getFileName();
            String location = name + "." + frame.getMethodName()
                    + (source == null ? "" : "(" + source + (frame.getLineNumber() < 0
                            ? "" : ":" + frame.getLineNumber()) + ")");
            return new Site(location, serializer, false);
        }
        return new Site("unknown reader", false, false);
    }

    private record Rule(String owner, String member) {
        static Rule parse(String rule) {
            int separator = rule.indexOf('#');
            return separator < 0 ? new Rule(rule, null)
                    : new Rule(rule.substring(0, separator), rule.substring(separator + 1));
        }

        boolean matchesProperty(Class<?> model, String property) {
            if (!property.equals(member)) {
                return false;
            }
            for (Class<?> type = model; type != null; type = type.getSuperclass()) {
                if (type.getName().equals(owner)) {
                    return true;
                }
            }
            return false;
        }

        boolean matchesFrame(String className, String method) {
            if (member == null) {
                return className.startsWith(owner);
            }
            if (!owner.equals(className)) {
                return false;
            }
            String lambda = "lambda$" + member + "$";
            return method.equals(member) || (method.startsWith(lambda) && method.length() > lambda.length()
                    && method.substring(lambda.length()).chars().allMatch(Character::isDigit));
        }
    }
}
