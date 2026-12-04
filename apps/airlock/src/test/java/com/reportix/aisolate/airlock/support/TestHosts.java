package com.reportix.aisolate.airlock.support;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The test JVM's name resolution: a host under {@code .test}, a top-level domain reserved so that
 * no real name is under it (RFC 6761), is the loopback address; every other name resolves as it
 * would. A Bedrock model's catalogue URL names its Region in its host ({@code
 * bedrock-runtime.us-east-1.amazonaws.test}), as the controller renders it, and the stub on
 * 127.0.0.1 answers it. Registered in {@code META-INF/services} of the test resources.
 */
public final class TestHosts extends InetAddressResolverProvider {

  @Override
  public InetAddressResolver get(Configuration configuration) {
    InetAddressResolver builtin = configuration.builtinResolver();
    return new InetAddressResolver() {
      @Override
      public Stream<InetAddress> lookupByName(String host, LookupPolicy policy)
          throws UnknownHostException {
        if (host.toLowerCase(Locale.ROOT).endsWith(".test")) {
          return Stream.of(InetAddress.getByAddress(host, new byte[] {127, 0, 0, 1}));
        }
        return builtin.lookupByName(host, policy);
      }

      @Override
      public String lookupByAddress(byte[] address) throws UnknownHostException {
        return builtin.lookupByAddress(address);
      }
    };
  }

  @Override
  public String name() {
    return "test hosts";
  }
}
