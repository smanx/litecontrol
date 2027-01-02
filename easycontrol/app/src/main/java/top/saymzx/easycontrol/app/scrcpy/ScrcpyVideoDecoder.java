package top.saymzx.easycontrol.app.scrcpy;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;
import android.view.Surface;

import androidx.annotation.NonNull;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;

import top.saymzx.easycontrol.app.client.decode.DecodecTools;
import top.saymzx.easycontrol.app.entity.AppData;

/**
 * scrcpy 视频解码：MediaCodec 硬解 + 零缓冲渲染。
 * 支持编码重置（旋转/分辨率变化）时用新的尺寸和 csd 重建解码器。
 */
public class ScrcpyVideoDecoder {
  private MediaCodec decodec;
  private final LinkedBlockingQueue<Integer> inputQueue = new LinkedBlockingQueue<>();
  private Surface surface;
  // 保存最近一次 csd，Surface 销毁重建解码器时复用
  private ByteBuffer csd0Copy;
  private ByteBuffer csd1Copy;
  // 视频编码格式："h264" / "h265" / "av1"
  private final String videoCodec;
  // 解码模式（0=硬解优先 1=软解优先 2=只硬解 3=只软解），决定 createDecoder 遍历的候选顺序与是否跨类回退
  private final int decodeMode;
  private final Handler playHandler;
  // 本解码器所属会话的统计对象，多实例互不串扰
  private final VideoStats stats;
  private int width;
  private int height;
  private final Object lock = new Object();
  // 记录不支持 KEY_LOW_LATENCY 的解码器，后续连接不再重复尝试失败配置
  private static final java.util.Set<String> LOW_LATENCY_UNSUPPORTED =
    java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
  // 每渲染一帧回调（用于 FPS 统计，替代 TextureView.onSurfaceTextureUpdated）
  private Runnable frameRenderedListener;

  // 解码耗时采样：仅在性能 HUD 开启时记录（无装箱环形缓冲，避免每帧 Map 操作与 Long 装箱）
  private volatile boolean trackDecodeTime = false;
  // 上一帧送入解码器的时刻，用于识别静止/断流后的陈旧输出样本（避免污染解码耗时统计）
  private volatile long lastQueueInputNs = 0;
  // 无新帧超过该间隔后补发的输出视为陈旧样本；35ms 可过滤静止时编码器 40~50ms
  // 补发的重复帧（20~25fps），同时保留 30fps 以上正常滑动帧（30fps 帧间隔约 33ms）。
  private static final long DECODE_IDLE_GAP_NS = 35_000_000L;
  // 单帧输出耗时上限（正常硬解/软解都在几十毫秒内，超过视为跨静止期的陈旧样本）
  private static final long DECODE_SAMPLE_MAX_NS = 500_000_000L;
  // 送入 MediaCodec 的在途帧上限：限制解码器内部多帧流水线等待，避免排队深度增长拉高延迟。
  // 实测普通/软解 OMX 解码器必须保持默认多帧流水线才能连续出帧（压到 2 帧会频繁超时、画面掉到几帧），
  // 因此只对 Codec2 low-latency 解码器启用（压到 2 帧）；其他解码器 maxInFlightFrames=0 表示不限制。
  // 超时后放行兜底，避免个别解码器依赖下一帧输入时把解码线程卡死。
  private static final int IN_FLIGHT_LOW_LATENCY = 2;
  private static final long IN_FLIGHT_ACQUIRE_TIMEOUT_NS = 40_000_000L;
  // 非低延迟/普通解码器同样限制在途帧数：5 帧上限 + 250ms 超时兜底，正常过载严格守住 5 帧上限，极端异常也能放行防死锁
  private static final int IN_FLIGHT_NORMAL = 5;
  private static final long IN_FLIGHT_NORMAL_TIMEOUT_NS = 250_000_000L;
  // 音画同步阈值（以当前音频播放位置时钟为基准）：画面落后超过 28ms 则丢帧不送显；
  // 提前量超过 25ms 且解码器支持可靠时间戳送显（非老式 OMX）时才定时送显，窗口上限 60ms
  private static final long LATE_DROP_THRESHOLD_US = 28_000L;
  private static final long EARLY_SCHEDULE_MIN_US = 25_000L;
  private static final long MAX_SCHEDULE_AHEAD_US = 60_000L;
  private int maxInFlightFrames = IN_FLIGHT_NORMAL;
  private long inFlightTimeoutNs = IN_FLIGHT_NORMAL_TIMEOUT_NS;
  private int inFlightFrames = 0;
  // queueInputBuffer 的本机时间戳 -> 远端原始视频 PTS：FIFO 队列（无 B 帧时输出顺序与输入一致），O(1) 取队头
  private static final int PTS_QUEUE_CAP = 256;
  private final java.util.ArrayDeque<long[]> ptsQueue = new java.util.ArrayDeque<>();
  private final Object ptsRingLock = new Object();
  // 解码耗时采样环形缓冲：queuePts -> 入队时刻(nanoTime)
  private static final int PTS_RING_CAP = 128;
  private final long[] decRingKey = new long[PTS_RING_CAP];
  private final long[] decRingVal = new long[PTS_RING_CAP];
  private final boolean[] decRingUsed = new boolean[PTS_RING_CAP];
  private int decRingNext = 0, decRingCount = 0;
  private final Object decRingLock = new Object();

  private void putPtsPair(long key, long val) {
    synchronized (ptsRingLock) {
      // 满时只淘汰最老的一条映射，绝不整表清空导致在途解码帧丢失远端 PTS
      while (ptsQueue.size() >= PTS_QUEUE_CAP) ptsQueue.pollFirst();
      ptsQueue.offerLast(new long[]{key, val});
    }
  }

  private long removePtsPair(long key) {
    synchronized (ptsRingLock) {
      if (ptsQueue.isEmpty()) return Long.MIN_VALUE;
      long[] head = ptsQueue.peekFirst();
      if (head[0] == key) {
        ptsQueue.pollFirst();
        return head[1];
      }
      // 兜底：个别解码器偶发乱序输出时按键查找移除
      java.util.Iterator<long[]> it = ptsQueue.iterator();
      while (it.hasNext()) {
        long[] e = it.next();
        if (e[0] == key) {
          it.remove();
          return e[1];
        }
      }
      return Long.MIN_VALUE;
    }
  }

  private void clearPtsPairs() { synchronized (ptsRingLock) { ptsQueue.clear(); } }

  private void putDecStart(long key, long val) {
    synchronized (decRingLock) {
      if (decRingCount > 64) clearDecRingLocked();
      int idx = decRingNext;
      if (!decRingUsed[idx]) decRingCount++;
      decRingKey[idx] = key; decRingVal[idx] = val; decRingUsed[idx] = true;
      decRingNext = (idx + 1) % PTS_RING_CAP;
    }
  }

  private long removeDecStart(long key) {
    synchronized (decRingLock) {
      for (int i = 0; i < PTS_RING_CAP; i++) {
        if (decRingUsed[i] && decRingKey[i] == key) {
          decRingUsed[i] = false; decRingCount--;
          return decRingVal[i];
        }
      }
    }
    return Long.MIN_VALUE;
  }

  private void clearDecRing() { synchronized (decRingLock) { clearDecRingLocked(); } }
  private void clearDecRingLocked() {
    java.util.Arrays.fill(decRingUsed, false);
    decRingNext = 0; decRingCount = 0;
  }

  public interface AudioClock {
    long getAudioPtsUs();
    long getRawAudioPtsUs();
    default void onOutputFrame(long videoPtsUs, long rawAudioPtsUs) {}
    default void onPresentedFrame(long presentationDiffUs) {}
  }
  private volatile AudioClock audioClock;
  // 防黑屏护栏：每次解码器/Surface 重建后首帧必须立即送显（稳态丢帧不设次数上限，避免回跳旧帧顿挫）
  private volatile boolean hasRenderedSinceReset = false;
  // 老式 OMX 解码器对 renderTimestampNs 支持不可靠，直接即时渲染；非 OMX 才走定时送显
  private volatile boolean supportsRenderTimestamp = false;

  public void setAudioClock(AudioClock clock) {
    this.audioClock = clock;
  }
  // 真实输出尺寸回调（MediaCodec 实际输出可能与 session meta 不一致，旋转时尤其明显）
  public interface OnOutputSizeChanged {
    void onOutputSizeChanged(int width, int height);
  }
  private OnOutputSizeChanged sizeListener;

  /** 解码器创建/重建成功时回调该实例实际编码格式（H264/H265/AV1）与是否硬解（按实际解码器名判断）。 */
  public interface OnDecoderMetaListener {
    void onDecoderMeta(String codecLabel, boolean hardware);
  }
  private volatile OnDecoderMetaListener metaListener;
  private volatile String cachedCodecMeta;
  private volatile boolean cachedHwMeta = true;

  public void setOnDecoderMetaListener(OnDecoderMetaListener l) {
    this.metaListener = l;
    if (l != null && cachedCodecMeta != null) l.onDecoderMeta(cachedCodecMeta, cachedHwMeta);
  }

  public void setOnOutputSizeChanged(OnOutputSizeChanged listener) {
    this.sizeListener = listener;
  }

  public void setOnFrameRendered(Runnable listener) {
    this.frameRenderedListener = listener;
  }

  // 解码器重建或发出 resetVideo 后：必须等下一个 IDR 关键帧再投喂，避免把无参考链的 P 帧喂给新硬解器（麒麟等易卡死）
  private volatile boolean waitingForKeyFrame = false;
  public boolean isWaitingForKeyFrame() { return waitingForKeyFrame; }
  public void markWaitingForKeyFrame() { waitingForKeyFrame = true; }
  public void clearWaitingForKeyFrame() { waitingForKeyFrame = false; }
  // 解码器卡死看门狗状态：记录最近一次解码器有输出帧的时刻与复位冷却
  private volatile long lastOutputNs = System.nanoTime();
  private volatile long lastStallResetMs = 0L;
  private volatile boolean pendingStallReset = false;
  public boolean consumeStallResetFlag() {
    if (pendingStallReset) { pendingStallReset = false; return true; }
    return false;
  }

  private final MediaCodec.Callback callback = new MediaCodec.Callback() {
    @Override
    public void onInputBufferAvailable(@NonNull MediaCodec codec, int inIndex) {
      synchronized (lock) {
        if (codec == decodec) inputQueue.offer(inIndex);
      }
    }

    @Override
    public void onOutputBufferAvailable(@NonNull MediaCodec codec, int outIndex, @NonNull MediaCodec.BufferInfo info) {
      synchronized (lock) {
        if (codec == decodec) {
          // 输入 PTS 已设为送入解码器时的本机时间，出队时即可得到解码排队+解码耗时
          long latUs = System.nanoTime() / 1000L - info.presentationTimeUs;
          if (latUs >= 0) stats.addQueueLatency(latUs);
        }
        // 解码耗时：用 pts 取回入队时刻，算送入到解码完成的时间（仅 HUD 开启时记录）
        long start = trackDecodeTime ? removeDecStart(info.presentationTimeUs) : Long.MIN_VALUE;
        if (start != Long.MIN_VALUE) {
            long nowNs = System.nanoTime();
            long costNs = nowNs - start;
            // 过滤静止/断流后补发的陈旧输出：无新帧超过空闲间隔或单帧耗时异常偏大（屏幕静止时
            // 最后一个重复帧的输出回调会拖到下一次刷新才返回，耗时可达秒级），不进入统计。
            if (costNs >= 0 && costNs <= DECODE_SAMPLE_MAX_NS
              && lastQueueInputNs != 0 && nowNs - lastQueueInputNs <= DECODE_IDLE_GAP_NS) {
              stats.addDecodeSample(costNs / 1000);
            }
        }
        // 已重建解码器：旧 codec 的输出直接丢弃，避免混用，也不能动新 codec 的在途计数
        if (codec != decodec) {
          try { codec.releaseOutputBuffer(outIndex, false); } catch (IllegalStateException ignored) { }
          return;
        }
      }
      // 最低延迟渲染 + 音画同步调度：落后声音的帧直接丢弃不送显；提前较多且支持时间戳的解码器定时送显
      boolean rendered = false;
      try {
        lastOutputNs = System.nanoTime();
        long remotePtsUs = removePtsPair(info.presentationTimeUs);
        boolean dropped = false;
        boolean wasRenderedBefore = hasRenderedSinceReset;
        boolean scheduled = false;
        long renderTsNs = 0;
        long presentDiffUs = Long.MIN_VALUE;
        AudioClock clock = audioClock;
        if (remotePtsUs != Long.MIN_VALUE && AppData.setting != null && AppData.setting.getAvSyncEnabled() && clock != null) {
          long rawAudioPtsUs = clock.getRawAudioPtsUs();
          clock.onOutputFrame(remotePtsUs, rawAudioPtsUs);
          long audioPtsUs = clock.getAudioPtsUs();
          if (audioPtsUs != Long.MIN_VALUE) {
            long diffUs = remotePtsUs - audioPtsUs;
            stats.setLastAvDiffUs(diffUs);
            if (diffUs < -LATE_DROP_THRESHOLD_US && wasRenderedBefore) {
              // 在解码输出端丢帧（参考帧已由解码器完成解码，丢显示不破坏参考链、不花屏）；
              // 不设连续丢帧次数上限，持续落后时平滑快进而不是「丢3帧看1帧旧画面」回跳
              codec.releaseOutputBuffer(outIndex, false);
              dropped = true;
              stats.addDroppedFrame();
            } else if (diffUs > EARLY_SCHEDULE_MIN_US && supportsRenderTimestamp) {
              long aheadUs = Math.min(diffUs, MAX_SCHEDULE_AHEAD_US);
              long nowNs = System.nanoTime();
              renderTsNs = nowNs + aheadUs * 1000L;
              scheduled = true;
              long audioAtPresentUs = audioPtsUs + Math.max(0L, (renderTsNs - nowNs) / 1000L);
              presentDiffUs = remotePtsUs - audioAtPresentUs;
            } else {
              presentDiffUs = diffUs;
            }
          }
        }
        if (!dropped) {
          hasRenderedSinceReset = true;
          if (scheduled) codec.releaseOutputBuffer(outIndex, renderTsNs);
          else codec.releaseOutputBuffer(outIndex, true);
          if (wasRenderedBefore && presentDiffUs != Long.MIN_VALUE && clock != null) clock.onPresentedFrame(presentDiffUs);
          rendered = true;
        }
      } catch (IllegalStateException ignored) {
      } finally {
        // 无论渲染还是丢帧都释放输出缓冲并归还一个在途名额，唤醒等待限制的解码线程
        releaseInFlightFrame(codec);
      }
      if (rendered) {
        Runnable r = frameRenderedListener;
        if (r != null) r.run();
      }
    }

    @Override
    public void onError(@NonNull MediaCodec codec, @NonNull MediaCodec.CodecException e) {
      stats.addDecodeError();
      clearPtsPairs();
      synchronized (lock) {
        if (codec == decodec) {
          inFlightFrames = 0;
          lock.notifyAll();
        }
      }
    }

    @Override
    public void onOutputFormatChanged(@NonNull MediaCodec codec, @NonNull MediaFormat format) {
      synchronized (lock) {
        if (codec != decodec) return; // 忽略旧解码器迟到的尺寸回调，避免覆盖新解码器比例
      }
      int w = format.containsKey(MediaFormat.KEY_WIDTH) ? format.getInteger(MediaFormat.KEY_WIDTH) : -1;
      int h = format.containsKey(MediaFormat.KEY_HEIGHT) ? format.getInteger(MediaFormat.KEY_HEIGHT) : -1;
      int rot = format.containsKey(MediaFormat.KEY_ROTATION) ? format.getInteger(MediaFormat.KEY_ROTATION) : 0;
      int cl = format.containsKey("crop-left") ? format.getInteger("crop-left") : 0;
      int cr = format.containsKey("crop-right") ? format.getInteger("crop-right") : (w - 1);
      int ct = format.containsKey("crop-top") ? format.getInteger("crop-top") : 0;
      int cb = format.containsKey("crop-bottom") ? format.getInteger("crop-bottom") : (h - 1);
      // 计算真实显示尺寸：crop 区域，rotation 90/270 时宽高互换
      int dispW = Math.max(1, cr - cl + 1);
      int dispH = Math.max(1, cb - ct + 1);
      if (rot == 90 || rot == 270) {
        int t = dispW; dispW = dispH; dispH = t;
      }
      if (sizeListener != null) sizeListener.onOutputSizeChanged(dispW, dispH);
    }
  };

  private static ByteBuffer copyBuffer(ByteBuffer src) {
    if (src == null) return null;
    ByteBuffer dup = src.duplicate();
    ByteBuffer copy = ByteBuffer.allocate(dup.remaining());
    copy.put(dup);
    copy.flip();
    return copy;
  }

  public ScrcpyVideoDecoder(int width, int height, String videoCodec, ByteBuffer csd0, ByteBuffer csd1,
                            Surface surface, Handler playHandler, int decodeMode, VideoStats stats) throws Exception {
    this.videoCodec = (videoCodec == null) ? "h264" : videoCodec;
    this.decodeMode = decodeMode;
    this.surface = surface;
    this.playHandler = playHandler;
    this.width = width;
    this.height = height;
    this.csd0Copy = copyBuffer(csd0);
    this.csd1Copy = copyBuffer(csd1);
    this.stats = stats != null ? stats : new VideoStats();
    this.stats.reset();
    createDecoder(this.csd0Copy, this.csd1Copy);
  }

  private static class DecoderBuild {
    MediaCodec decoder;
    boolean lowLatency;
  }

  // 针对单个候选解码器依次尝试三档格式配置，全部失败返回 null（不抛出，便于继续试下一个候选）
  private DecoderBuild buildForCandidate(String codecName, String mime, ByteBuffer csd0, ByteBuffer csd1) {
    DecoderBuild out = new DecoderBuild();
    // 1) API 30+ 对候选尝试 KEY_LOW_LATENCY=1 + 实时优先级 + 高 operating-rate
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
      && codecName != null && !codecName.isEmpty()
      && !LOW_LATENCY_UNSUPPORTED.contains(codecName)) {
      try {
        out.decoder = buildConfiguredDecoder(codecName, mime, createLowLatencyFormat(mime, csd0, csd1, true));
        out.lowLatency = true;
        return out;
      } catch (Throwable ignored) {
        LOW_LATENCY_UNSUPPORTED.add(codecName);
      }
    }
    // 2) 带实时优先级与高 operating-rate（不含 KEY_LOW_LATENCY）
    try {
      out.decoder = buildConfiguredDecoder(codecName, mime, createLowLatencyFormat(mime, csd0, csd1, false));
      return out;
    } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    // 3) 最基础格式兜底
    try {
      out.decoder = buildConfiguredDecoder(codecName, mime, createFormat(mime, csd0, csd1));
      return out;
    } catch (Throwable ignored) {
      return null;
    }
  }

  private String mimeType() {
    return DecodecTools.mimeForCodec(videoCodec);
  }

  private String codecLabel() {
    if ("h265".equals(videoCodec)) return "H265";
    if ("av1".equals(videoCodec)) return "AV1";
    return "H264";
  }

  private void createDecoder(ByteBuffer csd0, ByteBuffer csd1) throws Exception {
    String mime = mimeType();
    java.util.ArrayList<String> candidates = DecodecTools.getVideoDecoderCandidates(videoCodec, decodeMode);
    for (String candidate : candidates) {
      DecoderBuild built = buildForCandidate(candidate, mime, csd0, csd1);
      if (built == null || built.decoder == null) continue;
      String actualName = built.decoder.getName();
      // HUD 软硬解标记按实际成功创建的解码器名判定，优先模式发生跨类回退时显示也准确
      boolean hw = actualName != null && !actualName.isEmpty() && !DecodecTools.isSoftwareCodecName(actualName)
        && !actualName.toLowerCase(java.util.Locale.ROOT).contains("android");
      final boolean tightPipeline = built.lowLatency && actualName != null && !actualName.startsWith("OMX.");
      boolean started = false;
      synchronized (lock) {
        inputQueue.clear();
        clearDecRing();
        clearPtsPairs();
        maxInFlightFrames = tightPipeline ? IN_FLIGHT_LOW_LATENCY : IN_FLIGHT_NORMAL;
        inFlightTimeoutNs = tightPipeline ? IN_FLIGHT_ACQUIRE_TIMEOUT_NS : IN_FLIGHT_NORMAL_TIMEOUT_NS;
        inFlightFrames = 0;
        decodec = built.decoder;
        waitingForKeyFrame = true;
        hasRenderedSinceReset = false;
        supportsRenderTimestamp = actualName != null && !actualName.startsWith("OMX.");
        try {
          // 关键顺序：先赋值 decodec 再在锁内调用 start()，杜绝 start() 触发的初始 onInputBufferAvailable
          // 因 codec != decodec 被丢弃（丢弃后 MediaCodec 不重发会导致 inputQueue 永久为空、解码卡死）。
          built.decoder.start();
          started = true;
        } catch (Throwable ignored) {
          decodec = null;
        }
        lock.notifyAll();
      }
      if (!started) {
        try { built.decoder.stop(); } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        try { built.decoder.release(); } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
        continue;
      }
      stats.setDecoder(actualName == null || actualName.isEmpty() ? mime : actualName,
        hw, codecLabel());
      cachedCodecMeta = codecLabel();
      cachedHwMeta = hw;
      OnDecoderMetaListener ml = metaListener;
      if (ml != null) ml.onDecoderMeta(cachedCodecMeta, cachedHwMeta);
      top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "video decoder=" + (actualName == null || actualName.isEmpty() ? mime : actualName)
        + " decodeMode=" + decodeMode + " lowLatencyFormat=" + built.lowLatency + " maxInFlight=" + maxInFlightFrames);
      return;
    }
    throw new Exception(AppData.applicationContext.getString(top.saymzx.easycontrol.app.R.string.toast_decode_mode_unavailable));
  }

  private MediaFormat createLowLatencyFormat(String mime, ByteBuffer csd0, ByteBuffer csd1, boolean withLowLatencyKey) {
    MediaFormat format = createFormat(mime, csd0, csd1);
    // KEY_PRIORITY="priority"（API 23 定义，这里直接写键名兼容更低版本 setInteger）
    format.setInteger("priority", 0);
    if (withLowLatencyKey) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
    // operating-rate 值按 Android 文档规范为字符串，提示解码器硬件满速工作、避免省电低频档位
    format.setString("operating-rate", "120");
    return format;
  }

  // 获取一个在途帧名额：仅 low-latency 解码器启用限制；在途数达到上限时等待输出回调归还（带超时兜底）
  private boolean acquireInFlightFrame(MediaCodec codec) {
    synchronized (lock) {
      if (decodec != codec) return false;
      if (maxInFlightFrames <= 0) return true;
      long deadline = System.nanoTime() + inFlightTimeoutNs;
      while (decodec == codec && inFlightFrames >= maxInFlightFrames) {
        long remainNs = deadline - System.nanoTime();
        if (remainNs <= 0) {
          // 兜底：超时后放行，避免解码器异常/特殊依赖下一帧时把解码线程卡死
          break;
        }
        try {
          lock.wait(remainNs / 1_000_000L, (int) (remainNs % 1_000_000L));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return false;
        }
      }
      if (decodec != codec) return false;
      inFlightFrames++;
      return true;
    }
  }

  // 归还一个在途帧名额；已切换/重建的解码器输出不能影响新解码器的计数
  private void releaseInFlightFrame(MediaCodec codec) {
    if (maxInFlightFrames <= 0) return;
    synchronized (lock) {
      if (decodec == codec && inFlightFrames > 0) {
        inFlightFrames--;
        lock.notifyAll();
      }
    }
  }

  private void resetInFlightFramesLocked() {
    inFlightFrames = 0;
    lock.notifyAll();
  }

  // 解码器在途流水线是否已满：ScrcpyPlayer 用它区分“正常等待解码器归还名额”和真正的网络积压，
  // 避免解码线程在等名额时短暂的帧队列排队被误判为拥塞而触发丢到关键帧。
  public boolean isPipelineFull() {
    if (maxInFlightFrames <= 0) return false;
    synchronized (lock) {
      return decodec != null && inFlightFrames >= maxInFlightFrames;
    }
  }

  private MediaFormat createFormat(String mime, ByteBuffer csd0, ByteBuffer csd1) {
    MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
    // scrcpy server 编码端使用 COLOR_RANGE_LIMITED（TV range 16-235），解码端必须匹配，
    // 否则 YUV→RGB 转换按 FULL range 解析会产生偏色/绿膜。
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
      format.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
    if (csd0 != null) format.setByteBuffer("csd-0", csd0.duplicate());
    if (csd1 != null) format.setByteBuffer("csd-1", csd1.duplicate());
    return format;
  }

  // 只 configure 不 start()；start() 由 createDecoder 在赋值 decodec 后在锁内执行，消除初始回调丢索引竞态
  private MediaCodec buildConfiguredDecoder(String codecName, String mime, MediaFormat format) throws Exception {
    MediaCodec decoder = (codecName != null && !codecName.isEmpty())
      ? MediaCodec.createByCodecName(codecName) : MediaCodec.createDecoderByType(mime);
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && playHandler != null)
        decoder.setCallback(callback, playHandler);
      else decoder.setCallback(callback);
      decoder.configure(format, surface, null, 0);
      return decoder;
    } catch (Throwable e) {
      try { decoder.stop(); } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      try { decoder.release(); } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      throw e instanceof Exception ? (Exception) e : new RuntimeException(e);
    }
  }

  /**
   * 编码重置（旋转/分辨率变化）：用新尺寸与新的 csd 重建解码器。
   */
  // synchronized 串行化重建入口：防止串流线程 reset 与 UI 线程 setSurface 并发重建互清 inputQueue 导致永久无输入槽位。
  // 返回 false 表示新解码器创建失败（此时 decodec 已为 null，调用方必须走重连而非继续黑屏空转）。
  public synchronized boolean reset(int newWidth, int newHeight, ByteBuffer csd0, ByteBuffer csd1) {
    try {
      MediaCodec old;
      synchronized (lock) {
        old = decodec;
        decodec = null; // 阻止旧 callback 继续入队
        inputQueue.clear();
        clearDecRing();
        clearPtsPairs();
        lastQueueInputNs = 0;
        trackDecodeTime = false;
        resetInFlightFramesLocked();
      }
      try { if (old != null) { old.stop(); old.release(); } } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      this.width = newWidth;
      this.height = newHeight;
      if (csd0 != null) this.csd0Copy = copyBuffer(csd0);
      if (csd1 != null) this.csd1Copy = copyBuffer(csd1);
      createDecoder(this.csd0Copy, this.csd1Copy);
      return true;
    } catch (Exception e) {
      top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_stream", "video decoder reset failed: " + e);
      top.saymzx.easycontrol.app.helper.AppLog.ignored(e);
      return false;
    }
  }

  // SurfaceView 切换/重建时更换输出 Surface：优先 setOutputSurface，失败则重建解码器
  public synchronized boolean setSurface(Surface newSurface) {
    if (newSurface == null || !newSurface.isValid()) return false;
    MediaCodec codec;
    synchronized (lock) {
      this.surface = newSurface;
      codec = decodec;
    }
    if (codec != null) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        try {
          codec.setOutputSurface(newSurface);
          return false;
        } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      }
      MediaCodec old;
      synchronized (lock) {
        old = decodec;
        decodec = null;
        inputQueue.clear();
        clearDecRing();
        clearPtsPairs();
        lastQueueInputNs = 0;
        resetInFlightFramesLocked();
      }
      try { if (old != null) { old.stop(); old.release(); } } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    try {
      createDecoder(csd0Copy, csd1Copy);
      return true;
    } catch (Exception ignored) {
      return false;
    }
  }

  // SurfaceView 的 Surface 销毁：释放当前解码器，避免向失效 Surface 输出；新 Surface 到来再重建
  public synchronized void onSurfaceDestroyed() {
    waitingForKeyFrame = true;
    hasRenderedSinceReset = false;
    MediaCodec old;
    synchronized (lock) {
      old = decodec;
      decodec = null;
      inputQueue.clear();
      clearDecRing();
      clearPtsPairs();
      lastQueueInputNs = 0;
      resetInFlightFramesLocked();
    }
    try { if (old != null) { old.stop(); old.release(); } } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }

  // 返回值：true 表示该压缩包已成功送入 MediaCodec 输入缓冲；false 表示未送入（重建中/输入槽超时/异常）。
  // 等待输入缓冲的总时长有硬上限（250ms），保证 videoLoop 读流线程绝不会被单次 decode 永久卡死、停止读取网络 socket。
  private long lastQueuePtsUs = 0L;

  // 生成严格递增的本机入队时间戳（us）：避免同一微秒内两帧 key 相同导致 PTS 映射互相覆盖、AV 同步错判
  private long nextUniqueQueuePtsUs() {
    long nowUs = System.nanoTime() / 1000L;
    if (nowUs <= lastQueuePtsUs) nowUs = lastQueuePtsUs + 1L;
    lastQueuePtsUs = nowUs;
    return nowUs;
  }

  public boolean decode(ByteBuffer data, long ptsUs) throws Exception {
    final long deadlineNs = System.nanoTime() + 250_000_000L;
    while (true) {
      MediaCodec codec;
      synchronized (lock) {
        codec = decodec;
      }
      if (codec == null) return false; // 正在重建，丢弃该帧
      // 看门狗：若在途名额满且解码器持续 1 秒以上无任何输出帧（硬解器扣住参考帧不吐导致永久 250ms 超时 4fps 死循环），
      // 立即 flush 清空解码器卡死流水线并请求关键帧复位（3 秒冷却防抖动）。
      long watchNowNs = System.nanoTime();
      long nowMs = System.currentTimeMillis();
      if (maxInFlightFrames > 0 && watchNowNs - lastOutputNs > 1_000_000_000L && nowMs - lastStallResetMs > 3000L) {
        synchronized (lock) {
          if (decodec == codec && inFlightFrames >= maxInFlightFrames && watchNowNs - lastOutputNs > 1_000_000_000L) {
            top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_stream", "video decoder stall watchdog rebuilding codec (inFlight timeout)");
            // 用完整重建替代 codec.flush()：flush 会回收全部输入索引所有权并异步重发回调，与残留队列索引交错时
            // 会触发 getInputBuffer "index is not owned by client" 返回 null，导致关键帧迟迟喂不进解码器。
            // 完整 reset 先让 decodec=null 并 stop/release 旧解码器（旧索引随之失效销毁），再全新 configure+start 新解码器，
            // 新索引干净入队，彻底消除索引所有权错乱。必须先更新冷却时间戳防重入。
            lastStallResetMs = nowMs;
            lastOutputNs = System.nanoTime();
            boolean ok = reset(width, height, csd0Copy, csd1Copy);
            synchronized (lock) {
              waitingForKeyFrame = true;
            }
            if (!ok) throw new java.io.IOException("video decoder stall rebuild failed");
            pendingStallReset = true;
            return false;
          }
        }
      }
      // 剩余可等待时间不超过 deadline：单次 poll 超时立即返回 false，让 videoLoop 继续读网络流或处理看门狗/关键帧请求
      long remainNs = deadlineNs - System.nanoTime();
      if (remainNs <= 0) return false;
      long pollNs = Math.min(remainNs, 50_000_000L);
      Integer polled = inputQueue.poll(pollNs, java.util.concurrent.TimeUnit.NANOSECONDS);
      if (polled == null) continue;
      int inIndex = polled;
      synchronized (lock) {
        if (decodec != codec) return false;
      }
      if (!acquireInFlightFrame(codec)) return false;
      try {
        ByteBuffer in = codec.getInputBuffer(inIndex);
        if (in == null) {
          releaseInFlightFrame(codec);
          return handleLostInputSlot(codec);
        }
        int size = data.remaining();
        long queuePtsUs = nextUniqueQueuePtsUs();
        in.clear();
        in.put(data);
        codec.queueInputBuffer(inIndex, 0, size, queuePtsUs, 0);
        putPtsPair(queuePtsUs, ptsUs);
        trackDecodeTime = AppData.setting != null && AppData.setting.getPerfHudEnabled();
        if (trackDecodeTime) {
          long nowNs = System.nanoTime();
          long gapNs = lastQueueInputNs == 0 ? 0 : nowNs - lastQueueInputNs;
          if (gapNs > 200_000_000L) clearDecRing();
          lastQueueInputNs = nowNs;
          if (gapNs == 0 || gapNs <= DECODE_IDLE_GAP_NS) putDecStart(queuePtsUs, nowNs);
        } else if (decRingCount > 0) {
          clearDecRing();
        }
        return true;
      } catch (IllegalStateException | IllegalArgumentException e) {
        releaseInFlightFrame(codec);
        return handleLostInputSlot(codec);
      }
    }
  }

  // MediaCodec 不会为「已出队但未 queue 回去」的输入索引重新回调 onInputBufferAvailable。
  // 因此槽位失效/写入异常后绝不能再投喂下一帧混用坏队列：带 3s 冷却走完整重建并请求关键帧；冷却期内复发则抛错让上层重连。
  private boolean handleLostInputSlot(MediaCodec codec) throws java.io.IOException {
    long nowMs = System.currentTimeMillis();
    if (nowMs - lastStallResetMs > 3000L) {
      lastStallResetMs = nowMs;
      boolean ok = reset(width, height, csd0Copy, csd1Copy);
      waitingForKeyFrame = true;
      if (!ok) throw new java.io.IOException("video decoder rebuild after slot loss failed");
      pendingStallReset = true;
      return false;
    }
    throw new java.io.IOException("video input slot error twice in 3s on codec " + codec.getName());
  }

  public void release() {
    MediaCodec old;
    synchronized (lock) {
      old = decodec;
      decodec = null;
      inputQueue.clear();
      clearDecRing();
      clearPtsPairs();
      lastQueueInputNs = 0;
      trackDecodeTime = false;
      resetInFlightFramesLocked();
    }
    try { if (old != null) { old.stop(); old.release(); } } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }
}
