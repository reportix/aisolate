package com.reportix.aisolate.backend.support;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;

/** Tells whether two encoded RSA keys are one pair, by using them as a pair is used. */
public final class RsaPairs {

  // both digests named: the transformation's name alone leaves MGF1 on SHA-1
  private static final OAEPParameterSpec OAEP_SHA_256 =
      new OAEPParameterSpec(
          "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);

  private RsaPairs() {}

  /**
   * Seals 32 random bytes under the public key and says whether the private key opens them. Bytes
   * that are no RSA key at all throw: that is not a pair that does not match.
   */
  public static boolean match(byte[] publicKeySpki, byte[] privateKeyPkcs8) {
    byte[] plain = new byte[32];
    new SecureRandom().nextBytes(plain);
    try {
      KeyFactory rsa = KeyFactory.getInstance("RSA");
      Cipher sealing = Cipher.getInstance("RSA/ECB/OAEPPadding");
      sealing.init(
          Cipher.ENCRYPT_MODE,
          rsa.generatePublic(new X509EncodedKeySpec(publicKeySpki)),
          OAEP_SHA_256);
      byte[] sealed = sealing.doFinal(plain);
      Cipher opening = Cipher.getInstance("RSA/ECB/OAEPPadding");
      opening.init(
          Cipher.DECRYPT_MODE,
          rsa.generatePrivate(new PKCS8EncodedKeySpec(privateKeyPkcs8)),
          OAEP_SHA_256);
      return Arrays.equals(plain, opening.doFinal(sealed));
    } catch (BadPaddingException e) {
      // what another pair's private key makes of them
      return false;
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
