package nexus.io.tio.utils.hutool;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;

/**
 * 基于快速缓冲FastByteBuffer的OutputStream，随着数据的增长自动扩充缓冲区
 * <p>
 * 可以通过{@link #toByteArray()}和 {@link #toString()}来获取数据
 * <p>
 * {@link #close()}方法无任何效果，当流被关闭后不会抛出IOException
 * <p>
 * Growth allocates additional chunks without copying existing data; reset releases the chunk references.
 *
 * @author biezhi
 */
public class FastByteArrayOutputStream extends OutputStream {

  private final FastByteBuffer buffer;

  public FastByteArrayOutputStream() {
    this(1024);
  }

  public FastByteArrayOutputStream(int size) {
    buffer = new FastByteBuffer(size);
  }

  /** Use a specialized buffer for chunk allocation and reset, exclusively owned by this stream. */
  protected FastByteArrayOutputStream(FastByteBuffer buffer) {
    this.buffer = buffer;
  }

  @Override
  public void write(byte[] b, int off, int len) {
    buffer.append(b, off, len);
  }

  /** Retains the whole array without copying. The caller must not modify or recycle it until reset. */
  public void writeShared(byte[] bytes) {
    buffer.appendShared(bytes);
  }

  @Override
  public void write(int b) {
    buffer.append((byte) b);
  }

  public int size() {
    return buffer.size();
  }

  /** Compare the written bytes without flattening either stream. Chunk boundaries may differ. */
  public boolean contentEquals(FastByteArrayOutputStream other) {
    if (this == other) return true;
    if (other == null || size() != other.size()) return false;
    int left = 0, right = 0, a = 0, b = 0;
    for (int remaining = size(); remaining > 0;) {
      byte[] x = buffer.array(left);
      byte[] y = other.buffer.array(right);
      int count = Math.min(remaining, Math.min(x.length - a, y.length - b));
      if (!ByteBuffer.wrap(x, a, count).equals(ByteBuffer.wrap(y, b, count))) return false;
      remaining -= count;
      a += count;
      b += count;
      if (a == x.length) { left++; a = 0; }
      if (b == y.length) { right++; b = 0; }
    }
    return true;
  }

  /**
   * 此方法无任何效果，当流被关闭后不会抛出IOException
   */
  @Override
  public void close() {
    // nop
  }

  public void reset() {
    buffer.reset();
  }

  /**
   * 写出
   * @param out 输出流
   * @throws IORuntimeException IO异常
   */
  public void writeTo(OutputStream out) throws IOException {
    writeTo(out, size());
  }

  /** Write the first length bytes directly from the segments without flattening them. */
  public void writeTo(OutputStream out, int length) throws IOException {
    if (length < 0 || length > size()) throw new IndexOutOfBoundsException();
    for (int i = 0; length > 0; i++) {
      byte[] bytes = buffer.array(i);
      int count = Math.min(length, bytes.length);
      out.write(bytes, 0, count);
      length -= count;
    }
  }

  /**
   * 转为Byte数组
   * @return Byte数组
   */
  public byte[] toByteArray() {
    return buffer.toArray();
  }

  @Override
  public String toString() {
    return new String(toByteArray());
  }

  /**
   * 转为字符串
   * @param charsetName 编码
   * @return 字符串
   */
  public String toString(String charsetName) {
    return toString(Charset.forName(charsetName));
  }

  /**
   * 转为字符串
   * @param charset 编码
   * @return 字符串
   */
  public String toString(Charset charset) {
    if (buffer.index() == 0) return new String(buffer.array(0), 0, buffer.offset(), charset);
    return new String(toByteArray(), charset);
  }

}