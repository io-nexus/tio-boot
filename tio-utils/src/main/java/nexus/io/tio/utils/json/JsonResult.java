package nexus.io.tio.utils.json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.Time;
import java.sql.Timestamp;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import nexus.io.tio.utils.date.TioTimeUtils;
import nexus.io.tio.utils.encoder.Utf8Utils;

/**
 * JsonResult 用于存放 json 生成结果，结合 ThreadLocal 进行资源重用
 */
public class JsonResult {

  /**
   * 缓存 SimpleDateFormat
   * 
   * 备忘：请勿使用 TimeKit.getSimpleDateFormat(String) 优化这里，可减少一次
   *      ThreadLocal.get() 调用
   */
  Map<String, SimpleDateFormat> formats = new HashMap<>();

  // StringBuilder 内部对 int、long、double、float 数据写入有优化
  StringBuilder sb = new StringBuilder();
  private ArrayList<String> parts;
  private boolean multipart;
  private int prefixLength;
  private static final int WINDOW = 8192;
  Writer writer;
  private char[] window;

  String datePattern;
  String timestampPattern;
  boolean longToString;
  boolean inUse = false;

  public void init(String datePattern, String timestampPattern) {
    this.datePattern = datePattern;
    this.timestampPattern = timestampPattern;
    inUse = true;
  }

  public void init(String dp, String timestampPattern, boolean longToString) {
    this.datePattern = dp;
    this.timestampPattern = timestampPattern;
    this.longToString = longToString;
    inUse = true;
  }

  // 用来判断当前是否处于重入型转换状态，如果为 true，则要使用 new JsonResult()
  public boolean isInUse() {
    return inUse;
  }

  public void clear() {
    inUse = false;
    parts = null;
    multipart = false;
    prefixLength = 0;
    writer = null;
    window = null;

    // 释放空间占用过大的缓存
    if (sb.capacity() > TioJsonKit.maxBufferSize) {
      sb = new StringBuilder();
    } else {
      sb.setLength(0);
    }
  }

  public String toString() {
    if (parts == null) return sb.toString();
    return String.join("", segments());
  }

  String[] toParts() {
    // Internal sharing of medium fields must not change the public segmentation threshold.
    return multipart ? segments() : new String[]{toString()};
  }

  private String[] segments() {
    String[] strings = parts.toArray(new String[parts.size() + 1]);
    strings[parts.size()] = sb.toString();
    return strings;
  }

  public byte[] toBytes() {
    if (parts == null && sb.length() < WINDOW) return sb.toString().getBytes(StandardCharsets.UTF_8);
    // Part boundaries never split a surrogate pair. Encode into one exact-sized array.
    long bytes = Utf8Utils.length(sb);
    if (parts != null) for (String part : parts) bytes += Utf8Utils.length(part);
    ByteBuffer out = ByteBuffer.allocate(Math.toIntExact(bytes));
    CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPLACE);
    if (parts != null) {
      for (String part : parts) encoder.reset().encode(CharBuffer.wrap(part), out, true);
    }
    encoder.reset().encode(CharBuffer.wrap(sb), out, true);
    return out.array();
  }

  // TioToJson callbacks cannot throw checked exceptions. TioJson.writeJson unwraps at the API boundary.
  void drain() {
    int length = sb.length();
    if (length == 0) return;
    if (window == null) window = new char[Math.min(WINDOW, length)];
    try {
      for (int i = 0; i < length;) {
        int n = Math.min(window.length, length - i);
        sb.getChars(i, i + n, window, 0);
        writer.write(window, 0, n);
        i += n;
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    prefixLength += length;
    sb.setLength(0);
  }

  public int length() {
    return prefixLength + sb.length();
  }

  public void addChar(char ch) {
    sb.append(ch);
    if (writer != null && sb.length() >= WINDOW) drain();
  }

  public void addNull() {
    // sb.append((String)null);
    sb.append("null");
  }

  public void addStr(String str) {
    if (writer != null && str.length() >= WINDOW) {
      sb.append('"');
      for (int start = 0; start < str.length();) {
        int end = start + Math.min(WINDOW, str.length() - start);
        TioJsonKit.escapeRange(str, start, end, sb);
        drain();
        start = end;
      }
      sb.append('"');
      return;
    }
    boolean large = str.length() >= 1048576;
    // Escapes can expand a field sixfold even if its input fits the current builder.
    boolean chunk = str.length() >= 262144;
    if (!chunk && (writer != null || str.length() < 1024 || str.length() <= sb.capacity() - sb.length())) {
      TioJsonKit.escape(str, sb);
      return;
    }
    boolean escape = TioJsonKit.needsEscape(str);
    if (!chunk && escape) {
      TioJsonKit.escape(str, sb);
      return;
    }
    multipart |= large;
    if (parts == null) parts = new ArrayList<>();
    sb.append('"');
    flushPart();
    if (!escape) {
      parts.add(str);
      prefixLength += str.length();
    } else {
      // Bound scratch space even when every character expands to a six-character escape.
      for (int start = 0; start < str.length();) {
        int end = start + Math.min(32768, str.length() - start);
        if (end < str.length() && Character.isHighSurrogate(str.charAt(end - 1))) end--;
        TioJsonKit.escapeRange(str, start, end, sb);
        flushPart();
        start = end;
      }
    }
    sb.append('"');
  }

  private void flushPart() {
    parts.add(sb.toString());
    prefixLength += sb.length();
    sb.setLength(0);
  }

  public void addStrNoEscape(String str) {
    sb.append('"');
    appendRaw(str);
    sb.append('"');
  }

  private void appendRaw(String str) {
    if (writer == null || str == null || str.length() < WINDOW) {
      sb.append(str);
      return;
    }
    for (int start = 0; start < str.length();) {
      int end = start + Math.min(WINDOW, str.length() - start);
      sb.append(str, start, end);
      drain();
      start = end;
    }
  }

  public void addInt(int i) {
    sb.append(i);
  }

  public void addLong(long l) {
    if (longToString) {
      sb.append('"').append(l).append('"');
    } else {
      sb.append(l);
    }

  }

  public void addDouble(double d) {
    sb.append(d);
  }

  public void addFloat(float f) {
    sb.append(f);
  }

  public void addNumber(Number n) {
    appendRaw(n.toString());
  }

  public void addBoolean(boolean b) {
    sb.append(b);
  }

  public void addEnum(@SuppressWarnings("rawtypes") Enum en) {
    addStrNoEscape(en.toString());
  }

  public String getDatePattern() {
    return datePattern;
  }

  public String getTimestampPattern() {
    return timestampPattern;
  }

  public SimpleDateFormat getFormat(String pattern) {
    SimpleDateFormat ret = formats.get(pattern);
    if (ret == null) {
      ret = new SimpleDateFormat(pattern);
      formats.put(pattern, ret);
    }
    return ret;
  }

  public void addTime(Time t) {
    sb.append('\"').append(t.toString()).append('\"');
  }

  public void addTimestamp(Timestamp ts) {
    if (timestampPattern != null) {
      sb.append('\"').append(getFormat(timestampPattern).format(ts)).append('\"');
    } else {
      sb.append(ts.getTime());
    }
  }

  public void addDate(Date d) {
    if (datePattern != null) {
      sb.append('\"').append(getFormat(datePattern).format(d)).append('\"');
    } else {
      sb.append(d.getTime());
    }
  }

  public void addLocalDateTime(LocalDateTime ldt) {
    if (datePattern != null) {
      sb.append('\"').append(TioTimeUtils.format(ldt, datePattern)).append('\"');
    } else {
      sb.append(TioTimeUtils.toDate(ldt).getTime());
    }
  }

  public void addLocalDate(LocalDate ld) {
    // LocalDate 的 pattern 不支持时分秒
    // 可通过 JFinalJson.addToJson(LocalDate.class, ...) 定制自己的转换 pattern
    String dp = "yyyy-MM-dd";
    sb.append('\"').append(TioTimeUtils.format(ld, dp)).append('\"');
  }

  public void addLocalTime(LocalTime lt) {
    // LocalTime 的 pattern 不支持年月日，并且 LocalTime.toString() 的结果与 Time.toString() 格式不同
    // 可通过 JFinalJson.addToJson(LocalTime.class, ...) 定制自己的转换 pattern
    String tp = "HH:mm:ss";
    sb.append('\"').append(TioTimeUtils.format(lt, tp)).append('\"');
  }

  public void addMapKey(Object value) {
    addStr(String.valueOf(value));
  }

  public void addUnknown(Object obj) {
    addStr(obj.toString());
  }

}