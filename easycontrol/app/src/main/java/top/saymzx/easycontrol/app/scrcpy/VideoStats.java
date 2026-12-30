package top.saymzx.easycontrol.app.scrcpy;

/**
 * 单个投屏会话的视频解码统计：由 ScrcpyVideoDecoder 采集，供该会话自己的 HUD 读取。
 * 按会话实例持有，多实例并发时互不覆盖/清零（不再用全局静态字段）。
 */
public final class VideoStats {
  private volatile String codecName = "";      // 解码器名称
  private volatile boolean hardware = true;    // 是否硬解
  private volatile String codec = "H264";      // 视频格式 H264/H265
  private volatile long decodeLatencyUs = 0;   // 解码耗时（滑动窗口均值，微秒）
  private volatile long droppedFrames = 0;     // 主动丢弃的帧数（拥塞/等待关键帧/队列满）
  private volatile long decodeErrors = 0;      // MediaCodec 解码错误次数
  // 最近一帧送显/丢帧时相对当前声音时钟的偏差（微秒）：正=画面比声音早，负=画面比声音晚；未同步或无时钟为 MIN_VALUE
  private volatile long lastAvDiffUs = Long.MIN_VALUE;

  // 解码排队延迟统计：送入 MediaCodec 到出队回调的耗时（含解码器内部多帧流水线等待）
  private final java.util.concurrent.atomic.AtomicLong qLatSumUs = new java.util.concurrent.atomic.AtomicLong();
  private final java.util.concurrent.atomic.AtomicLong qLatCount = new java.util.concurrent.atomic.AtomicLong();
  private final java.util.concurrent.atomic.AtomicLong qLatMaxUs = new java.util.concurrent.atomic.AtomicLong();

  public void addQueueLatency(long latencyUs) {
    if (latencyUs < 0 || latencyUs > 5_000_000L) return;
    qLatSumUs.addAndGet(latencyUs);
    qLatCount.incrementAndGet();
    long curMax = qLatMaxUs.get();
    while (latencyUs > curMax && !qLatMaxUs.compareAndSet(curMax, latencyUs)) curMax = qLatMaxUs.get();
  }

  public String takeQueueLatencyStats() {
    long count = qLatCount.getAndSet(0);
    long sum = qLatSumUs.getAndSet(0);
    long max = qLatMaxUs.getAndSet(0);
    if (count == 0) return "0/0";
    return String.format(java.util.Locale.ROOT, "%.1f/%.1f", sum / 1000.0 / count, max / 1000.0);
  }

  // 最近若干帧的解码耗时样本。用固定窗口均值并剔除单个最大值，避免偶发卡顿
  // （如静止后补发的陈旧帧）把显示值长时间拉高；同时保留对真实持续高耗时的反映。
  private static final int SAMPLE_WINDOW = 16;
  private final long[] samples = new long[SAMPLE_WINDOW];
  private int sampleCount = 0;
  private int sampleIndex = 0;

  public synchronized void reset() {
    codecName = "";
    hardware = true;
    codec = "H264";
    decodeLatencyUs = 0;
    droppedFrames = 0;
    decodeErrors = 0;
    lastAvDiffUs = Long.MIN_VALUE;
    sampleCount = 0;
    sampleIndex = 0;
    qLatSumUs.set(0);
    qLatCount.set(0);
    qLatMaxUs.set(0);
  }

  public void setDecoder(String name, boolean hw, String videoCodec) {
    codecName = name;
    hardware = hw;
    codec = videoCodec;
  }

  // 记录一帧解码耗时样本并重算滑动窗口均值
  public synchronized void addDecodeSample(long latencyUs) {
    samples[sampleIndex] = latencyUs;
    sampleIndex = (sampleIndex + 1) % SAMPLE_WINDOW;
    if (sampleCount < SAMPLE_WINDOW) sampleCount++;
    long sum = 0;
    long max = Long.MIN_VALUE;
    for (int i = 0; i < sampleCount; i++) {
      long v = samples[i];
      sum += v;
      if (v > max) max = v;
    }
    if (sampleCount > 2) decodeLatencyUs = (sum - max) / (sampleCount - 1);
    else decodeLatencyUs = sum / sampleCount;
  }

  public void addDroppedFrame() { droppedFrames++; }
  public void addDroppedFrames(long count) { if (count > 0) droppedFrames += count; }
  public void addDecodeError() { decodeErrors++; }

  public String getCodecName() { return codecName; }
  public boolean isHardware() { return hardware; }
  public String getCodec() { return codec; }
  public long getDecodeLatencyMs() { return decodeLatencyUs / 1000; }
  public long getDroppedFrames() { return droppedFrames; }
  public long getDecodeErrors() { return decodeErrors; }
  public void setLastAvDiffUs(long v) { lastAvDiffUs = v; }
  public long getLastAvDiffUs() { return lastAvDiffUs; }
}
