package com.reportix.aisolate.airlock.domain.airlock;

/**
 * The install fails closed ({@code platform.audit.failClosed}) and the pod could not keep the
 * request's audit line (503): its buffer of lines the backend has not taken yet is full, and no
 * question is admitted until it drains; or the pod seals and could not have the asker's key, and
 * the next request asks again.
 */
public class AuditUnavailableException extends RuntimeException {

  public AuditUnavailableException() {
    super("audit unavailable");
  }
}
