package local.household.finance;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class FinanceApplication {
  public static void main(String[] args) {
    if (java.util.Arrays.asList(args).contains("--reset-household-password")) {
      PasswordRecovery.main(args);
      return;
    }
    SpringApplication.run(FinanceApplication.class, args);
  }
}
