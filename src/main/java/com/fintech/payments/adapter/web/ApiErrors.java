package com.fintech.payments.adapter.web;

import com.fintech.payments.inbound.app.IngressConflictException;
import com.fintech.payments.outbound.app.QuoteNotUsableException;
import com.fintech.payments.runtime.Commands;
import com.fintech.payments.ports.LedgerDifferences;
import com.fintech.payments.shared.IdempotencyKeyReusedException;
import com.fintech.payments.shared.NotFoundException;
import com.fintech.payments.shared.RefusedRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Tells callers what to do next. 4xx: nothing was done, change the request. 5xx: the payment may
 * be under way, so repeat the same request with the same idempotency key.
 */
@RestControllerAdvice
public class ApiErrors extends ResponseEntityExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler
    ProblemDetail notFound(NotFoundException failure) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, failure.getMessage());
    }

    @ExceptionHandler
    ProblemDetail refused(RefusedRequestException failure) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, failure.getMessage());
    }

    @ExceptionHandler({IdempotencyKeyReusedException.class, QuoteNotUsableException.class, IngressConflictException.class,
            LedgerDifferences.ChangedSinceReadException.class})
    ProblemDetail conflict(RuntimeException failure) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, failure.getMessage());
    }

    /** Neither the caller nor the log gets the message: it may name tables, hosts, or accounts. The log gets where it happened. */
    @ExceptionHandler
    ProblemDetail unexpected(RuntimeException failure) {
        if (Commands.retriable(failure)) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "busy; send the same request again");
        }
        LOG.error("request failed", new Unexpected(failure));
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "failed; send the same request again to learn the outcome");
    }

    /** The kind and the place of a failure and of what caused it, without their messages. */
    static final class Unexpected extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Unexpected(Throwable failure) {
            super(failure.getClass().getName(), failure.getCause() == null || failure.getCause() == failure ? null : new Unexpected(failure.getCause()));
            setStackTrace(failure.getStackTrace());
        }
    }
}
