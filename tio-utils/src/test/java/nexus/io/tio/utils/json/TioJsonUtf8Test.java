package nexus.io.tio.utils.json;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

public class TioJsonUtf8Test {

  @Test
  public void bytesMatchUtf8OfJsonText() {
    TioJson json = new TioJson();
    assertNull(json.toJsonBytes(null));
    for (String field : Arrays.asList("ascii", "中文", "😀", "\n\"\\\u0001\u2028", "\ud800a\udc00")) {
      Object value = Collections.singletonMap("text", Arrays.asList(field, null, 42L));
      assertArrayEquals(json.toJson(value).getBytes(StandardCharsets.UTF_8), json.toJsonBytes(value));
    }
  }

  @Test
  public void boundariesAndMalformedPairsMatchStandardEncoder() throws Exception {
    char[] chars = new char[65536];
    for (int i = 0; i < chars.length; i++) chars[i] = (char) i;
    String value = new String(new char[8191]).replace('\0', 'a') + "😀" + new String(chars);
    String large = String.join("", Collections.nCopies(16, value));
    TioJson json = new TioJson();
    for (String text : Arrays.asList(value, large)) {
      byte[] expected = json.toJson(text).getBytes(StandardCharsets.UTF_8);
      assertArrayEquals(expected, json.toJsonBytes(text));
      ByteArrayOutputStream out = new ByteArrayOutputStream() {
        @Override public void flush() { fail("caller owns flush"); }
        @Override public void close() { fail("caller owns close"); }
        @Override public void write(byte[] b, int off, int len) {
          assertTrue(len <= 8192);
          super.write(b, off, len);
        }
      };
      json.writeJson(text, out);
      assertArrayEquals(expected, out.toByteArray());
    }
  }

  @Test
  public void writerUsesTheConfiguredTextPolicy() throws Exception {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("null", null);
    map.put("日期", new Date(0));
    map.put("id", Long.MAX_VALUE);
    map.put("list", Arrays.asList(null, "🌿"));
    for (Json json : new Json[]{new TioJson(), new MixedJson(true), new FastJson2(true)}) {
      json.setDatePattern("yyyy");
      StringWriter out = new StringWriter();
      json.writeJson(map, out);
      json.writeJson(null, out);
      assertEquals(json.toJson(map) + "null", out.toString());
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    JsonUtils.writeJson(map, out);
    assertArrayEquals(JsonUtils.toJson(map).getBytes(StandardCharsets.UTF_8), out.toByteArray());
  }

  @Test
  public void drainsBeforeTheIteratorEndsAndAllowsReentry() throws Exception {
    TioJson json = new TioJson();
    StringWriter out = new StringWriter() {
      @Override public void write(char[] chars, int off, int len) {
        assertEquals("\"内层\"", new String(json.toJsonBytes("内层"), StandardCharsets.UTF_8));
        super.write(chars, off, len);
      }
    };
    json.writeJson(new Iterator<Integer>() {
      int i;
      public boolean hasNext() { return i < 20000; }
      public Integer next() {
        if (i == 10000) assertTrue(out.getBuffer().length() > 0);
        return i++;
      }
    }, out);
    assertEquals(json.toJson(java.util.stream.IntStream.range(0, 20000).toArray()), out.toString());
  }

  @Test
  public void failedWriteReleasesThreadLocalAndPropagatesOriginalException() throws Exception {
    IOException failure = new IOException("closed");
    TioJson json = new TioJson();
    try {
      json.writeJson(new String(new char[32768]), new OutputStream() {
        @Override public void write(int b) throws IOException { throw failure; }
      });
      fail("write should have failed");
    } catch (IOException actual) {
      assertSame(failure, actual);
    }
    assertFalse(TioJson.TL.get().isInUse());
    assertNull(TioJson.TL.get().writer);
    assertEquals("\"next\"", json.toJson("next"));
  }
}
