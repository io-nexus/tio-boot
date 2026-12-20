package nexus.io.tio.utils.network;

import static org.junit.Assert.*;
import java.net.InetAddress;
import java.net.URI;
import java.util.Arrays;
import org.testng.annotations.Test;

public class PublicHttpUrlsTest {
  @Test public void schemesAndAuthority() {
    assertTrue(PublicHttpUrls.isHttp(URI.create("HTTPS://example.org/path")));
    for (String url : new String[] { "file:///a", "ftp://example.org", "http:/x", "http://a@x", "http://x:99999" }) {
      assertFalse(url, PublicHttpUrls.isHttp(URI.create(url)));
    }
  }

  @Test public void literalsOnly() throws Exception {
    for (String ip : new String[] { "0.1.2.3", "10.0.0.1", "127.1", "100.64.0.1", "100.127.255.255", "169.254.169.254",
        "172.16.1.1", "192.168.1.1", "192.0.2.1", "198.19.0.1", "198.51.100.1", "203.0.113.1", "224.0.0.1", "255.255.255.255",
        "::", "::1", "::ffff:127.0.0.1", "fc00::1", "fd00::1", "fe80::1", "64:ff9b::1", "2001:db8::1", "2002::1", "3fff::1" }) {
      assertFalse(ip, PublicHttpUrls.isPublic(InetAddress.getByName(ip)));
    }
    assertEquals(1, PublicHttpUrls.resolve("8.8.8.8").size());
    assertTrue(PublicHttpUrls.isPublic(InetAddress.getByName("2606:4700:4700::1111")));
  }

  @Test public void rejectsMixedAnswers() throws Exception {
    InetAddress external = InetAddress.getByName("8.8.8.8");
    assertThrows(IllegalArgumentException.class, () -> PublicHttpUrls.requirePublic(Arrays.asList(external, InetAddress.getLoopbackAddress())));
  }
}
