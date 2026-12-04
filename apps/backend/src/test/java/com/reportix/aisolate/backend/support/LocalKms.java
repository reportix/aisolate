package com.reportix.aisolate.backend.support;

import com.reportix.aisolate.backend.infrastructure.keys.AwsKmsKeyService;
import java.net.URI;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.kms.KmsClient;

/**
 * A KMS API for the aws-kms provider's tests: local-kms, which answers KMS's own protocol, so the
 * provider's calls go through the SDK, its client and KMS's error codes as they do against KMS. Not
 * LocalStack, whose images need an account token, nor moto, which answers 500 to an RSA_3072 data
 * key pair.
 */
public final class LocalKms {

  public static final String IMAGE = "nsmithuk/local-kms:3.11.7";
  public static final String REGION = "eu-west-2";
  public static final String ACCOUNT = "111122223333";

  private static KmsClient client;

  /** A client of the one emulator of the test JVM, started on first use; never closed by a test. */
  public static synchronized KmsClient client() {
    if (client == null) {
      // never stopped, as the database's container is not: Testcontainers removes it with the JVM
      GenericContainer<?> kms =
          new GenericContainer<>(IMAGE)
              // the Region and account of every ARN it answers
              .withEnv("KMS_REGION", REGION)
              .withEnv("KMS_ACCOUNT_ID", ACCOUNT)
              .withExposedPorts(8080)
              // the line ends with its newline, which the pattern must take
              .waitingFor(Wait.forLogMessage(".*Local KMS started.*\\n", 1));
      kms.start();
      // the production client, so its timeouts and retries are the ones the contract runs under
      client =
          AwsKmsKeyService.client(
              Region.of(REGION),
              URI.create("http://" + kms.getHost() + ":" + kms.getMappedPort(8080)),
              StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")));
    }
    return client;
  }

  /** A new symmetric encryption key on the emulator: its ARN. */
  public static String newKey() {
    return client().createKey().keyMetadata().arn();
  }

  private LocalKms() {}
}
