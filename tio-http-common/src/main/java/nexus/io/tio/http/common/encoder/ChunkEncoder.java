package nexus.io.tio.http.common.encoder;

import java.nio.charset.StandardCharsets;

public class ChunkEncoder {
  public static byte[] CRLF = "\r\n".getBytes(StandardCharsets.UTF_8);

  public static byte[] encodeChunk(byte[] data) {
    return encodeChunk(data, data.length);
  }

  public static byte[] encodeChunk(byte[] chunkData, int length) {
    byte[] chunk = allocateChunk(length);
    System.arraycopy(chunkData, 0, chunk, chunk.length - CRLF.length - length, length);
    return chunk;
  }

  /** A private HTTP chunk ready to fill, including the size line and trailing CRLF. */
  public static byte[] allocateChunk(int length) {
    int digits = (35 - Integer.numberOfLeadingZeros(length | 1)) / 4;
    byte[] chunk = new byte[digits + 2 + length + CRLF.length];
    for (int i = digits - 1; i >= 0; i--, length >>>= 4) {
      chunk[i] = (byte) Character.forDigit(length & 15, 16);
    }
    chunk[digits] = '\r';
    chunk[digits + 1] = '\n';
    System.arraycopy(CRLF, 0, chunk, chunk.length - CRLF.length, CRLF.length);
    return chunk;
  }
}
