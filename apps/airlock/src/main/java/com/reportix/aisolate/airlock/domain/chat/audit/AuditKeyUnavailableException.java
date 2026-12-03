package com.reportix.aisolate.airlock.domain.chat.audit;

/**
 * The pod could not have the asker's audit key from the backend: any answer but a usable 200, or no
 * answer. Its message is the status or the failure's type, never the subject, which names the
 * person.
 */
public class AuditKeyUnavailableException extends RuntimeException {

  public AuditKeyUnavailableException(String why) {
    super(why);
  }
}
