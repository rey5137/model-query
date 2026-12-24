package com.rey.modelquery.test;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.Filters;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** Every {@link Filters} operator has a matcher of the same name and shape (R-INS-07). */
class FilterMatchersCoverageTest {

    /** Not operators of their own: the first two only build a group, and {@code custom(label)} matches the last two. */
    private static final Set<String> EXEMPT = Set.of("when", "apply", "add", "isolated");

    @Test
    void ac_ins_36_every_filters_operator_has_a_matcher_of_its_shape() {
        List<Method> operators = Arrays.stream(Filters.class.getMethods())
                .filter(method -> !method.isSynthetic() && !Modifier.isStatic(method.getModifiers()))
                .filter(method -> !EXEMPT.contains(method.getName()))
                .toList();
        assertThat(operators).as("the walk of Filters").isNotEmpty();

        var missing = new ArrayList<String>();
        for (Method operator : operators) {
            boolean optional = takesOptional(operator);
            // An Optional overload corresponds to no matcher. A name with only Optional overloads, as range, is read as
            // its value form, so it still needs a matcher of that shape.
            if (optional && operators.stream().anyMatch(
                    other -> other.getName().equals(operator.getName()) && !takesOptional(other))) {
                continue;
            }
            List<Class<?>> shape = shape(operator);
            if (Arrays.stream(FilterMatchers.class.getMethods())
                    .noneMatch(factory -> factory.getName().equals(operator.getName())
                            && corresponds(shape, List.of(factory.getParameterTypes())))) {
                missing.add(operator.toGenericString());
            }
        }
        assertThat(missing).as("operators with no matcher").isEmpty();
    }

    private static boolean takesOptional(Method method) {
        return Arrays.asList(method.getParameterTypes()).contains(Optional.class);
    }

    /** The factory's parameters for {@code operator}: its own, with each group of filters as matchers. */
    private static List<Class<?>> shape(Method operator) {
        var shape = new ArrayList<Class<?>>();
        for (Type type : operator.getGenericParameterTypes()) {
            Class<?> raw = erase(type);
            if (raw == Optional.class) {
                raw = erase(((ParameterizedType) type).getActualTypeArguments()[0]);
            }
            boolean group = raw == UnaryOperator.class || raw == BiFunction.class || raw == List.class;
            if (!group) {
                shape.add(raw);
            } else if (shape.isEmpty() || shape.get(shape.size() - 1) != ConditionMatcher[].class) {
                shape.add(ConditionMatcher[].class);
            }
        }
        return shape;
    }

    /** Equal, or the factory takes inner matchers the operator has no group for, as {@code exists(path)} does. */
    private static boolean corresponds(List<Class<?>> shape, List<Class<?>> factory) {
        if (factory.equals(shape)) {
            return true;
        }
        return factory.size() == shape.size() + 1 && factory.get(shape.size()) == ConditionMatcher[].class
                && factory.subList(0, shape.size()).equals(shape);
    }

    private static Class<?> erase(Type type) {
        if (type instanceof Class<?> raw) {
            return raw;
        }
        if (type instanceof ParameterizedType parameterized) {
            return erase(parameterized.getRawType());
        }
        if (type instanceof WildcardType wildcard) {
            return erase(wildcard.getUpperBounds()[0]);
        }
        if (type instanceof TypeVariable<?> variable) {
            return erase(variable.getBounds()[0]);
        }
        return erase(((java.lang.reflect.GenericArrayType) type).getGenericComponentType()).arrayType();
    }
}
