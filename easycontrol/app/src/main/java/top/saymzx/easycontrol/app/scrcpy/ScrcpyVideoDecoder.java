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
  private int width;
  private int height;
  private final Object lock = new Object();
  // 记录不支持 KEY_LOW_LATENCY 的解码器，后续连接不再重复尝试失败配置
  private static final java.util.Set<String> LOW_LATENCY_UNSUPPORTED =
    java.util.concurrent.ConcurrentHashMap.newKeySet();
  // 每渲染一帧回调（用于 FPS 统计，替代 TextureView.onSurfaceTextureUpdated）
  private Runnable frameRenderedListener;

  // 解码耗时采样：ptsUs -> 入队时刻(nanoTime)，仅在性能 HUD 开启时记录，避免每帧 Map 操作与装箱
  private final Map<Long, Long> decodeStartTime = new ConcurrentHashMap<>();
  private volatile boolean trackDecodeTime = false;
  // 远端编码器 PTS 映射到本机单调时钟，避免直接把“对端开机时间”送给 SurfaceFlinger 导致
  // 每帧打印 "Timestamp seems implausible relative to expectedPresent" 并干扰呈现时序
  private volatile long ptsBaseRemoteUs = Long.MIN_VALUE;
  private volatile long ptsBaseLocalUs = 0;
  private volatile long lastRemotePtsUs = Long.MIN_VALUE;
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
  // 音画同步阈值（以当前音频播放位置时钟为基准）：画面落后超过 28ms 则丢帧不送显；提前超过 5ms 则按精确时刻定时送显
  private static final long LATE_DROP_THRESHOLD_US = 28_000L;
  private static final long EARLY_SCHEDULE_MIN_US = 5_000L;
  private static final long MAX_SCHEDULE_AHEAD_US = 50_000L;
  private int maxInFlightFrames = IN_FLIGHT_NORMAL;
  private long inFlightTimeoutNs = IN_FLIGHT_NORMAL_TIMEOUT_NS;
  private int inFlightFrames = 0;
  // queueInputBuffer 的本机时间戳 -> 远端原始视频 PTS，用于出队时对齐音频时钟
  private final Map<Long, Long> remotePtsByQueuePts = new ConcurrentHashMap<>();

  public interface AudioClock {
    long getAudioPtsUs();
  }
  private volatile AudioClock audioClock;

  public void setAudioClock(AudioClock clock) {
    this.audioClock = clock;
  }
  // 真实输出尺寸回调（MediaCodec 实际输出可能与 session meta 不一致，旋转时尤其明显）
  public interface OnOutputSizeChanged {
    void onOutputSizeChanged(int width, int height);
  }
  private OnOutputSizeChanged sizeListener;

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
          if (latUs >= 0) VideoStats.addQueueLatency(latUs);
        }
        // 解码耗时：用 pts 取回入队时刻，算送入到解码完成的时间（仅 HUD 开启时记录）
        if (trackDecodeTime && !decodeStartTime.isEmpty()) {
          Long start = decodeStartTime.remove(info.presentationTimeUs);
          if (start != null) {
            long nowNs = System.nanoTime();
            long costNs = nowNs - start;
            // 过滤静止/断流后补发的陈旧输出：无新帧超过空闲间隔或单帧耗时异常偏大（屏幕静止时
            // 最后一个重复帧的输出回调会拖到下一次刷新才返回，耗时可达秒级），不进入统计。
            if (costNs >= 0 && costNs <= DECODE_SAMPLE_MAX_NS
              && lastQueueInputNs != 0 && nowNs - lastQueueInputNs <= DECODE_IDLE_GAP_NS) {
              VideoStats.addDecodeSample(costNs / 1000);
            }
          }
        }
        // 已重建解码器：旧 codec 的输出直接丢弃，避免混用，也不能动新 codec 的在途计数
        if (codec != decodec) {
          try { codec.releaseOutputBuffer(outIndex, false); } catch (IllegalStateException ignored) { }
          return;
        }
      }
      // 最低延迟渲染 + 音画同步调度：落后声音的帧直接丢弃不送显，提前的帧按目标时刻提交给 SurfaceFlinger
      boolean rendered = false;
      try {
        lastOutputNs = System.nanoTime();
        Long remotePtsObj = remotePtsByQueuePts.remove(info.presentationTimeUs);
        boolean dropped = false;
        boolean scheduled = false;
        long renderTsNs = 0;
        if (remotePtsObj != null && AppData.setting != null && AppData.setting.getAvSyncEnabled()) {
          AudioClock clock = audioClock;
          long audioPtsUs = clock != null ? clock.getAudioPtsUs() : Long.MIN_VALUE;
          if (audioPtsUs != Long.MIN_VALUE) {
            long diffUs = remotePtsObj - audioPtsUs;
            VideoStats.setLastAvDiffUs(diffUs);
            if (diffUs < -LATE_DROP_THRESHOLD_US) {
              // 在解码输出端丢帧（而非输入压缩包端丢帧）：参考帧运动补偿已由解码器完成，丢显示不破坏参考链、不花屏
              codec.releaseOutputBuffer(outIndex, false);
              dropped = true;
              VideoStats.addDroppedFrame();
            } else if (diffUs > EARLY_SCHEDULE_MIN_US) {
              long aheadUs = Math.min(diffUs, MAX_SCHEDULE_AHEAD_US);
              renderTsNs = System.nanoTime() + aheadUs * 1000L;
              scheduled = true;
            }
          }
        }
        if (!dropped) {
          if (scheduled) codec.releaseOutputBuffer(outIndex, renderTsNs);
          else codec.releaseOutputBuffer(outIndex, true);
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
      VideoStats.addDecodeError();
      remotePtsByQueuePts.clear();
      synchronized (lock) {
        if (codec == decodec) {
          inFlightFrames = 0;
          lock.notifyAll();
        }
      }
    }

    @Override
    public void onOutputFormatChanged(@NonNull MediaCodec codec, @NonNull MediaFormat format) {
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
                            Surface surface, Handler playHandler, int decodeMode) throws Exception {
    this.videoCodec = (videoCodec == null) ? "h264" : videoCodec;
    this.decodeMode = decodeMode;
    this.surface = surface;
    this.playHandler = playHandler;
    this.width = width;
    this.height = height;
    this.csd0Copy = copyBuffer(csd0);
    this.csd1Copy = copyBuffer(csd1);
    VideoStats.reset();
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
    } catch (Throwable ignored) {
    }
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
        decodeStartTime.clear();
        remotePtsByQueuePts.clear();
        maxInFlightFrames = tightPipeline ? IN_FLIGHT_LOW_LATENCY : IN_FLIGHT_NORMAL;
        inFlightTimeoutNs = tightPipeline ? IN_FLIGHT_ACQUIRE_TIMEOUT_NS : IN_FLIGHT_NORMAL_TIMEOUT_NS;
        inFlightFrames = 0;
        decodec = built.decoder;
        waitingForKeyFrame = true;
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
        try { built.decoder.stop(); } catch (Throwable ignored) { }
        try { built.decoder.release(); } catch (Throwable ignored) { }
        continue;
      }
      VideoStats.setDecoder(actualName == null || actualName.isEmpty() ? mime : actualName,
        hw, codecLabel());
      android.util.Log.i("Easycontrol_stream", "video decoder=" + (actualName == null || actualName.isEmpty() ? mime : actualName)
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
      try { decoder.stop(); } catch (Throwable ignored) { }
      try { decoder.release(); } catch (Throwable ignored) { }
      throw e instanceof Exception ? (Exception) e : new RuntimeException(e);
    }
  }

  /**
   * 编码重置（旋转/分辨率变化）：用新尺寸与新的 csd 重建解码器。
   */
  // synchronized 串行化重建入口：防止串流线程 reset 与 UI 线程 setSurface 并发重建互清 inputQueue 导致永久无输入槽位
  public synchronized void reset(int newWidth, int newHeight, ByteBuffer csd0, ByteBuffer csd1) {
    try {
      MediaCodec old;
      synchronized (lock) {
        old = decodec;
        decodec = null; // 阻止旧 callback 继续入队
        inputQueue.clear();
        decodeStartTime.clear();
        remotePtsByQueuePts.clear();
        lastQueueInputNs = 0;
        trackDecodeTime = false;
        ptsBaseRemoteUs = Long.MIN_VALUE;
        lastRemotePtsUs = Long.MIN_VALUE;
        resetInFlightFramesLocked();
      }
      try { if (old != null) { old.stop(); old.release(); } } catch (Exception ignored) { }
      this.width = newWidth;
      this.height = newHeight;
      this.csd0Copy = copyBuffer(csd0);
      this.csd1Copy = copyBuffer(csd1);
      createDecoder(this.csd0Copy, this.csd1Copy);
    } catch (Exception ignored) {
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
        } catch (Exception ignored) {
        }
      }
      MediaCodec old;
      synchronized (lock) {
        old = decodec;
        decodec = null;
        inputQueue.clear();
        decodeStartTime.clear();
        remotePtsByQueuePts.clear();
        lastQueueInputNs = 0;
        resetInFlightFramesLocked();
      }
      try { if (old != null) { old.stop(); old.release(); } } catch (Exception ignored) { }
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
    MediaCodec old;
    synchronized (lock) {
      old = decodec;
      decodec = null;
      inputQueue.clear();
      decodeStartTime.clear();
      remotePtsByQueuePts.clear();
      lastQueueInputNs = 0;
      resetInFlightFramesLocked();
    }
    try { if (old != null) { old.stop(); old.release(); } } catch (Exception ignored) { }
  }

  // 将远端 PTS(us) 线性映射到本机 System.nanoTime 时间轴(us)，保留帧间隔；
  // 远端 PTS 回退（编码器重启）或与本机偏差超过 5 秒时重新对齐，保证时间戳对本机始终合理。
  private long normalizePtsUs(long remotePtsUs) {
    long localNowUs = System.nanoTime() / 1000L;
    long normalized;
    if (ptsBaseRemoteUs == Long.MIN_VALUE) {
      ptsBaseRemoteUs = remotePtsUs;
      ptsBaseLocalUs = localNowUs;
      normalized = localNowUs;
    } else {
      normalized = ptsBaseLocalUs + (remotePtsUs - ptsBaseRemoteUs);
      if (remotePtsUs < lastRemotePtsUs || Math.abs(normalized - localNowUs) > 5_000_000L) {
        ptsBaseRemoteUs = remotePtsUs;
        ptsBaseLocalUs = localNowUs;
        normalized = localNowUs;
      }
    }
    lastRemotePtsUs = remotePtsUs;
    return normalized;
  }

  public void decode(ByteBuffer data, long ptsUs) throws InterruptedException {
    while (true) {
      MediaCodec codec;
      synchronized (lock) {
        codec = decodec;
      }
      if (codec == null) return; // 正在重建，丢弃该帧
      // 看门狗：若在途名额满且解码器持续 1 秒以上无任何输出帧（硬解器扣住参考帧不吐导致永久 250ms 超时 4fps 死循环），
      // 立即 flush 清空解码器卡死流水线并请求关键帧复位（3 秒冷却防抖动）。
      long watchNowNs = System.nanoTime();
      long nowMs = System.currentTimeMillis();
      if (maxInFlightFrames > 0 && watchNowNs - lastOutputNs > 1_000_000_000L && nowMs - lastStallResetMs > 3000L) {
        synchronized (lock) {
          if (decodec == codec && inFlightFrames >= maxInFlightFrames && watchNowNs - lastOutputNs > 1_000_000_000L) {
            try { codec.flush(); } catch (Exception ignored) {}
            inputQueue.clear();
            decodeStartTime.clear();
            remotePtsByQueuePts.clear();
            lastQueueInputNs = 0;
            resetInFlightFramesLocked();
            waitingForKeyFrame = true;
            lastStallResetMs = System.currentTimeMillis();
            lastOutputNs = System.nanoTime();
            pendingStallReset = true;
            android.util.Log.w("Easycontrol_stream", "video decoder stall watchdog flushed codec (inFlight timeout)");
            return;
          }
        }
      }
      // 阻塞等待可用输入 buffer（替代 sleep(2) 轮询，消除每帧最多 2ms 的轮询延迟）。
      // 用带超时的 poll：解码器重建时 decodec 变 null，超时后重新检查即可退出。
      Integer polled = inputQueue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS);
      if (polled == null) continue;
      int inIndex = polled;
      // 等待期间解码器可能已重建，重新取一次并核对，避免用旧 codec + 新 index
      synchronized (lock) {
        if (decodec != codec) return;
      }
      // 限制在途帧数：解码器内部流水线满时先等输出回调归还名额，避免多帧排队拉高延迟
      if (!acquireInFlightFrame(codec)) return;
      try {
        ByteBuffer in = codec.getInputBuffer(inIndex);
        if (in == null) {
          releaseInFlightFrame(codec);
          continue;
        }
        int size = data.remaining();
        long queuePtsUs = System.nanoTime() / 1000L;
        in.clear();
        in.put(data);
        codec.queueInputBuffer(inIndex, 0, size, queuePtsUs, 0);
        // 记录远端原始 PTS 供出队音画同步对齐（与 HUD 开关无关，始终维护）
        if (remotePtsByQueuePts.size() > 96) remotePtsByQueuePts.clear();
        remotePtsByQueuePts.put(queuePtsUs, ptsUs);
        // 记录入队时刻，输出时按 pts 算解码耗时（HUD 未开启时不做 Map 读写/装箱）
        trackDecodeTime = AppData.setting != null && AppData.setting.getPerfHudEnabled();
        if (trackDecodeTime) {
          long nowNs = System.nanoTime();
          long gapNs = lastQueueInputNs == 0 ? 0 : nowNs - lastQueueInputNs;
          // 距离上一帧太久说明中间静止/断流：清掉旧的待匹配记录，避免新帧到达后才回调的旧帧
          // 以秒级“解码耗时”进入统计。
          if (gapNs > 200_000_000L) decodeStartTime.clear();
          lastQueueInputNs = nowNs;
          // 慢速重复帧（静止时编码器 40~50ms 补发的重复帧）的流水线等待不具代表性，
          // 不计入解码耗时，避免静止时统计值虚高到 100ms+；正常滑动 60fps 帧间隔约 16ms。
          if (gapNs == 0 || gapNs <= DECODE_IDLE_GAP_NS) decodeStartTime.put(queuePtsUs, nowNs);
          if (decodeStartTime.size() > 64) decodeStartTime.clear();
        } else if (!decodeStartTime.isEmpty()) {
          decodeStartTime.clear();
        }
        return;
      } catch (Exception ignored) {
        releaseInFlightFrame(codec);
        return;
      }
    }
  }

  public void release() {
    MediaCodec old;
    synchronized (lock) {
      old = decodec;
      decodec = null;
      inputQueue.clear();
      decodeStartTime.clear();
      remotePtsByQueuePts.clear();
      lastQueueInputNs = 0;
      trackDecodeTime = false;
      resetInFlightFramesLocked();
    }
    try { if (old != null) { old.stop(); old.release(); } } catch (Exception ignored) { }
  }
}
