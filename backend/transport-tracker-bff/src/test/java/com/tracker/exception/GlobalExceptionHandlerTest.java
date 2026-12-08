package com.tracker.exception;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void routeNotFound_maps404() {
        ProblemDetail problem = handler.handleRouteNotFound(new RouteNotFoundException("NYC", "L"));

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(problem.getDetail()).contains("NYC").contains("L");
        assertThat(problem.getType().toString()).isEqualTo("/errors/route-not-found");
        assertThat(problem.getProperties()).containsKey("timestamp");
    }

    @Test
    void transitApiException_maps503WithRetryAfter() {
        ProblemDetail problem = handler.handleTransitApiException(new TransitApiException("upstream down"));

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
        assertThat(problem.getProperties()).containsEntry("retryAfterSeconds", 30);
        assertThat(problem.getType().toString()).isEqualTo("/errors/upstream-unavailable");
    }

    @Test
    void validationException_joinsFieldErrors() {
        BindingResult bindingResult = new BeanPropertyBindingResult(new Object(), "obj");
        bindingResult.rejectValue(null, "", "city must not be blank");
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);

        ProblemDetail problem = handler.handleValidation(ex);

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(problem.getType().toString()).isEqualTo("/errors/validation");
    }

    @Test
    void validationException_withNoFieldErrors_usesDefaultMessage() {
        BindingResult bindingResult = new BeanPropertyBindingResult(new Object(), "obj");
        MethodArgumentNotValidException ex = mock(MethodArgumentNotValidException.class);
        when(ex.getBindingResult()).thenReturn(bindingResult);

        ProblemDetail problem = handler.handleValidation(ex);

        assertThat(problem.getDetail()).isEqualTo("Validation failed");
    }

    @Test
    void missingParam_maps400() {
        MissingServletRequestParameterException ex =
                new MissingServletRequestParameterException("city", "String");

        ProblemDetail problem = handler.handleMissingParam(ex);

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(problem.getDetail()).contains("city");
        assertThat(problem.getType().toString()).isEqualTo("/errors/missing-parameter");
    }

    @Test
    void constraintViolation_maps400_namingTheParameter() {
        ConstraintViolation<?> violation = mock(ConstraintViolation.class);
        Path path = mock(Path.class);
        when(path.toString()).thenReturn("getTransitData.route");
        when(violation.getPropertyPath()).thenReturn(path);
        when(violation.getMessage()).thenReturn("must not be blank");

        ProblemDetail problem = handler.handleConstraintViolation(new ConstraintViolationException(Set.of(violation)));

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(problem.getDetail()).isEqualTo("route: must not be blank");
        assertThat(problem.getType().toString()).isEqualTo("/errors/validation");
    }

    @Test
    void constraintViolation_withNoViolations_usesDefaultMessage() {
        ProblemDetail problem = handler.handleConstraintViolation(new ConstraintViolationException(Set.of()));

        assertThat(problem.getDetail()).isEqualTo("Validation failed");
    }

    @Test
    void constraintViolation_pathWithoutDot_isUsedAsIs() {
        ConstraintViolation<?> violation = mock(ConstraintViolation.class);
        Path path = mock(Path.class);
        when(path.toString()).thenReturn("route");
        when(violation.getPropertyPath()).thenReturn(path);
        when(violation.getMessage()).thenReturn("must not be blank");

        ProblemDetail problem = handler.handleConstraintViolation(new ConstraintViolationException(Set.of(violation)));

        assertThat(problem.getDetail()).isEqualTo("route: must not be blank");
    }

    @Test
    void typeMismatch_maps400_namingParameterAndValue() {
        MethodArgumentTypeMismatchException ex = mock(MethodArgumentTypeMismatchException.class);
        when(ex.getName()).thenReturn("mode");
        when(ex.getValue()).thenReturn("PLANE");

        ProblemDetail problem = handler.handleTypeMismatch(ex);

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(problem.getDetail()).isEqualTo("Parameter 'mode' has invalid value 'PLANE'");
        assertThat(problem.getType().toString()).isEqualTo("/errors/invalid-parameter");
    }

    @Test
    void illegalArgument_maps400() {
        ProblemDetail problem = handler.handleIllegalArgument(new IllegalArgumentException("bad enum"));

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(problem.getDetail()).isEqualTo("bad enum");
        assertThat(problem.getType().toString()).isEqualTo("/errors/bad-request");
    }

    @Test
    void genericException_maps500() {
        ProblemDetail problem = handler.handleGeneric(new RuntimeException("unexpected"));

        assertThat(problem.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
        assertThat(problem.getDetail()).isEqualTo("An unexpected error occurred");
        assertThat(problem.getType().toString()).isEqualTo("/errors/internal");
    }
}
