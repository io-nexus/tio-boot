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
