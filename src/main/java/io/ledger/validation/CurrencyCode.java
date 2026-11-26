package io.ledger.validation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

/**
 * The value must be an ISO 4217 currency code known to {@link java.util.Currency}, e.g. "IDR".
 * {@code null} is considered valid; combine with {@code @NotNull}.
 */
@Documented
@Constraint(validatedBy = CurrencyCodeValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface CurrencyCode {

    String message() default "must be an ISO 4217 currency code, e.g. IDR";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
