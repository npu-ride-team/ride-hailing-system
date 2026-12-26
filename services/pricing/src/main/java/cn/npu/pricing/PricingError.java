package cn.npu.pricing;

import java.util.Map;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

class PricingError extends RuntimeException {
    final int status;

    PricingError(int status, String message) {
        super(message);
        this.status = status;
    }

    static void check(boolean ok, int status, String message) {
        if (!ok) {
            throw new PricingError(status, message);
        }
    }
}

@RestControllerAdvice
class ErrorResponses {
    @ExceptionHandler(PricingError.class)
    ResponseEntity<?> business(PricingError error) {
        return ResponseEntity.status(error.status).body(Map.of("message", error.getMessage()));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<?> duplicate() {
        return ResponseEntity.status(409).body(Map.of("message", "业务记录与已有记录冲突"));
    }
}
