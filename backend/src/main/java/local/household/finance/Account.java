package local.household.finance;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "account")
public class Account {
  @Id public UUID id;
  public UUID institutionId;
  public UUID connectionId;
  public String providerAccountId;
  public String name;
  public String ownerLabel;
  public String type;

  @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.CHAR)
  @Column(length = 3)
  public String currency;

  @Column(precision = 24, scale = 8)
  public BigDecimal balance;

  @Column(nullable = false, precision = 24, scale = 8)
  public BigDecimal creditBalance = BigDecimal.ZERO;

  @Column(precision = 24, scale = 8)
  public BigDecimal availableBalance;

  public String source;
  public String balanceSource = "MANUAL";
  public boolean included = true;
  public boolean archived;
  public Instant balanceAsOf;
  @Version public long version;

  protected Account() {}
}
