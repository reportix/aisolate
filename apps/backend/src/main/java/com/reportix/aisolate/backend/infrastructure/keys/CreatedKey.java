package com.reportix.aisolate.backend.infrastructure.keys;

/**
 * What a key service hands back for a key it made: all of it may be stored, the plain key is not in
 * it. {@code publicKey}: DER SubjectPublicKeyInfo for a key pair, empty for a data key.
 */
public record CreatedKey(byte[] publicKey, byte[] wrappedKey, String masterKeyRef) {}
