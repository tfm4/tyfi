package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class TokenVaultTest {
  @Test
  void authenticatedEncryptionIsRandomAndBoundToConnection() {
    var vault = new TokenVault(Base64.getEncoder().encodeToString(new byte[32]));
    UUID id = UUID.randomUUID();
    String a = vault.encrypt(id, "sensitive-test-token"),
        b = vault.encrypt(id, "sensitive-test-token");
    assertNotEquals(a, b);
    assertFalse(a.contains("sensitive-test-token"));
    assertEquals("sensitive-test-token", vault.decrypt(id, a));
    assertThrows(IllegalStateException.class, () -> vault.decrypt(UUID.randomUUID(), a));
    byte[] tampered = Base64.getDecoder().decode(a.substring(3));
    tampered[tampered.length - 1] ^= 1;
    assertThrows(
        IllegalStateException.class,
        () -> vault.decrypt(id, "v1:" + Base64.getEncoder().encodeToString(tampered)));
  }

  @Test
  void rejectsInvalidKey() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new TokenVault(Base64.getEncoder().encodeToString(new byte[16])));
  }
}
