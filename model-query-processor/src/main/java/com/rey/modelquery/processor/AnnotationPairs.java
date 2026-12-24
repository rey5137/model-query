package com.rey.modelquery.processor;

import com.rey.modelquery.annotations.Aggregate;
import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Column;
import com.rey.modelquery.annotations.Computed;
import com.rey.modelquery.annotations.Depth;
import com.rey.modelquery.annotations.Discriminator;
import com.rey.modelquery.annotations.ExcludeFromDefaults;
import com.rey.modelquery.annotations.GroupBy;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.Subtype;
import com.rey.modelquery.annotations.Transient;
import com.rey.modelquery.annotations.Window;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.VariableElement;

/**
 * The pairs of field annotations where one would be silently ignored, which no other check of the pair refuses:
 * {@code MQ3204}, {@code MQ3032}, and on a {@code @SourceModel} {@code MQ3034} and {@code MQ3037}.
 * {@code @Child}'s are {@link ChildChecks}'.
 *
 * @implSpec R-PROC-36, R-PROC-37, R-PROC-38, R-PROC-51
 */
final class AnnotationPairs {

    private record Pairs(DiagnosticCode code, Class<? extends Annotation> annotation,
            List<Class<? extends Annotation>> ignored) {}

    private static final List<Pairs> PAIRS = List.of(
            new Pairs(DiagnosticCode.MQ3204, Join.class, List.of(Column.class, PrimaryKey.class)),
            new Pairs(DiagnosticCode.MQ3204, GroupBy.class, List.of(Transient.class, Window.class)),
            // Beside @Aggregate, @Computed, @Selected, @GroupBy and @Window it is refused by their own checks.
            new Pairs(DiagnosticCode.MQ3204, Transient.class, List.of(Column.class, PrimaryKey.class, Join.class,
                    ExcludeFromDefaults.class, Subtype.class)),
            new Pairs(DiagnosticCode.MQ3032, Window.class, List.of(Column.class, PrimaryKey.class, Transient.class,
                    Join.class, Aggregate.class, Computed.class, Discriminator.class)));

    private AnnotationPairs() {}

    /**
     * Reports each pair on {@code field}, and says whether its {@code @Window} is in one, so that the window is not
     * checked as well. An update or insert model refuses these annotations by themselves, and a model that is no
     * {@code @SourceModel} refuses {@code @Window} ({@code MQ3033}), so neither is reported twice.
     */
    static boolean check(ModelDefinition model, ModelDefinition.ModelField field, String where,
            Diagnostics diagnostics) {
        boolean window = false;
        VariableElement element = field.element();
        // An insert model refuses @Transient itself (MQ3502), and @Child's pairs are ChildChecks'.
        if (model.insertModel() || element.getAnnotation(Child.class) != null) {
            return window;
        }
        for (Pairs pairs : PAIRS) {
            // An update model refuses every other annotation here by itself, and only its @Transient hides one.
            if (element.getAnnotation(pairs.annotation()) == null
                    || !model.readModel() && pairs.annotation() != Transient.class) {
                continue;
            }
            for (Class<? extends Annotation> ignored : pairs.ignored()) {
                if (element.getAnnotation(ignored) == null
                        // A model that is no source refuses @Window (MQ3033).
                        || (ignored == Window.class || pairs.annotation() == Window.class) && !model.sourceModel()
                        // A joined-entity column's @Join is MQ3046.
                        || pairs.annotation() == Join.class && ignored == Column.class && !field.entityJoin().isEmpty()
                        // A @Discriminator needs its @PrimaryKey, so the discriminator is the one reported.
                        || ignored == PrimaryKey.class && field.discriminated()
                        // A model that writes refuses @Subtype itself (MQ3043).
                        || ignored == Subtype.class && !model.readModel()) {
                    continue;
                }
                diagnostics.error(element, pairs.code(), where + "@" + pairs.annotation().getSimpleName()
                        + " can't be combined with @" + ignored.getSimpleName());
                window |= pairs.annotation() == Window.class;
            }
        }
        if (model.sourceModel() && field.discriminated()) {
            checkConstant(field, Discriminator.class, DiagnosticCode.MQ3034, where, diagnostics);
        }
        if (model.sourceModel() && field.depth()) {
            checkConstant(field, Depth.class, DiagnosticCode.MQ3037, where, diagnostics);
        }
        return window;
    }

    /**
     * A source's {@code @Discriminator} and {@code @Depth} columns are read from no attribute, so of
     * {@code @Column} only the converter takes effect (R-PROC-37, R-PROC-38).
     */
    private static void checkConstant(ModelDefinition.ModelField field, Class<? extends Annotation> annotation,
            DiagnosticCode code, String where, Diagnostics diagnostics) {
        VariableElement element = field.element();
        String refused = where + "@" + annotation.getSimpleName() + " can't be combined with @";
        if (element.getAnnotation(Transient.class) != null) {
            diagnostics.error(element, code, refused + "Transient");
        }
        // A @Discriminator's is refused already: it needs a @PrimaryKey, which @Computed can't be beside.
        if (annotation == Depth.class && element.getAnnotation(Computed.class) != null) {
            diagnostics.error(element, code, refused + "Computed");
        }
        Column column = element.getAnnotation(Column.class);
        if (column == null) {
            return;
        }
        var ignored = new ArrayList<String>();
        if (!column.attribute().isEmpty()) {
            ignored.add("attribute");
        }
        if (field.treat() != null) {
            ignored.add("treat");
        }
        if (!column.entityJoin().isEmpty()) {
            ignored.add("entityJoin");
        }
        if (field.converter() == null) {
            diagnostics.error(element, code, refused + "Column");
        } else if (!ignored.isEmpty()) {
            diagnostics.error(element, code, refused + "Column(" + String.join(", ", ignored) + ")");
        }
    }
}
