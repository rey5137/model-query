package com.rey.modelquery.tck.spr;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.Assignment;
import com.rey.modelquery.core.Changes;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ValidChanges;
import com.rey.modelquery.spring.boot.ModelQueryAutoConfiguration;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.MessageInterpolator;
import jakarta.validation.Payload;
import jakarta.validation.Validator;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * The starter gives {@code @ValidChanges} the context's {@code Validator}, so a change set is checked with the
 * application's constraint validators and messages (R-SPR-24, D-401).
 */
class ValidChangesStarterTest {

    /** A constraint whose validator needs a bean, so only the application's validator can run it. */
    @Target(ElementType.FIELD)
    @Retention(RetentionPolicy.RUNTIME)
    @Constraint(validatedBy = AllowedValidator.class)
    @interface Allowed {
        String message() default "not allowed";

        Class<?>[] groups() default {};

        Class<? extends Payload>[] payload() default {};
    }

    /** The bean {@link AllowedValidator} asks. */
    record AllowList(String allowed) {}

    public static final class AllowedValidator implements ConstraintValidator<Allowed, String> {

        @Autowired
        private AllowList allowList;

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            // Without injection the default factory reaches this with no list.
            return allowList != null && allowList.allowed().equals(value);
        }
    }

    static final class NotePatch {
        @Allowed
        String note;
    }

    /** Never resolved against a persistence unit: the validator reads only the columns' properties. */
    static final class NoteEntity {}

    private static final ColumnField<NotePatch, NoteEntity, String> NOTE = ColumnField
            .of(NotePatch.class, TableField.root(NoteEntity.class), "note", String.class)
            .named("note");

    @ValidChanges(NotePatch.class)
    record NotePatchChanges(String note) implements Changes<NotePatch> {

        @Override
        public boolean isSet(ColumnField<NotePatch, ?, ?> column) {
            return NOTE.equals(column);
        }

        @Override
        public Changes<NotePatch> unset(ColumnField<NotePatch, ?, ?> column) {
            return this;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public List<Assignment<NotePatch, ?>> assignments() {
            return List.of(Assignment.of(NOTE, note));
        }
    }

    /** Answers every template with one message, so the context's interpolator is told apart. */
    private record Fixed(String message) implements MessageInterpolator {
        @Override
        public String interpolate(String template, Context context) {
            return message;
        }

        @Override
        public String interpolate(String template, Context context, Locale locale) {
            return message;
        }
    }

    private static LocalValidatorFactoryBean validatorSaying(String message) {
        var bean = new LocalValidatorFactoryBean();
        bean.setMessageInterpolator(new Fixed(message));
        return bean;
    }

    @Configuration(proxyBeanMethods = false)
    static class FirstApplication {
        @Bean
        AllowList allowList() {
            return new AllowList("first");
        }

        @Bean
        LocalValidatorFactoryBean validator() {
            return validatorSaying("first says no");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class SecondApplication {
        @Bean
        AllowList allowList() {
            return new AllowList("second");
        }

        @Bean
        LocalValidatorFactoryBean validator() {
            return validatorSaying("second says no");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoValidators {
        @Bean
        LocalValidatorFactoryBean oneValidator() {
            return validatorSaying("one");
        }

        @Bean
        LocalValidatorFactoryBean otherValidator() {
            return validatorSaying("other");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class LazyValidator {
        @Bean
        @Lazy
        LocalValidatorFactoryBean validator() {
            return validatorSaying("lazy");
        }
    }

    private final ApplicationContextRunner starter =
            new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(ModelQueryAutoConfiguration.class));

    private static List<String> messages(Validator validator, String note) {
        return validator.validate(new NotePatchChanges(note)).stream()
                .map(ConstraintViolation::getMessage)
                .toList();
    }

    /** The warnings the starter's supplier logs while {@code action} runs. */
    private static List<String> warnings(Runnable action) {
        var records = new ArrayList<String>();
        var handler = new Handler() {
            @Override
            public void publish(LogRecord entry) {
                records.add(entry.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger logger = Logger.getLogger("com.rey.modelquery.spring.boot.ValidChangesContextValidator");
        logger.addHandler(handler);
        try {
            action.run();
        } finally {
            logger.removeHandler(handler);
        }
        return records;
    }

    @Test
    void ac_spr_34_a_change_set_is_checked_by_the_contexts_validator_and_messages() {
        starter.withUserConfiguration(FirstApplication.class).run(context -> {
            Validator validator = context.getBean(Validator.class);

            assertThat(messages(validator, "first")).isEmpty();
            assertThat(messages(validator, "second")).containsExactly("first says no");
        });
    }

    @Test
    void ac_spr_34_the_validator_bean_is_not_created_before_a_change_set_is_validated() {
        starter.withUserConfiguration(LazyValidator.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBeanFactory().containsSingleton("validator")).isFalse();
        });
    }

    @Test
    void ac_spr_34_two_open_contexts_each_use_their_own_validator() {
        starter.withUserConfiguration(FirstApplication.class).run(first -> starter
                .withUserConfiguration(SecondApplication.class).run(second -> {
                    Validator one = first.getBean(Validator.class);
                    Validator two = second.getBean(Validator.class);
                    for (int round = 0; round < 2; round++) {
                        assertThat(messages(one, "first")).isEmpty();
                        assertThat(messages(two, "first")).containsExactly("second says no");
                        assertThat(messages(one, "second")).containsExactly("first says no");
                        assertThat(messages(two, "second")).isEmpty();
                    }
                }));
    }

    @Test
    void ac_spr_34_a_parent_contexts_validator_counts() {
        starter.withUserConfiguration(FirstApplication.class).run(parent -> starter.withParent(parent).run(child -> {
            assertThat(messages(child.getBean(Validator.class), "second")).containsExactly("first says no");
        }));
    }

    @Test
    void ac_spr_34_without_a_validator_bean_the_default_factory_is_used_and_nothing_is_logged() {
        starter.run(context -> assertThat(warnings(() -> {
            try (var factory = new LocalValidatorFactoryBean()) {
                factory.setApplicationContext(context);
                factory.afterPropertiesSet();
                // The default factory runs AllowedValidator with no bean injected.
                assertThat(messages(factory, "first")).containsExactly("not allowed");
            }
        })).isEmpty());
    }

    @Test
    void ac_spr_34_several_validators_without_a_primary_fall_back_with_one_warning() {
        starter.withUserConfiguration(TwoValidators.class).run(context -> {
            Validator one = context.getBean("oneValidator", Validator.class);

            List<String> logged = warnings(() -> {
                assertThat(messages(one, "first")).containsExactly("one");
                assertThat(messages(one, "first")).containsExactly("one");
            });

            assertThat(logged).singleElement().asString().contains("oneValidator", "otherValidator");
        });
    }

    @Test
    void ac_spr_34_several_validators_of_the_contexts_own_do_not_fall_through_to_the_parents() {
        starter.withUserConfiguration(FirstApplication.class).run(parent -> starter.withParent(parent)
                .withUserConfiguration(TwoValidators.class)
                .run(child -> {
                    List<String> logged = warnings(() -> {
                        try (var factory = new LocalValidatorFactoryBean()) {
                            factory.setApplicationContext(child);
                            factory.afterPropertiesSet();
                            assertThat(messages(factory, "second")).containsExactly("not allowed");
                        }
                    });

                    assertThat(logged).singleElement().asString().contains("oneValidator", "otherValidator");
                }));
    }

    /**
     * A thread creating a singleton holds Spring's singleton lock and asks for the validator while another thread's
     * first lookup waits for that lock. A lock of the supplier's own would deadlock them.
     */
    @Test
    void ac_spr_34_the_first_lookup_holds_no_lock_while_the_bean_factory_is_asked() throws Exception {
        var context = new AnnotationConfigApplicationContext();
        var holding = new CountDownLatch(1);
        var looked = new CompletableFuture<Validator>();
        var looker = daemon(looked, () -> supplier(context).get());
        context.register(ModelQueryAutoConfiguration.class, LazyValidator.class);
        context.registerBean("holder", String.class, () -> {
            holding.countDown();
            awaitBlockedInTheBeanFactory(looker);
            supplier(context).get();
            return "held";
        }, definition -> definition.setLazyInit(true));
        context.refresh();
        var held = new CompletableFuture<Object>();
        daemon(held, () -> context.getBean("holder")).start();
        assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();
        looker.start();

        assertThat(held.get(10, TimeUnit.SECONDS)).isEqualTo("held");
        assertThat(looked.get(10, TimeUnit.SECONDS)).isSameAs(context.getBean(Validator.class));
        // Not reached on a deadlock, where closing would wait for the same lock.
        context.close();
    }

    @SuppressWarnings("unchecked")
    private static Supplier<Validator> supplier(ApplicationContext context) {
        return (Supplier<Validator>) context.getBean("modelQueryValidChangesValidator");
    }

    /** A daemon thread, so a deadlocked one doesn't keep the JVM up. */
    private static <T> Thread daemon(CompletableFuture<T> result, Supplier<T> work) {
        var thread = new Thread(() -> {
            try {
                result.complete(work.get());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        thread.setDaemon(true);
        return thread;
    }

    private static void awaitBlockedInTheBeanFactory(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (thread.getState() != Thread.State.WAITING
                || Arrays.stream(thread.getStackTrace())
                        .noneMatch(frame -> frame.getClassName().endsWith("DefaultSingletonBeanRegistry"))) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("the other thread never waited for the singleton lock");
            }
            Thread.onSpinWait();
        }
    }

    @Test
    void ac_spr_34_without_bean_validation_on_the_class_path_the_application_still_starts() {
        starter.withClassLoader(new FilteredClassLoader("jakarta.validation")).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean("modelQueryValidChangesValidator");
        });
        starter.run(context -> assertThat(context).hasBean("modelQueryValidChangesValidator"));
    }
}
