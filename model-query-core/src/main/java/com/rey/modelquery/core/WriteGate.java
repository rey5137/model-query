package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** The decision for each mapping fact and write form, independent of provider and database (R-WRT-54). */
@EngineFacing
@Incubating
public final class WriteGate {

    /** The operation being checked, independent of chunking and returning (R-WRT-54). */
    public enum Form {
        UPDATE, DELETE, UPDATE_ENTITIES, DELETE_ENTITIES, VALUES, SELECT, DO_UPDATE, DO_NOTHING, PERSIST
    }

    enum Decision {
        RUN, REFUSE, DOCUMENTED
    }

    private static final Map<WriteTrait.Kind, Map<Form, Decision>> RULES = Map.of(
            WriteTrait.Kind.ABSTRACT, Map.of(
                    Form.UPDATE, Decision.RUN,
                    Form.DELETE, Decision.RUN,
                    Form.UPDATE_ENTITIES, Decision.RUN,
                    Form.DELETE_ENTITIES, Decision.RUN,
                    Form.VALUES, Decision.REFUSE,
                    Form.SELECT, Decision.REFUSE,
                    Form.DO_UPDATE, Decision.REFUSE,
                    Form.DO_NOTHING, Decision.REFUSE,
                    Form.PERSIST, Decision.REFUSE),
            WriteTrait.Kind.MULTIPLE_TABLES, Map.of(
                    Form.UPDATE, Decision.RUN,
                    Form.DELETE, Decision.RUN,
                    Form.UPDATE_ENTITIES, Decision.RUN,
                    Form.DELETE_ENTITIES, Decision.RUN,
                    Form.VALUES, Decision.REFUSE,
                    Form.SELECT, Decision.REFUSE,
                    Form.DO_UPDATE, Decision.REFUSE,
                    Form.DO_NOTHING, Decision.REFUSE,
                    Form.PERSIST, Decision.RUN));

    private WriteGate() {}

    static Decision decision(WriteTrait.Kind kind, Form form) {
        return RULES.getOrDefault(kind, Map.of()).get(form);
    }

    /** Checks every listed decision before the first flush or statement, skipping gaps (R-WRT-54, R-ERR-07). */
    public static void check(Class<?> entity, Form form, List<WriteTrait> traits) {
        check(entity, form, traits, kind -> decision(kind, form));
    }

    static void check(Class<?> entity, Form form, List<WriteTrait> traits,
            Function<WriteTrait.Kind, Decision> decisions) {
        WriteTrait refused = null;
        for (WriteTrait trait : traits) {
            if (decisions.apply(trait.kind()) != Decision.REFUSE) {
                continue;
            }
            // An abstract root cannot be persisted either, regardless of the order of the facts.
            if (trait.kind() == WriteTrait.Kind.ABSTRACT) {
                String fix = form == Form.DO_UPDATE
                        ? "Update the concrete subclass. If no row changed, insert it or use persist(...)"
                        : "Insert a concrete subclass written through one table, or use persist(...) "
                                + "on the concrete subclass";
                throw new ModelQueryDefinitionException(MqCode.MQ1805, entity.getSimpleName()
                        + ": the target is abstract. The mapping cannot create an instance of it. " + fix);
            }
            if (refused == null) {
                refused = trait;
            }
        }
        if (refused != null) {
            String fix = WriteTrait.TABLE_PER_CLASS.equals(refused.detail())
                    ? "insert the concrete leaf entity if that is the intended type, or use persist(...)"
                    : "use persist(...)";
            throw new ModelQueryDefinitionException(MqCode.MQ1805, entity.getSimpleName()
                    + ": the root is mapped with " + refused.detail() + " and written through several tables. "
                    + "A bulk insert can report success while losing named values. To store the row, " + fix);
        }
    }
}
