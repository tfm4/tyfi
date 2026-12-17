package local.household.finance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

class SecurityPhase2Test {
  private final String root = Base64.getEncoder().encodeToString(new byte[32]);

  @Test
  void rotatesLegacyTokensAndAuthenticatesV2() {
    JdbcTemplate db = mock(JdbcTemplate.class);
    TokenVault vault = new TokenVault(root, db);
    UUID connection = UUID.randomUUID();
    String legacy = new TokenVault(root).encrypt(connection, "test-token");
    when(db.queryForList("select id,encrypted_token from connection order by id for update"))
        .thenReturn(List.of(Map.of("id", connection, "encrypted_token", legacy)));
    final Map<String, Object> active = new HashMap<>();
    final String[] ciphertext = {null};
    doAnswer(
            call -> {
              active.put("id", call.getArgument(1));
              active.put("wrapped_key", call.getArgument(2));
              return 1;
            })
        .when(db)
        .update(
            eq("insert into token_keyring(id,wrapped_key,active) values(?,?,false)"),
            any(UUID.class),
            anyString());
    doAnswer(
            call -> {
              ciphertext[0] = call.getArgument(1);
              return 1;
            })
        .when(db)
        .update(
            eq("update connection set encrypted_token=? where id=?"), anyString(), any(UUID.class));
    assertEquals(1, vault.rotate());
    when(db.queryForObject(
            eq("select wrapped_key from token_keyring where id=?"),
            eq(String.class),
            any(UUID.class)))
        .thenAnswer(call -> active.get("wrapped_key"));
    when(db.queryForList("select id,wrapped_key from token_keyring where active"))
        .thenReturn(List.of(active));
    assertTrue(ciphertext[0].startsWith("v2:"));
    assertEquals("test-token", vault.decrypt(connection, ciphertext[0]));
    assertEquals("new-token", vault.decrypt(connection, vault.encrypt(connection, "new-token")));
    assertThrows(
        IllegalStateException.class, () -> vault.decrypt(UUID.randomUUID(), ciphertext[0]));
    String[] parts = ciphertext[0].split(":", 3);
    byte[] bytes = Base64.getDecoder().decode(parts[2]);
    bytes[bytes.length - 1] ^= 1;
    assertThrows(
        IllegalStateException.class,
        () ->
            vault.decrypt(
                connection,
                parts[0] + ":" + parts[1] + ":" + Base64.getEncoder().encodeToString(bytes)));
    assertEquals("test-token", vault.decrypt(connection, legacy));
    verify(db).execute("select pg_advisory_xact_lock(418204)");
    verify(db).execute("select pg_advisory_xact_lock_shared(418204)");
  }

  @Test
  void passwordChangeChecksCurrentPasswordBeforeUpdatingEpoch() {
    JdbcTemplate db = mock(JdbcTemplate.class);
    BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    when(db.queryForObject(
            "select password_hash from household where id=1 for update", String.class))
        .thenReturn(encoder.encode("old-password-value"));
    var controller = new HouseholdSettingsController(db, encoder, new TokenVault(root));
    assertThrows(
        ResponseStatusException.class,
        () ->
            controller.password(
                new HouseholdSettingsController.PasswordChange("incorrect", "new-password-value")));
    verify(db, never()).update(anyString(), any(Object[].class));
    controller.password(
        new HouseholdSettingsController.PasswordChange("old-password-value", "new-password-value"));
    verify(db)
        .update(
            eq(
                "update household set password_hash=?,credential_version=credential_version+1 where"
                    + " id=1"),
            argThat((String hash) -> encoder.matches("new-password-value", hash)));
  }

  @Test
  void oldEpochSessionIsRejectedAndInvalidated() throws Exception {
    JdbcTemplate db = mock(JdbcTemplate.class);
    when(db.queryForObject("select credential_version from household where id=1", Long.class))
        .thenReturn(2L);
    var request = new MockHttpServletRequest();
    var session = new MockHttpSession();
    session.setAttribute("householdCredentialVersion", 1L);
    request.setSession(session);
    var response = new MockHttpServletResponse();
    var chain = new MockFilterChain();
    var user = new SecurityConfig.HouseholdUser("household", "unused", 1);
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
    try {
      new SecurityConfig.CredentialEpochFilter(db).doFilter(request, response, chain);
      assertEquals(401, response.getStatus());
      assertTrue(session.isInvalid());
      assertNull(chain.getRequest());
      assertNull(SecurityContextHolder.getContext().getAuthentication());
    } finally {
      SecurityContextHolder.clearContext();
    }
  }
}
