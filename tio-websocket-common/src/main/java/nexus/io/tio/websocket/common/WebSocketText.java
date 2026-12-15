package nexus.io.tio.websocket.common;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;

/** A queued text message with an exact byte budget, without a second full UTF-8 copy. */
public final class WebSocketText {
  private final String[] parts;
  private final int length;

  public WebSocketText(String text) {
    this(new String[]{text});
  }

  /** Serialize independently encoded strings as one frame with one mask and compression context. */
  public static WebSocketText ofParts(String[] strings) {
    String[] parts = strings.clone();
    boolean high = false;
    for (String part : parts) {
      if (part.isEmpty()) continue;
      if (high && Character.isLowSurrogate(part.charAt(0))) return new WebSocketText(String.join("", parts));
      high = Character.isHighSurrogate(part.charAt(part.length() - 1));
    }
    return parts.length == 0 ? new WebSocketText("") : new WebSocketText(parts);
  }

  private WebSocketText(String[] parts) {
    this.parts = parts;
    long bytes = 0;
    for (String text : parts) bytes += utf8Length(text);
    length = Math.toIntExact(bytes);
  }

  private static long utf8Length(String text) {
    long bytes = 0;
    for (int i = 0; i < text.length();) {
      int cp = text.codePointAt(i);
      i += Character.charCount(cp);
      // Match String.getBytes(UTF_8): an unpaired surrogate becomes one '?'.
      if (cp < 128 || (cp >= 0xd800 && cp <= 0xdfff)) bytes++;
      else bytes += cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
    }
    return bytes;
  }

  public int byteLength() { return length; }

  /** Caller serializes writes for the entire frame. Only compressed output needs buffering. */
  public void writeClientFrame(OutputStream out, boolean compression) throws IOException {
    ByteBuffer buffer = ByteBuffer.allocate(16384);
    CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPLACE);
    if (compression && length >= 1024) {
      try (PerMessageDeflate.Chunks chunks = new PerMessageDeflate.Chunks()) {
        if (compress(encoder, buffer, chunks)) {
          buffer.clear();
          int mask = WebSocketEncoder.header(buffer, Opcode.TEXT, 0xc0, chunks.size, true);
          out.write(buffer.array(), 0, buffer.position());
          int offset = 0;
          for (byte[] part : chunks.parts) {
            int n = Math.min(part.length, chunks.size - offset);
            if (n == 0) break;
            writeMasked(out, part, 0, n, mask, offset);
            offset += n;
          }
          return;
        }
      }
      buffer.clear();
    }
    int mask = WebSocketEncoder.header(buffer, Opcode.TEXT, 0x80, length, true);
    int offset = 0;
    int start = buffer.position();
    for (int i = 0; i < parts.length; i++) {
      CharBuffer chars = CharBuffer.wrap(parts[i]);
      encoder.reset();
      do {
        encoder.encode(chars, buffer, true);
        if (!chars.hasRemaining() && i < parts.length - 1) break;
        writeMasked(out, buffer.array(), start, buffer.position(), mask, offset);
        offset += buffer.position() - start;
        buffer.clear();
        start = 0;
      } while (chars.hasRemaining());
    }
  }

  private boolean compress(CharsetEncoder encoder, ByteBuffer buffer, PerMessageDeflate.Chunks chunks) {
    Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
    try {
      for (int i = 0; i < parts.length; i++) {
        CharBuffer chars = CharBuffer.wrap(parts[i]);
        encoder.reset();
        do {
          encoder.encode(chars, buffer, true);
          if (!chars.hasRemaining() && i < parts.length - 1) break;
          deflater.setInput(buffer.array(), 0, buffer.position());
          if (!PerMessageDeflate.compressPart(deflater, length, chunks, !chars.hasRemaining())) return false;
          buffer.clear();
        } while (chars.hasRemaining());
      }
      return true;
    } finally { deflater.end(); }
  }

  private static void writeMasked(OutputStream out, byte[] block, int start, int end, int mask, int offset) throws IOException {
    for (int i = start; i < end; i++) block[i] = WebSocketEncoder.masked(block[i], mask, offset++);
    out.write(block, 0, end);
  }
}
