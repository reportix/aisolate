package com.reportix.aisolate.backend.domain.space;

/**
 * 403: the caller is none of the admin, a developer and a builder of the space, said in plain
 * words. A builder is the least of the three, so that is the role the refusal names.
 */
public class NotBuilderException extends RuntimeException {
  public NotBuilderException(String spaceId) {
    super("You are not a builder of space " + spaceId + ": ask its admin to add you as Builder.");
  }
}
