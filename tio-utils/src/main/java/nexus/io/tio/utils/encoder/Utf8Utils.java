package nexus.io.tio.utils.encoder;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

public final class Utf8Utils {
  private Utf8Utils() {}

  /** Encode one complete text using caller-owned scratch space. Does not flush or close out. */
  public static void write(CharSequence text, OutputStream out, byte[] scratch) throws IOException {
    if (scratch.length < 4) throw new IllegalArgumentException("UTF-8 needs at least four bytes");
    CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPLACE);
    CharBuffer input = CharBuffer.wrap(text);
    ByteBuffer bytes = ByteBuffer.wrap(scratch);
    while (input.hasRemaining()) {
      encoder.encode(input, bytes, true);
      out.write(scratch, 0, bytes.position());
      bytes.clear();
    }
  }

  /** Byte length with the same replacement for unpaired surrogates as String.getBytes(UTF_8). */
  public static long length(CharSequence text) {
    long bytes = 0;
    for (int i = 0; i < text.length();) {
      int cp = Character.codePointAt(text, i);
      i += Character.charCount(cp);
      if (cp < 128 || (cp >= 0xd800 && cp <= 0xdfff)) bytes++;
      else bytes += cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
    }
    return bytes;
  }
}
