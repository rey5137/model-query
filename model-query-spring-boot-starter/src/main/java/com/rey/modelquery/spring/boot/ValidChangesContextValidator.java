package com.rey.modelquery.spring.boot;

import com.rey.modelquery.jpa.ValidChangesValidator;
import jakarta.validation.Validator;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * Hands each {@code ValidChangesValidator} Spring creates in this context the context's {@code Validator}, so a change
 * set's field constraints are checked with the application's constraint validators and messages (R-SPR-24). The bean is
 * looked up on the first validation, so nothing else is created before it. The context's own beans decide: a parent's
 * counts only where the context has none, level by level, as {@code BeanFactory.getBean(Class)} resolves.
 *
 * @implSpec R-SPR-24, D-401
 */
final class ValidChangesContextValidator implements BeanPostProcessor, Supplier<Validator> {

    private static final Logger LOG = Logger.getLogger(ValidChangesContextValidator.class.getName());

    private final BeanFactory beanFactory;

    /** Empty when the context has no one validator; {@code null} until looked up. */
    private final AtomicReference<Optional<Validator>> found = new AtomicReference<>();

    ValidChangesContextValidator(BeanFactory beanFactory) {
        this.beanFactory = beanFactory;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof ValidChangesValidator validator) {
            validator.validator(this);
        }
        return bean;
    }

    @Override
    public Validator get() {
        Optional<Validator> validator = found.get();
        if (validator != null) {
            return validator.orElse(null);
        }
        // No lock of our own around the bean factory: a thread creating a singleton holds Spring's and may ask us.
        String[] several = {};
        try {
            validator = Optional.of(beanFactory.getBean(Validator.class));
        } catch (NoUniqueBeanDefinitionException e) {
            validator = Optional.empty();
            several = e.getBeanNamesFound().toArray(String[]::new);
        } catch (NoSuchBeanDefinitionException e) {
            validator = Optional.empty();
        }
        if (!found.compareAndSet(null, validator)) {
            return found.get().orElse(null);
        }
        if (several.length > 0) {
            LOG.log(Level.WARNING, "@ValidChanges checks field constraints with the default ValidatorFactory: the"
                    + " context has several Validator beans and no primary one: " + String.join(", ", several));
        }
        return validator.orElse(null);
    }
}
