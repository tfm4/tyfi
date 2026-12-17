package local.household.finance;

import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountRepository extends JpaRepository<Account, UUID> {
  java.util.List<Account> findAllByOrderByNameAsc();
}
