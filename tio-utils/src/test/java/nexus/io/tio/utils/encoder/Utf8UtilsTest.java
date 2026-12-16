package nexus.io.tio.utils.encoder;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.testng.annotations.Test;

public class Utf8UtilsTest {
  @Test
  public void encodesAcrossBufferBoundariesWithStandardReplacement() throws IOException {
    String text = "x🙂中\u0000\ud800a\udc00é🙂\ud800";
    for (int n = 4; n <= 16; n++) {
      byte[] scratch = new byte[n];
      ByteArrayOutputStream out = new ByteArrayOutputStream() {
        @Override public void flush() { fail("Caller owns flush"); }
        @Override public void close() { fail("Caller owns close"); }
        @Override public void write(byte[] bytes, int offset, int length) {
          assertSame(scratch, bytes);
          super.write(bytes, offset, length);
        }
      };
      Utf8Utils.write("", out, scratch);
      Utf8Utils.write(text, out, scratch);
      assertArrayEquals(text.getBytes(UTF_8), out.toByteArray());
    }
  }

  @Test(expectedExceptions = IllegalArgumentException.class)
  public void rejectsScratchTooSmallForOneCodePoint() throws IOException {
    Utf8Utils.write("🙂", new ByteArrayOutputStream(), new byte[3]);
  }
}
