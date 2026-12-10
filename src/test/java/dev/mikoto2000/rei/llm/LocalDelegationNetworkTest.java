package dev.mikoto2000.rei.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class LocalDelegationNetworkTest {
  @Test
  void staticClassificationDoesNotResolveNames() {
    for (String host :
        List.of(
            "127.255.255.255",
            "[::1]",
            "10.0.0.0",
            "10.255.255.255",
            "172.16.0.0",
            "172.31.255.255",
            "192.168.0.0",
            "192.168.255.255",
            "[fc00::]",
            "[fdff:ffff::]",
            "[::ffff:192.168.1.1]",
            "GX10.local."))
      assertThat(LocalDelegationNetwork.permits(URI.create("http://" + host + ":11434/v1")))
          .as(host)
          .isTrue();
    for (String host :
        List.of(
            "9.255.255.255",
            "11.0.0.0",
            "172.15.255.255",
            "172.32.0.0",
            "192.167.255.255",
            "192.169.0.0",
            "100.64.0.1",
            "169.254.0.1",
            "[fe80::1]",
            "[fbff::1]",
            "[::ffff:8.8.8.8]",
            "local",
            "host.local.example",
            "user@host.local"))
      assertThat(LocalDelegationNetwork.permits(URI.create("http://" + host))).as(host).isFalse();
  }

  @Test
  void actualDnsLookupRejectsMixedAnswersAndChangedPublicAnswers() throws Exception {
    var calls = new AtomicInteger();
    var privateIp = InetAddress.ofLiteral("192.168.4.2");
    var publicIp = InetAddress.ofLiteral("198.51.100.1");
    var dns =
        LocalDelegationNetwork.restrictedDns(host -> {
          assertThat(host).isEqualTo("gx10.local");
          return calls.incrementAndGet() == 1 ? List.of(privateIp) : List.of(privateIp, publicIp);
        });
    assertThat(dns.lookup("GX10.LOCAL.")).containsExactly(privateIp);
    assertThatThrownBy(() -> dns.lookup("gx10.local")).isInstanceOf(UnknownHostException.class);
    assertThatThrownBy(() -> dns.lookup("198.51.100.1")).isInstanceOf(UnknownHostException.class);
    assertThat(calls).hasValue(2);
  }
}
