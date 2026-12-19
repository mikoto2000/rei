package dev.mikoto2000.rei.llm;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import okhttp3.Dns;

/** A static URL check and an OkHttp DNS policy for the actual socket routes. */
final class LocalDelegationNetwork {
  private LocalDelegationNetwork() {}

  static boolean permits(URI uri) {
    return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
        && uri.getRawUserInfo() == null
        && uri.getRawQuery() == null
        && uri.getRawFragment() == null
        && uri.getPort() <= 65535
        && uri.getPort() != 0
        && (localName(uri.getHost()) != null || allowedLiteral(uri.getHost()));
  }

  static Dns restrictedDns(Dns resolver) {
    return host -> {
      if (allowedLiteral(host)) return List.of(InetAddress.ofLiteral(host));
      var name = localName(host);
      if (name == null) throw new UnknownHostException("Local endpoint address rejected");
      var addresses = List.copyOf(resolver.lookup(name));
      if (addresses.isEmpty() || addresses.stream().anyMatch(address -> !allowed(address)))
        throw deniedLookup();
      return addresses;
    };
  }

  private static UnknownHostException deniedLookup() {
    var error = new UnknownHostException("Local endpoint resolved outside the permitted network");
    error.initCause(
        new dev.mikoto2000.rei.toolcontract.DelegationProblem(
            dev.mikoto2000.rei.toolcontract.DelegationProblem.Code.LOCAL_ENDPOINT_DENIED));
    return error;
  }

  private static String localName(String host) {
    if (host == null) return null;
    String name = host.toLowerCase(Locale.ROOT);
    if (name.endsWith(".")) name = name.substring(0, name.length() - 1);
    if (name.length() > 253 || !name.matches("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+local"))
      return null;
    return name;
  }

  private static boolean allowedLiteral(String host) {
    if (host == null || host.contains("%")) return false;
    try {
      return allowed(InetAddress.ofLiteral(host));
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }

  private static boolean allowed(InetAddress address) {
    byte[] bytes = address.getAddress();
    if (bytes.length == 4) return allowedV4(bytes, 0);
    boolean mapped = bytes[10] == (byte) 0xff && bytes[11] == (byte) 0xff;
    for (int i = 0; i < 10 && mapped; i++) mapped = bytes[i] == 0;
    return mapped ? allowedV4(bytes, 12) : address.isLoopbackAddress() || (bytes[0] & 0xfe) == 0xfc;
  }

  private static boolean allowedV4(byte[] bytes, int offset) {
    int first = bytes[offset] & 0xff;
    int second = bytes[offset + 1] & 0xff;
    return first == 127
        || first == 10
        || first == 172 && second >= 16 && second <= 31
        || first == 192 && second == 168;
  }
}
