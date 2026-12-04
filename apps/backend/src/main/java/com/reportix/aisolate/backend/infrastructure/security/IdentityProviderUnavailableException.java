package com.reportix.aisolate.backend.infrastructure.security;

/**
 * The users' identity provider's keys cannot be fetched now: it is away, or answers no keys. Unlike
 * {@link UserTokenRefusedException} it says nothing about the token, which may pass later.
 */
public class IdentityProviderUnavailableException extends RuntimeException {

  /**
   * @param cause why the keys could not be had, for the operator: the fetch's failure, never the
   *     token
   */
  public IdentityProviderUnavailableException(Throwable cause) {
    super("identity provider unavailable", cause);
  }
}
