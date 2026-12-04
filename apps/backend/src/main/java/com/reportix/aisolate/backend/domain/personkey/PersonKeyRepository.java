package com.reportix.aisolate.backend.domain.personkey;

import com.reportix.aisolate.backend.infrastructure.keys.CreatedKey;
import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import com.reportix.aisolate.backend.infrastructure.keys.KeySubject;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The {@code person_keys} table. A purpose is stored by its wire name. A subject no key is for is
 * an {@link IllegalArgumentException} before any statement: this is where a subject meets the
 * database, whose driver writes a lone surrogate as {@code ?}, another person's subject.
 */
@Repository
public class PersonKeyRepository {

  private final JdbcClient db;

  public PersonKeyRepository(JdbcClient db) {
    this.db = db;
  }

  public Optional<PersonKey> find(String subject, KeyPurpose purpose) {
    // a lone surrogate reaches the database as ?, and the row of the person whose subject holds
    // a ? in its place would answer
    KeySubject.require(subject);
    return db.sql(
            "SELECT key_id, subject, purpose, public_key, wrapped_key, provider, master_key_ref,"
                + " created_at FROM person_keys WHERE subject = ? AND purpose = ?")
        .params(subject, purpose.wire())
        .query(PersonKeyRepository::read)
        .optional();
  }

  /**
   * The key of this id, of whichever person and purpose; none for an id no key could have, which is
   * not sent: a null character in it would be the driver's refusal, not an answer.
   */
  public Optional<PersonKey> findByKeyId(String keyId) {
    if (keyId == null || !PersonKey.KEY_ID.matcher(keyId).matches()) {
      return Optional.empty();
    }
    return db.sql(
            "SELECT key_id, subject, purpose, public_key, wrapped_key, provider, master_key_ref,"
                + " created_at FROM person_keys WHERE key_id = ?")
        .param(keyId)
        .query(PersonKeyRepository::read)
        .optional();
  }

  /**
   * The keys of the purpose that this provider did not wrap under this master key, counted in the
   * table: nothing is read but the two columns that say who wrapped each.
   */
  public long countNotWrappedBy(KeyPurpose purpose, String provider, String masterKeyRef) {
    return db.sql(
            "SELECT count(*) FROM person_keys WHERE purpose = ?"
                + " AND (provider <> ? OR master_key_ref <> ?)")
        .params(purpose.wire(), provider, masterKeyRef)
        .query(Long.class)
        .single();
  }

  /** Stores nothing when the person already has a key for the purpose. */
  public void insertIfAbsent(
      String keyId, String subject, KeyPurpose purpose, CreatedKey created, String provider) {
    // a lone surrogate reaches the database as ?, and the key would be stored as another
    // person's, or dropped as a conflict with theirs
    KeySubject.require(subject);
    // one statement, and the table's own uniqueness decides: of the replicas that create a
    // person's first key together, one stores its row and the others store none
    db.sql(
            "INSERT INTO person_keys (key_id, subject, purpose, public_key, wrapped_key, provider,"
                + " master_key_ref) VALUES (?, ?, ?, ?, ?, ?, ?)"
                + " ON CONFLICT (subject, purpose) DO NOTHING")
        .params(
            keyId,
            subject,
            purpose.wire(),
            created.publicKey(),
            created.wrappedKey(),
            provider,
            created.masterKeyRef())
        .update();
  }

  /** Deletes that row when its purpose is memory; an audit key is never deleted. */
  public boolean deleteMemoryKey(String keyId) {
    // the purpose in the statement, whatever the caller judged: an audit key's private key alone
    // opens its person's audit texts, and a key made in its place would open none of them
    return db.sql("DELETE FROM person_keys WHERE key_id = ? AND purpose = ?")
            .params(keyId, KeyPurpose.MEMORY.wire())
            .update()
        == 1;
  }

  private static PersonKey read(ResultSet rs, int n) throws SQLException {
    return new PersonKey(
        rs.getString("key_id"),
        rs.getString("subject"),
        KeyPurpose.ofWire(rs.getString("purpose")),
        rs.getBytes("public_key"),
        rs.getBytes("wrapped_key"),
        rs.getString("provider"),
        rs.getString("master_key_ref"),
        rs.getObject("created_at", OffsetDateTime.class).toInstant());
  }
}
