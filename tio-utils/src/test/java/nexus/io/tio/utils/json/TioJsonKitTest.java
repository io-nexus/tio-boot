package nexus.io.tio.utils.json;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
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
  public void mediumPlainFieldsAvoidBuilderGrowthWithoutChangingPartsContract() {
    String field = new String(new char[45000]).replace('\0', '中') + "😀";
    JsonResult result = new JsonResult();
    result.addChar('[');
    result.addStr(field);
    result.addChar(',');
    result.addStr("a\nb");
    result.addChar(']');
    String expected = "[\"" + field + "\",\"a\\nb\"]";
    assertTrue(result.sb.capacity() < 1024);
    assertEquals(expected, result.toString());
    assertArrayEquals(new String[]{expected}, result.toParts());
    assertArrayEquals(expected.getBytes(StandardCharsets.UTF_8), result.toBytes());
    result.clear();
    result.addStr(field + "\t");
    assertEquals("\"" + field + "\\t\"", result.toString());
  }

  @Test
  public void mediumEscapedFieldsBoundScratchWithoutPublishingParts() {
    String field = new String(new char[32767]).replace('\0', 'a') + "😀\n" + new String(new char[300000]);
    StringBuilder expected = new StringBuilder("[");
    TioJsonKit.escape(field, expected);
    expected.append(",42]");
    JsonResult result = new JsonResult();
    result.addChar('[');
    result.addStr(field);
    result.addChar(',');
    result.addInt(42);
    result.addChar(']');
    assertTrue(result.sb.capacity() < 524288);
    assertEquals(expected.length(), result.length());
    assertArrayEquals(new String[]{expected.toString()}, result.toParts());
    assertArrayEquals(expected.toString().getBytes(StandardCharsets.UTF_8), result.toBytes());
    result.clear();
    result.addStr("next");
    assertEquals("\"next\"", result.toString());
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
    assertArrayEquals(expected.getBytes(StandardCharsets.UTF_8), result.toBytes());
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
  public void jsonPartsRetainPlainFieldsAcrossCallsAndPreserveNumberPolicy() {
    String field = new String(new char[1048576]).replace('\0', 'x') + "中文😀";
    for (Json json : new Json[]{new TioJson(), new MixedJson()}) {
      Object value = Arrays.asList(42L, field, "\n\"", field);
      String[] parts = json.toJsonParts(value, false);
      assertSame(field, parts[1]);
      assertSame(field, parts[3]);
      assertArrayEquals(new String[]{"\"42\""}, json.toJsonParts(42L, true));
      assertArrayEquals(new String[]{"null"}, json.toJsonParts(null, false));
      assertEquals(json.toJson(value, false), String.join("", parts));
    }
  }

  @Test
  public void escapedFieldsBoundScratchAndKeepPairsInOnePart() {
    String value = new String(new char[32767]).replace('\0', 'a') + "😀\t\n" + new String(new char[1048576]);
    StringBuilder expected = new StringBuilder();
    TioJsonKit.escape(value, expected);
    JsonResult result = new JsonResult();
    result.addStr(value);
    assertTrue(result.sb.capacity() < 524288);
    for (String part : result.toParts()) {
      assertTrue(part.isEmpty() || !Character.isHighSurrogate(part.charAt(part.length() - 1)));
    }
    assertEquals(expected.length(), result.length());
    assertEquals(expected.toString(), result.toString());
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
