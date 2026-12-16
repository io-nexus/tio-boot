package nexus.io.tio.utils.encoder;

public final class Utf8Utils {
  private Utf8Utils() {}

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
