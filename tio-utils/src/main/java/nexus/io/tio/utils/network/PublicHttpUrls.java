package nexus.io.tio.utils.network;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

/** Opt-in policy for user-supplied download URLs. Disable redirects and proxies on the client. */
public final class PublicHttpUrls {
  private PublicHttpUrls() {
  }

  public static boolean isHttp(URI uri) {
    return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
        && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getPort() != 0 && uri.getPort() <= 65535;
  }

  /** Use as the client's DNS callback so only the checked addresses can be dialed. */
  public static List<InetAddress> resolve(String host) throws UnknownHostException {
    if (host == null || host.isEmpty()) throw new UnknownHostException();
    List<InetAddress> addresses = Arrays.asList(InetAddress.getAllByName(host));
    requirePublic(addresses);
    return addresses;
  }

  public static void requirePublic(List<InetAddress> addresses) {
    if (addresses == null || addresses.isEmpty()) throw new IllegalArgumentException("No addresses");
    for (InetAddress address : addresses) {
      if (!isPublic(address)) throw new IllegalArgumentException("Non-public address");
    }
  }

  public static boolean isPublic(InetAddress address) {
    if (address == null || address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
        || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
    byte[] ip = address.getAddress();
    int a = ip[0] & 255, b = ip[1] & 255, c = ip[2] & 255, d = ip[3] & 255;
    if (ip.length == 4) {
      // Unspecified/reserved, shared CGNAT, protocol assignments, test and benchmarking networks.
      return a != 0 && a < 224 && !(a == 100 && b >= 64 && b <= 127)
          && !(a == 192 && ((b == 0 && (c == 0 || c == 2)) || (b == 88 && c == 99)))
          && !(a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)))
          && !(a == 203 && b == 0 && c == 113);
    }
    // Only global unicast 2000::/3, excluding protocol assignments, documentation and 6to4.
    return (a & 0xe0) == 0x20 && !(a == 0x20 && b == 1 && (c < 2 || (c == 0x0d && d == 0xb8)))
        && !(a == 0x20 && b == 2) && !(a == 0x3f && b == 0xff && (c & 0xf0) == 0);
  }
}
