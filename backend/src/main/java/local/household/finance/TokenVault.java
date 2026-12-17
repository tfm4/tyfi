package local.household.finance;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class TokenVault {
  private final SecretKeySpec key;
  private final JdbcTemplate db;
  private static final SecureRandom RANDOM = new SecureRandom();

  public TokenVault(String encoded) {
    this(encoded, null);
  }

  @Autowired
  public TokenVault(@Value("${finance.encryption-key}") String encoded, JdbcTemplate db) {
    byte[] bytes = Base64.getDecoder().decode(encoded.trim());
    if (bytes.length != 32) throw new IllegalArgumentException("Token key must be 32 random bytes");
    key = new SecretKeySpec(bytes, "AES");
    Arrays.fill(bytes, (byte) 0);
    this.db = db;
  }

  @Transactional
  public String encrypt(UUID connection, String token) {
    try {
      if (db != null) {
        db.execute("select pg_advisory_xact_lock_shared(418204)");
        var active = db.queryForList("select id,wrapped_key from token_keyring where active");
        if (!active.isEmpty()) {
          var row = active.getFirst();
          UUID id = (UUID) row.get("id");
          return encryptV2(connection, token, id, unwrap(id, (String) row.get("wrapped_key")));
        }
      }
      return "v1:" + seal(key, connection.toString(), token.getBytes(StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new IllegalStateException("Token encryption failed");
    }
  }

  public String decrypt(UUID connection, String value) {
    try {
      if (value.startsWith("v1:"))
        return new String(
            open(key, connection.toString(), value.substring(3)), StandardCharsets.UTF_8);
      String[] parts = value.split(":", 3);
      if (parts.length != 3 || !parts[0].equals("v2") || db == null)
        throw new IllegalArgumentException();
      UUID id = UUID.fromString(parts[1]);
      String wrapped =
          db.queryForObject("select wrapped_key from token_keyring where id=?", String.class, id);
      return new String(
          open(unwrap(id, wrapped), connection.toString(), parts[2]), StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException("Token cannot be decrypted; reconnect provider");
    }
  }

  @Transactional
  public int rotate() {
    if (db == null) throw new IllegalStateException("Token rotation requires a database");
    db.execute("select pg_advisory_xact_lock(418204)");
    // Old keys are retained: a caller may persist a token after encrypt()'s transaction ends.
    var rows = db.queryForList("select id,encrypted_token from connection order by id for update");
    UUID id = UUID.randomUUID();
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    SecretKeySpec dataKey = new SecretKeySpec(bytes, "AES");
    String wrapped = seal(key, "token-key:" + id, bytes);
    Arrays.fill(bytes, (byte) 0);
    db.update("insert into token_keyring(id,wrapped_key,active) values(?,?,false)", id, wrapped);
    int count = 0;
    for (var row : rows) {
      String old = (String) row.get("encrypted_token");
      if (old == null) continue;
      UUID connection = (UUID) row.get("id");
      db.update(
          "update connection set encrypted_token=? where id=?",
          encryptV2(connection, decrypt(connection, old), id, dataKey),
          connection);
      count++;
    }
    db.update("update token_keyring set active=false where active");
    db.update("update token_keyring set active=true where id=?", id);
    return count;
  }

  private SecretKeySpec unwrap(UUID id, String wrapped) {
    byte[] bytes = open(key, "token-key:" + id, wrapped);
    try {
      if (bytes.length != 32) throw new IllegalArgumentException();
      return new SecretKeySpec(bytes, "AES");
    } finally {
      Arrays.fill(bytes, (byte) 0);
    }
  }

  private String encryptV2(UUID connection, String token, UUID id, SecretKeySpec dataKey) {
    return "v2:"
        + id
        + ":"
        + seal(dataKey, connection.toString(), token.getBytes(StandardCharsets.UTF_8));
  }

  private static String seal(SecretKeySpec key, String aad, byte[] plaintext) {
    try {
      byte[] nonce = new byte[12];
      RANDOM.nextBytes(nonce);
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
      cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
      byte[] encrypted = cipher.doFinal(plaintext);
      return Base64.getEncoder()
          .encodeToString(
              ByteBuffer.allocate(12 + encrypted.length).put(nonce).put(encrypted).array());
    } catch (Exception e) {
      throw new IllegalStateException("Token encryption failed");
    }
  }

  private static byte[] open(SecretKeySpec key, String aad, String value) {
    try {
      byte[] bytes = Base64.getDecoder().decode(value);
      if (bytes.length < 28) throw new IllegalArgumentException();
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Arrays.copyOf(bytes, 12)));
      cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
      return cipher.doFinal(Arrays.copyOfRange(bytes, 12, bytes.length));
    } catch (Exception e) {
      throw new IllegalStateException("Token cannot be decrypted; reconnect provider");
    }
  }
}
