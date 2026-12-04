package com.reportix.aisolate.backend.support;

import java.util.ArrayList;
import java.util.List;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.DecryptRequest;
import software.amazon.awssdk.services.kms.model.DecryptResponse;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyPairWithoutPlaintextRequest;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyPairWithoutPlaintextResponse;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyWithoutPlaintextRequest;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyWithoutPlaintextResponse;
import software.amazon.awssdk.services.kms.model.KmsRequest;

/**
 * A KMS that answers the three calls a key service makes with what the test set for each, or throws
 * what the test set, and keeps every request in the order it came. Any other call is the SDK's own
 * {@link UnsupportedOperationException}.
 */
public final class FakeKms implements KmsClient {

  private final List<KmsRequest> requests = new ArrayList<>();
  // each an answer or a refusal, as the test set it
  private Object keyPairs;
  private Object dataKeys;
  private Object decrypts;
  private boolean closed;

  public FakeKms answers(GenerateDataKeyPairWithoutPlaintextResponse answer) {
    keyPairs = answer;
    return this;
  }

  public FakeKms answers(GenerateDataKeyWithoutPlaintextResponse answer) {
    dataKeys = answer;
    return this;
  }

  public FakeKms answers(DecryptResponse answer) {
    decrypts = answer;
    return this;
  }

  public FakeKms refusesKeyPairs(RuntimeException refusal) {
    keyPairs = refusal;
    return this;
  }

  public FakeKms refusesDataKeys(RuntimeException refusal) {
    dataKeys = refusal;
    return this;
  }

  public FakeKms refusesDecrypts(RuntimeException refusal) {
    decrypts = refusal;
    return this;
  }

  /** Every request this KMS was asked, refused ones too, in order. */
  public List<KmsRequest> requests() {
    return List.copyOf(requests);
  }

  public boolean closed() {
    return closed;
  }

  @Override
  public GenerateDataKeyPairWithoutPlaintextResponse generateDataKeyPairWithoutPlaintext(
      GenerateDataKeyPairWithoutPlaintextRequest request) {
    requests.add(request);
    return outcome(keyPairs, GenerateDataKeyPairWithoutPlaintextResponse.class);
  }

  @Override
  public GenerateDataKeyWithoutPlaintextResponse generateDataKeyWithoutPlaintext(
      GenerateDataKeyWithoutPlaintextRequest request) {
    requests.add(request);
    return outcome(dataKeys, GenerateDataKeyWithoutPlaintextResponse.class);
  }

  @Override
  public DecryptResponse decrypt(DecryptRequest request) {
    requests.add(request);
    return outcome(decrypts, DecryptResponse.class);
  }

  @Override
  public String serviceName() {
    return SERVICE_NAME;
  }

  @Override
  public void close() {
    closed = true;
  }

  private static <T> T outcome(Object set, Class<T> answer) {
    if (set instanceof RuntimeException refusal) {
      throw refusal;
    }
    if (set == null) {
      throw new IllegalStateException("the test set no " + answer.getSimpleName());
    }
    return answer.cast(set);
  }
}
