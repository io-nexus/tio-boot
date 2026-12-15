package nexus.io.tio.utils.json;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class TioJsonKitTest {

  @Test
  public void escapePreservesAllCodeUnitsAndSurroundingText() {
    StringBuilder actual = new StringBuilder("prefix:");
    StringBuilder expected = new StringBuilder("prefix:\"");
    StringBuilder input = new StringBuilder();
    String specials = "\"\\\b\f\n\r\t";
    for (int i = 0; i <= Character.MAX_VALUE; i++) {
      char ch = (char) i;
      input.append(ch);
      int index = specials.indexOf(ch);
      if (index >= 0) expected.append('\\').append("\"\\bfnrt".charAt(index));
      else if (i < 32 || (i >= 127 && i <= 159) || (i >= 0x2000 && i < 0x2100)) expected.append(String.format("\\u%04X", i));
      else expected.append(ch);
    }
    TioJsonKit.escape(input.toString(), actual);
    TioJsonKit.escape("", actual);
    TioJsonKit.escape("中文/😀\n", actual);
    assertEquals(expected.append("\"\"\"\"中文/😀\\n\"").toString(), actual.toString());
  }

  @Test
  public void largePlainFieldsDoNotGrowTheScratchBuilder() {
    char[] chars = new char[1048576];
    Arrays.fill(chars, 'x');
    String field = new String(chars) + "中文😀";
    JsonResult result = new JsonResult();
    result.addChar('[');
    new TioJsonKit.StrToJson().toJson(field, 1, result);
    result.addChar(',');
    result.addStr(field);
    result.addChar(']');
    assertTrue(result.sb.capacity() < 1024);
    String expected = "[\"" + field + "\",\"" + field + "\"]";
    assertEquals(expected.length(), result.length());
    assertEquals(expected, result.toString());
    byte[] bytes = result.toBytes();
    assertEquals(expected.length(), bytes.length);
    for (int i = 0; i < bytes.length; i++) assertEquals((byte) expected.charAt(i), bytes[i]);
    assertEquals(expected, result.toString());
    result.clear();
    assertEquals(0, result.length());
    result.addStr("next");
    assertEquals("\"next\"", result.toString());
    for (String suffix : new String[]{"\n", "\\", "\"", "\u007f", "\u009f", "\u2028"}) {
      StringBuilder escaped = new StringBuilder();
      TioJsonKit.escape(field + suffix, escaped);
      assertEquals(escaped.toString(), TioJson.getJson().toJson(field + suffix));
    }
  }

  @Test
  public void oversizedBackingBufferIsNotRetainedByWorker() {
    JsonResult result = new JsonResult();
    char[] text = new char[65536];
    Arrays.fill(text, 'a');
    result.addStr(new String(text));
    assertEquals(text.length + 2, result.length());
    result.sb.ensureCapacity(TioJsonKit.maxBufferSize + 1);
    result.clear();
    assertTrue(result.sb.capacity() <= 1024);
    result.addStr("next");
    assertEquals("\"next\"", result.toString());
  }

  @Test
  public void test() {
    Map<String, Object> map = new HashMap<>();
    map.put("long", 1L);

    String json = JsonUtils.toJson(map);
    System.out.println(json);
  }

}
