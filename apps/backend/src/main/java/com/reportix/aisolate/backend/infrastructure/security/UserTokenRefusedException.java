package com.reportix.aisolate.backend.infrastructure.security;

/**
 * No person's token, or one that fails a check. The message is fixed and there is no cause: what
 * the decoder said may quote the token's parts, and a refusal carries nothing of the token.
 */
public class UserTokenRefusedException extends RuntimeException {

  public UserTokenRefusedException() {
    super("user token refused");
  }
}
