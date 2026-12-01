package fu.se184491.loadmaster_be.commitment;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;

import java.util.Set;
import java.util.TreeSet;

/** Bean Validation without a Spring context: the same annotations the controllers enforce with {@code @Valid}. */
final class CommitmentValidation {

    private static final ValidatorFactory FACTORY = Validation.byDefaultProvider()
            .configure()
            .messageInterpolator(new ParameterMessageInterpolator())
            .buildValidatorFactory();

    private CommitmentValidation() {
    }

    static Validator validator() {
        return FACTORY.getValidator();
    }

    /** Names of the fields that violate a constraint, sorted. */
    static Set<String> invalidFields(Object request) {
        Set<String> fields = new TreeSet<>();
        for (ConstraintViolation<Object> violation : validator().validate(request)) {
            fields.add(violation.getPropertyPath().toString());
        }
        return fields;
    }
}
