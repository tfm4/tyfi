package local.household.finance;

import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class ApiErrors {
  @ExceptionHandler({
    IllegalArgumentException.class,
    java.time.DateTimeException.class,
    MethodArgumentNotValidException.class
  })
  public ResponseEntity<Map<String, String>> invalid(Exception e) {
    return ResponseEntity.badRequest()
        .body(
            Map.of(
                "message",
                e instanceof MethodArgumentNotValidException
                    ? "Check required fields and their lengths."
                    : e.getClass() == IllegalArgumentException.class && e.getMessage() != null
                        ? e.getMessage()
                        : "Invalid input. Check amounts, dates, categories and account"
                            + " identifiers."));
  }

  @ExceptionHandler(DataIntegrityViolationException.class)
  public ResponseEntity<Map<String, String>> conflict() {
    return ResponseEntity.status(409)
        .body(
            Map.of(
                "message",
                "This update conflicts with existing financial records. No changes were saved."));
  }
}
