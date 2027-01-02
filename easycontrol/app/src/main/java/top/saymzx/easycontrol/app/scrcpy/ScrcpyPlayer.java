package top.saymzx.easycontrol.app.scrcpy;

import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.client.Client;

/**
 * scrcpy 播放器：三路 socket 接收线程 + 帧解包 + 解码 + 控制写线程。
 *
 * 低延迟策略（参照 1.5.7 原版）：
 * - 视频：读取即解码的单线程阻塞流水线，客户端不维护帧队列；解码来不及时直接阻塞读取，
 *   由 BufferStream 低水位背压挂起 ADB OKAY，把压力传导到服务端编码器，避免积压上百毫秒旧帧
 *   与“等关键帧”的长时间冻结。
 * - 音频：默认 audio_codec=raw，收到裸 PCM 直接写 AudioTrack，绕过 AAC 编解码算法延迟。
 * - 所有串流线程设为 MAX_PRIORITY，系统繁忙时减少调度延迟。
 * 编码重置（旋转/分辨率变化）：识别 server 发来的 session meta，重建解码器。
 */
public class ScrcpyPlayer {
  private final ScrcpyStream stream;
  private ScrcpyVideoDecoder videoDecoder;
  private ScrcpyAudioDecoder audioDecoder;
  private final Handler playHandler;
  private final HandlerThread playThread;
  // 音频解码回调单独线程：AudioTrack WRITE_BLOCKING 可能阻塞，若与视频共用回调线程会拖慢视频渲染。
  private HandlerThread audioPlayThread;
  private Handler audioPlayHandler;
  private final boolean withAudio;
  private final String uuid;
  // 是否连接时执行了关屏（用于断连时补发亮屏，弥补 scrcpy cleanUp 在 isScreenOn=false 时跳过恢复的缺陷）
  private final boolean turnScreenOff;
  private volatile boolean closed = false;

  // 网络传输速率统计：接收线程累加视频字节数，每秒算一次 Mbps
  // 参照 1.5.7：视频采用“读取即解码”的单线程阻塞流水线，不在客户端堆积帧队列。
  // 解码器跟不上时，读取线程自然阻塞 → BufferStream 超过水位挂起 ADB OKAY → 服务端阻塞，
  // 让背压一路传递到编码端（由系统丢帧），避免帧队列越积越高造成持续延迟和等关键帧卡死。
  private final java.util.concurrent.atomic.AtomicLong videoBytes = new java.util.concurrent.atomic.AtomicLong();
  private final java.util.concurrent.atomic.AtomicLong videoInputFrames = new java.util.concurrent.atomic.AtomicLong();
  private final java.util.concurrent.atomic.AtomicLong videoRenderedFrames = new java.util.concurrent.atomic.AtomicLong();
  private volatile long bitrateLastTime = 0;
  private volatile double lastMbps = 0;
  // 会话级音画时钟偏差校准：先用「解码输出帧远端 PTS vs 扬声器正在播放 PTS」在低抖动窗口粗校准固定时钟偏差，
  // 再用已送显帧的计划时刻残余偏差做小幅度慢速微调（限幅在粗校准值 ±60ms 内），不再用网络刚到包 PTS 一次性锁死。
  private volatile long latestVideoPtsUs = Long.MIN_VALUE;
  private volatile long audioClockBiasUs = 0L;
  private final Object audioBiasLock = new Object();
  private static final int BIAS_WIN = 24;
  private final long[] biasCoarseRing = new long[BIAS_WIN];
  private int biasCoarseHead = 0, biasCoarseCount = 0;
  private volatile boolean biasCoarseDone = false;
  private long baseCalibratedBiasUs = 0L;
  private final long[] biasFineRing = new long[BIAS_WIN];
  private int biasFineHead = 0, biasFineCount = 0;
  private long lastBiasAdjustMs = 0L;
  private final long playerStartMs = System.currentTimeMillis();
  private final Thread controlThread;
  private Thread videoThread;
  private Thread audioInThread;
  private Thread audioDecodeThread;
  private Surface currentVideoSurface;
  private boolean surfaceLost = false;
  // 本会话独立的视频统计（多实例并发时互不覆盖）
  private final VideoStats videoStats = new VideoStats();
  public VideoStats getVideoStats() { return videoStats; }

  // 音频帧槽位复用池：raw PCM 每 20ms 一帧，避免每帧 new byte[12]/byte[size]/Frame 造成持续 GC
  private static final int AUDIO_SLOT_POOL_SIZE = 6;
  private final java.util.concurrent.ArrayBlockingQueue<AudioSlot> audioSlots =
    new java.util.concurrent.ArrayBlockingQueue<>(AUDIO_SLOT_POOL_SIZE);
  private static final class AudioSlot {
    final byte[] meta = new byte[12];
    final ByteBuffer metaBuf = ByteBuffer.wrap(meta);
    byte[] data = new byte[16 * 1024];
    ByteBuffer dataBuf = ByteBuffer.wrap(data);
    final ScrcpyProtocol.Frame frame = new ScrcpyProtocol.Frame();
    AudioSlot() { frame.tag = this; }
  }

  // 视频帧头复用缓冲（仅视频线程使用）
  private final ByteBuffer videoHeaderBuf = ByteBuffer.wrap(new byte[12]);
  // 视频帧负载复用缓冲（仅视频线程使用）：避免每帧 new byte[] + new Frame + ByteBuffer.wrap
  // 产生大量短命对象引发 GC 停顿，也省掉一次中间 byte[] 分配。
  private byte[] videoPayloadBuf = new byte[64 * 1024];
  private ByteBuffer videoPayload = ByteBuffer.wrap(videoPayloadBuf);
  private final ScrcpyProtocol.Frame videoFrame = new ScrcpyProtocol.Frame();
  // 音频编码模式（AAC/OPUS）：单帧槽位丢弃积压只留最新（每帧独立可解码，丢弃无害）。
  private final Object audioLock = new Object();
  private ScrcpyProtocol.Frame latestAudioFrame = null;
  // 音频 raw 模式：低延迟 FIFO。保留 3 包（约 64ms）作为抗网络抖动余量，兼顾低延迟与减少频繁丢 PCM
  // 导致的声音跳变/咔哒及音画时钟拉扯。
  private static final int RAW_AUDIO_QUEUE_CAPACITY = 3;
  private final java.util.concurrent.ArrayBlockingQueue<ScrcpyProtocol.Frame> rawAudioQueue =
    new java.util.concurrent.ArrayBlockingQueue<>(RAW_AUDIO_QUEUE_CAPACITY);

  /**
   * 读取一个视频数据块：可能是 session meta（尺寸变化）或普通帧。
   * 返回 null 表示读到 session meta（已处理尺寸）。
   */
  private ScrcpyProtocol.Frame readVideoBlock(ByteStream bs) throws Exception {
    // 读 12 字节头（复用缓冲区，避免每帧分配）
    byte[] header = videoHeaderBuf.array();
    bs.readInto(header, 0, 12);
    videoHeaderBuf.clear();
    long first = videoHeaderBuf.getInt() & 0xFFFFFFFFL; // 前 4 字节
    // session meta: 前 4 字节 = 0x80000000 (最高位 1)
    if ((first & 0x80000000L) != 0) {
      int width = videoHeaderBuf.getInt();
      int height = videoHeaderBuf.getInt();
      onNewSession(width, height);
      return null;
    }
    // 普通帧：前 8 字节是 ptsAndFlags，后 4 字节是 size
    long ptsAndFlags = (first << 32) | (videoHeaderBuf.getInt() & 0xFFFFFFFFL);
    int size = videoHeaderBuf.getInt();
    if (size < 0 || size > (16 << 20)) throw new java.io.IOException("invalid video packet size: " + size);
    if (size > videoPayloadBuf.length) {
      // 按 2 倍扩容，避免大关键帧后每帧频繁扩容
      int newCap = Math.max(size, Math.min(16 << 20, videoPayloadBuf.length * 2));
      videoPayloadBuf = new byte[newCap];
      videoPayload = ByteBuffer.wrap(videoPayloadBuf);
    }
    bs.readInto(videoPayloadBuf, 0, size);
    videoPayload.clear();
    videoPayload.limit(size);
    videoFrame.dataBuffer = videoPayload;
    videoFrame.size = size;
    videoFrame.ptsAndFlags = ptsAndFlags;
    return videoFrame;
  }

  /**
   * 读到新的 session meta（旋转/分辨率变化）：需要用新尺寸重建解码器。
   * 新 SPS/PPS（config 帧）随后会到达，在 receiveLoop 中检测并 reset。
   */
  private final AtomicBoolean pendingReset = new AtomicBoolean(false);
  private volatile int pendingWidth = 0;
  private volatile int pendingHeight = 0;
  // 当前解码器尺寸：只在尺寸真正变化时才重建解码器
  private volatile int currentWidth = 0;
  private volatile int currentHeight = 0;
  // decoder 上次报告的真实输出尺寸（避免 onOutputFormatChanged 反复触发）
  private volatile int lastOutputWidth = 0;
  private volatile int lastOutputHeight = 0;

  private void onNewSession(int width, int height) {
    if (width <= 0 || height <= 0) return;
    // 关键：相同尺寸的 session meta 必须忽略。
    // scrcpy server 在 resetVideo/编码重置后会重发一次相同尺寸的 session meta，
    // 若此时重建解码器，关键帧已被旧解码器消费，新解码器将从 P 帧开始解码 → 花屏/绿色蒙版。
    if (width == currentWidth && height == currentHeight) return;
    currentWidth = width;
    currentHeight = height;
    pendingWidth = width;
    pendingHeight = height;
    pendingReset.set(true);
    // 同步更新触摸坐标换算用的尺寸（ClientStream.writeToMain 读取），否则旋转后触控错位
    stream.updateVideoSize(width, height);
    AppData.uiHandler.post(() -> {
      ClientController cc = Client.getClientController(uuid);
      // 旋转只更新视频比例，不能用 setScrcpyVideoSize（它会把 maxSize 覆盖成视频原始尺寸，
      // 导致 textureView 按原始尺寸布局、超出全屏容器而被上下裁切）。
      if (cc != null && width > 0 && height > 0) cc.updateVideoAspect(width, height);
    });
  }

  public ScrcpyPlayer(ScrcpyStream stream, Surface videoSurface, boolean withAudio, String uuid, boolean turnScreenOff) throws Exception {
    this.stream = stream;
    this.withAudio = withAudio;
    this.uuid = uuid;
    this.turnScreenOff = turnScreenOff;
    this.currentVideoSurface = videoSurface;
    this.currentWidth = stream.videoWidth;
    this.currentHeight = stream.videoHeight;
    playThread = new HandlerThread("scrcpy_play", Process.THREAD_PRIORITY_URGENT_DISPLAY);
    playThread.start();
    playHandler = new Handler(playThread.getLooper());
    Thread ctl = null;
    try {
      // 读第一帧视频（config 帧）作为 csd
      ScrcpyProtocol.Frame firstVideo = readFrame(stream.videoStream);
      ByteBuffer csd0 = ByteBuffer.wrap(firstVideo.data, 0, firstVideo.size);
      videoDecoder = new ScrcpyVideoDecoder(stream.videoWidth, stream.videoHeight,
        ScrcpyProtocol.videoCodecName(stream.videoCodecId), csd0, null, videoSurface, playHandler,
        stream.videoDecodeMode, videoStats);
      ClientController frameController = Client.getClientController(uuid);
      if (frameController != null) frameController.setVideoStats(videoStats);
      videoDecoder.setOnFrameRendered(() -> {
        videoRenderedFrames.incrementAndGet();
        if (frameController != null) frameController.onVideoFrameRendered();
      });
      // 按会话实例隔离上报实际编码格式与软/硬解标记（多实例并发时不与全局 VideoStats 串扰）
      videoDecoder.setOnDecoderMetaListener((label, hw) -> {
        ClientController cc = Client.getClientController(uuid);
        if (cc != null) cc.setDecoderMeta(label, hw);
      });
      // decoder 真实输出尺寸可能与 session meta 不同（旋转时尤其明显），只用它校正
      // textureView 的显示比例，保证画面长边完整、不裁切。
      // 关键：绝不能用 decoder 输出尺寸去更新 stream.videoWidth/videoHeight。
      // server 端 PositionMapper 会校验客户端上报的 screenSize 是否等于它编码时的 videoSize
      // （session meta 尺寸），一旦不一致就丢弃所有触摸事件；而解码器输出尺寸因 crop/对齐
      // 常与编码尺寸不同，且可能在编码重置后二次变化（表现为"投屏一会后触摸失效，但按键正常"）。
      // 触摸坐标尺寸只由 server 的 session meta 通过 onNewSession() 驱动。
      videoDecoder.setOnOutputSizeChanged((w, h) -> {
        if (w <= 0 || h <= 0) return;
        if (w == lastOutputWidth && h == lastOutputHeight) return;
        lastOutputWidth = w;
        lastOutputHeight = h;
        AppData.uiHandler.post(() -> {
          ClientController cc = Client.getClientController(uuid);
          if (cc != null) cc.updateVideoAspect(w, h);
        });
      });

      ScrcpyAudioDecoder tmpAudio = null;
      if (withAudio && stream.audioStream != null) {
        // 音频回调用独立 HandlerThread，避免 WRITE_BLOCKING 阻塞视频渲染回调
        audioPlayThread = new HandlerThread("scrcpy_audio_play", Process.THREAD_PRIORITY_URGENT_AUDIO);
        audioPlayThread.start();
        audioPlayHandler = new Handler(audioPlayThread.getLooper());
        ByteBuffer audioCsd = null;
        if (stream.audioCodecId != ScrcpyProtocol.CODEC_RAW) {
          // 编码模式（AAC/OPUS）：第一帧是 config 帧，作为解码器 csd
          ScrcpyProtocol.Frame firstAudio = readFrame(stream.audioStream);
          audioCsd = ByteBuffer.wrap(firstAudio.data);
        }
        // raw 模式：没有 config 帧，第一帧直接是 PCM，交给 audioReceiveLoop 处理
        tmpAudio = new ScrcpyAudioDecoder(audioCsd, audioPlayHandler, stream.audioCodecId);
      }
      audioDecoder = tmpAudio;
      // 音画同步：视频解码器输出时读取扬声器当前播放的远端音频 PTS 做对齐（无音频时返回 MIN_VALUE 自动走即时渲染）
      videoDecoder.setAudioClock(new ScrcpyVideoDecoder.AudioClock() {
        @Override public long getAudioPtsUs() { return getCalibratedAudioPtsUs(); }
        @Override public long getRawAudioPtsUs() {
          return audioDecoder != null ? audioDecoder.getCurrentAudioPtsUs() : Long.MIN_VALUE;
        }
        @Override public void onOutputFrame(long videoPtsUs, long rawAudioPtsUs) {
          calibrateBiasFromOutput(videoPtsUs, rawAudioPtsUs);
        }
        @Override public void onPresentedFrame(long presentationDiffUs) {
          fineTuneBias(presentationDiffUs);
        }
      });
      top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "video transport="
        + (stream.videoStream instanceof SocketByteStream ? "directTcp" : "adbTunnel")
        + " audioCodecId=" + stream.audioCodecId + " withAudio=" + withAudio);

      // 视频：接收与解码合并为单线程（读取到帧后立即送入解码器，解码阻塞时自然形成网络背压）
      videoThread = startHighPriority(this::videoLoop, "scrcpy-video");
      if (withAudio && audioDecoder != null) {
        audioInThread = startHighPriority(this::audioReceiveLoop, "scrcpy-audio-in");
        audioDecodeThread = startHighPriority(this::audioDecodeLoop, "scrcpy-audio-decode");
      }
      ctl = startHighPriority(this::controlLoop, "scrcpy-control-out");
      bitrateLastTime = System.currentTimeMillis();
      // 码率统计放到已有 playHandler 上每秒执行，不再单占一条常驻线程
      playHandler.postDelayed(bitrateTask, 1000L);

      // 对齐 scrcpy 官方 --turn-screen-off：视频流就绪后发一次 SET_DISPLAY_POWER(false)，
      // server 关屏并注册 cleanUp，退出时自动恢复屏幕（需 cleanup=true）。
      if (turnScreenOff) sendControl(ScrcpyProtocol.setDisplayPower(false));
      // 注意：服务端初始推流本身就是以 config + IDR 关键帧开始的，启动时无需再发 resetVideo()。
      // 在部分老设备（如 Android 8 PowerVR 编码器）上启动瞬间重建编码器会导致重置后采集停帧；
      // resetVideo 仅在 Surface 丢失/重建等必要时调用（见 setSurface）。
    } catch (Exception e) {
      // 构造失败回滚：清理已建的 HandlerThread / MediaCodec / AudioTrack / 子线程与半消费流，杜绝孤儿线程与资源泄漏
      closed = true;
      playHandler.removeCallbacks(bitrateTask);
      playThread.quitSafely();
      if (audioPlayThread != null) audioPlayThread.quitSafely();
      if (videoThread != null) videoThread.interrupt();
      if (audioInThread != null) audioInThread.interrupt();
      if (audioDecodeThread != null) audioDecodeThread.interrupt();
      if (ctl != null) ctl.interrupt();
      if (videoDecoder != null) videoDecoder.release();
      if (audioDecoder != null) audioDecoder.release();
      try { stream.close(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      throw e;
    }
    controlThread = ctl;
  }

  // 输入端极端滞后追赶（音画同步开启时生效）：仅当视频帧在送入解码器前已比当前声音慢超过 300ms 时，
  // 丢弃旧 P 帧直到编码器自然产生的下一个 IDR（2 秒周期保证必达）。不发 resetVideo、不重启编码器、不停流，
  // 普通 25~300ms 偏差由解码输出端按音频时钟平滑丢帧/定时送显吸收，画面不冻结且零花屏。
  private static final long AV_INPUT_LAG_TRIGGER_US = 300_000L;

  /** 返回扣除会话固定时钟偏差后的音频时钟（供音视频对齐使用）。 */
  private long getCalibratedAudioPtsUs() {
    if (audioDecoder == null) return Long.MIN_VALUE;
    long rawAudio = audioDecoder.getCurrentAudioPtsUs();
    return rawAudio == Long.MIN_VALUE ? Long.MIN_VALUE : rawAudio - audioClockBiasUs;
  }

  /** 粗校准：用解码器实际输出的视频帧 PTS 对比扬声器当前播放 PTS，仅在本地无网络积压且样本足够集中时锁定。 */
  private void calibrateBiasFromOutput(long videoPtsUs, long rawAudioPtsUs) {
    if (biasCoarseDone || rawAudioPtsUs == Long.MIN_VALUE || videoPtsUs == Long.MIN_VALUE) return;
    long nowMs = System.currentTimeMillis();
    if (nowMs - playerStartMs < 400L) return; // 跳过起播 400ms 音频缓冲填充瞬态
    if (stream.videoStream != null && stream.videoStream.getSize() > 64 * 1024) return; // 本地积压时测到的是滞后而非时钟偏差
    long diff = rawAudioPtsUs - videoPtsUs;
    if (diff <= -2_000_000L || diff >= 2_000_000L) return;
    synchronized (audioBiasLock) {
      if (biasCoarseDone) return;
      biasCoarseRing[biasCoarseHead] = diff;
      biasCoarseHead = (biasCoarseHead + 1) % BIAS_WIN;
      if (biasCoarseCount < BIAS_WIN) biasCoarseCount++;
      if (biasCoarseCount < BIAS_WIN) return;
      long sum = 0L;
      for (int i = 0; i < BIAS_WIN; i++) sum += biasCoarseRing[i];
      long mean = sum / BIAS_WIN;
      long absDevSum = 0L;
      for (int i = 0; i < BIAS_WIN; i++) absDevSum += Math.abs(biasCoarseRing[i] - mean);
      long meanAbsDev = absDevSum / BIAS_WIN;
      if (meanAbsDev <= 8_000L) {
        audioClockBiasUs = mean;
        baseCalibratedBiasUs = mean;
        biasCoarseDone = true;
        lastBiasAdjustMs = nowMs;
        top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_perf", "AV clock bias calibrated from output: " + (mean / 1000.0) + "ms");
      } else if (nowMs - playerStartMs > 8000L) {
        // 8 秒仍噪声大：取中位数兜底并交给后续限幅微调，避免一直卡在粗校准
        long[] sorted = new long[BIAS_WIN];
        System.arraycopy(biasCoarseRing, 0, sorted, 0, BIAS_WIN);
        java.util.Arrays.sort(sorted);
        long median = (sorted[BIAS_WIN / 2 - 1] + sorted[BIAS_WIN / 2]) / 2L;
        audioClockBiasUs = median;
        baseCalibratedBiasUs = median;
        biasCoarseDone = true;
        lastBiasAdjustMs = nowMs;
        top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_perf", "AV clock bias fallback median: " + (median / 1000.0) + "ms");
      }
    }
  }

  /** 送显端慢速微调（PLL）：仅吸收稳定的残余偏差，限幅在粗校准值 ±60ms 内，防止把持续解码滞后「洗成」时钟偏差。 */
  private void fineTuneBias(long presentationDiffUs) {
    if (!biasCoarseDone) return;
    synchronized (audioBiasLock) {
      if (!biasCoarseDone) return;
      biasFineRing[biasFineHead] = presentationDiffUs;
      biasFineHead = (biasFineHead + 1) % BIAS_WIN;
      if (biasFineCount < BIAS_WIN) biasFineCount++;
      if (biasFineCount < BIAS_WIN) return;
      long nowMs = System.currentTimeMillis();
      if (nowMs - lastBiasAdjustMs < 350L) {
        biasFineCount = 0;
        biasFineHead = 0;
        return;
      }
      long sum = 0L;
      for (int i = 0; i < BIAS_WIN; i++) sum += biasFineRing[i];
      double mean = (double) sum / BIAS_WIN;
      double var = 0;
      for (int i = 0; i < BIAS_WIN; i++) { double d = biasFineRing[i] - mean; var += d * d; }
      double std = Math.sqrt(var / BIAS_WIN);
      biasFineCount = 0;
      biasFineHead = 0;
      if (std > 6_000.0 || Math.abs(mean) < 6_000.0 || Math.abs(mean) > 60_000.0) return;
      // diff = videoPts - (rawAudio - bias)：diff 为正说明校准音频偏慢（bias 偏大），需减小 bias
      long deltaBias = Math.max(-3_000L, Math.min(3_000L, -(long) (mean * 0.25)));
      long newBias = audioClockBiasUs + deltaBias;
      newBias = Math.max(baseCalibratedBiasUs - 60_000L, Math.min(baseCalibratedBiasUs + 60_000L, newBias));
      audioClockBiasUs = newBias;
      lastBiasAdjustMs = nowMs;
    }
  }

  private void videoLoop() {
    boolean waitingConfig = false;
    boolean avCatchUpDropping = false;
    long avCatchUpStartMs = 0L;
    long avCatchUpLastReqMs = 0L;
    int avCatchUpResetCount = 0;
    int avLagStreak = 0;
    long lastAvCatchUpMs = 0L;
    long lastKeyRetryMs = System.currentTimeMillis();
    try {
      while (!closed && !Thread.interrupted()) {
        ScrcpyProtocol.Frame f = readVideoBlock(stream.videoStream);
        if (f == null) {
          // session meta：等待随后的 config 帧来重建解码器
          waitingConfig = true;
          continue;
        }
        if (f.isConfig()) {
          if (waitingConfig && pendingReset.get()) {
            // 新 config 帧：用新尺寸 + 新 csd 重建解码器；失败则抛错走断流自动重连而非黑屏空转
            if (!videoDecoder.reset(pendingWidth, pendingHeight, f.dataBuffer, null)) {
              throw new java.io.IOException("video decoder reset failed on session meta");
            }
            pendingReset.set(false);
            waitingConfig = false;
          }
          continue;
        }
        // 统计网络接收字节数（含 12 字节帧头），用于计算实际传输速率
        videoBytes.addAndGet(f.size + 12L);
        videoInputFrames.incrementAndGet();
        latestVideoPtsUs = f.pts();

        // 1) 已处于跳关键帧追赶状态：只有读到自然 IDR 关键帧才恢复解码；超时未等到 IDR 则主动 resetVideo 索要关键帧
        if (avCatchUpDropping) {
          long nowMs = System.currentTimeMillis();
          if (f.isKeyFrame()) {
            avCatchUpDropping = false;
            top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_perf", "AV catch-up resume at keyframe");
          } else {
            // resetVideo 最多补发 2 次、总丢弃时长硬上限 1.5 秒；绝不无限丢帧或反复重置服务端编码器导致采集停摆
            if (avCatchUpResetCount < 2 && nowMs - avCatchUpLastReqMs > 800L) {
              avCatchUpLastReqMs = nowMs;
              avCatchUpResetCount++;
              sendControl(ScrcpyProtocol.resetVideo());
            }
            if (nowMs - avCatchUpStartMs > 1500L) {
              avCatchUpDropping = false;
              lastAvCatchUpMs = nowMs;
              top.saymzx.easycontrol.app.helper.AppLog.w("Easycontrol_perf", "AV catch-up reached 1.5s cap, resume normal decoding");
            } else {
              videoStats.addDroppedFrame();
              continue;
            }
          }
        } else if (AppData.setting != null && AppData.setting.getAvSyncEnabled() && audioDecoder != null && !f.isKeyFrame()) {
          // 输入端追赶用扣除时钟偏差后的音频时钟；且只有本机确有积压（socket 缓冲或解码流水线满）才触发，
          // 纯网络带宽不足/抖动导致帧间隔稀疏时不 resetVideo，避免在弱网下制造 IDR 关键帧风暴
          long audioPtsUs = getCalibratedAudioPtsUs();
          long nowMs = System.currentTimeMillis();
          int localVideoBacklog = stream.videoStream != null ? stream.videoStream.getSize() : 0;
          boolean localBacklog = localVideoBacklog > 64 * 1024 || videoDecoder.isPipelineFull();
          if (localBacklog && audioPtsUs != Long.MIN_VALUE && (audioPtsUs - f.pts()) > AV_INPUT_LAG_TRIGGER_US
              && nowMs - playerStartMs > 1500L && nowMs - lastAvCatchUpMs > 5000L) {
            avLagStreak++;
            if (avLagStreak >= 5) {
              avLagStreak = 0;
              avCatchUpDropping = true;
              avCatchUpStartMs = nowMs;
              avCatchUpLastReqMs = nowMs;
              avCatchUpResetCount = 1;
              lastAvCatchUpMs = nowMs;
              videoStats.addDroppedFrame();
              sendControl(ScrcpyProtocol.resetVideo());
              continue;
            }
          } else {
            avLagStreak = 0;
          }
        }

        // 解码器刚重建或已请求 resetVideo：未等到 IDR 关键帧前丢弃 P 帧，防止断参考链输入卡死硬解器
        boolean waitingKf = videoDecoder.isWaitingForKeyFrame();
        if (waitingKf && !f.isKeyFrame()) {
          videoStats.addDroppedFrame();
          // 静态屏幕下编码器无新帧不会主动产 IDR：等待关键帧超 1.2s 仍未恢复则节流补发 resetVideo 索要关键帧
          long nowMs = System.currentTimeMillis();
          if (nowMs - lastKeyRetryMs > 1200L) {
            lastKeyRetryMs = nowMs;
            sendControl(ScrcpyProtocol.resetVideo());
          }
          continue;
        }

        // 读取后立即解码（decode 有 250ms 输入槽等待上限，绝不无限阻塞本读流线程）；
        // 关键帧只有真正送入解码器后才清除等待标记，避免输入未就绪就提前放行后续无参考链的 P 帧
        boolean queued = videoDecoder.decode(f.dataBuffer, f.pts());
        if (queued && waitingKf) {
          videoDecoder.clearWaitingForKeyFrame();
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_stream", "stall recovery: keyframe queued, decoding resumed");
        }
        if (videoDecoder.consumeStallResetFlag()) {
          lastKeyRetryMs = System.currentTimeMillis();
          sendControl(ScrcpyProtocol.resetVideo());
        }
      }
    } catch (Exception e) {
      if (!closed) {
        PublicTools.logToast("scrcpy", "video: " + e.getMessage(), false);
        // 起播初期目标编码器异常断流：查询服务端编码器错误，命中则弹明确提示并静默关闭（压制通用「连接断开」与自动重连）
        if (videoInputFrames.get() < 10L) {
          String codecErr = top.saymzx.easycontrol.app.client.tools.StreamCodecErrorHelper
            .findTargetCodecError(stream.getAdb(), stream.serverLaunchStamp);
          if (codecErr != null) {
            top.saymzx.easycontrol.app.client.tools.StreamCodecErrorHelper
              .showCodecUnsupportedDialog(null, stream.effectiveVideoCodec);
            top.saymzx.easycontrol.app.client.Client.markCodecFailureAndClose(uuid);
          }
        }
        // 直连 TCP 模式下没有 Adb.handleIn 统一收尾，流断开时主动关闭整个 ScrcpyStream，
        // 让 ClientStream.isConnectionLost 触发自动重连，避免画面停住/黑屏不恢复
        stream.close();
      }
    }
  }

  private AudioSlot acquireAudioSlot() {
    AudioSlot s = audioSlots.poll();
    return s != null ? s : new AudioSlot();
  }

  private void recycleAudioFrame(ScrcpyProtocol.Frame f) {
    if (f != null && f.tag instanceof AudioSlot) audioSlots.offer((AudioSlot) f.tag);
  }

  // 读一帧音频到复用槽位：头部/负载缓冲与 Frame 对象全程复用，消除每帧分配
  private void readFrameInto(ByteStream bs, AudioSlot slot) throws Exception {
    bs.readInto(slot.meta, 0, 12);
    slot.metaBuf.clear();
    long ptsAndFlags = ScrcpyProtocol.readFrameMeta(slot.metaBuf);
    int size = ScrcpyProtocol.getPacketSize(slot.metaBuf);
    if (size < 0 || size > (16 << 20)) throw new java.io.IOException("invalid audio packet size: " + size);
    if (size > slot.data.length) {
      slot.data = new byte[Math.max(size, Math.min(16 << 20, slot.data.length * 2))];
      slot.dataBuf = ByteBuffer.wrap(slot.data);
    }
    bs.readInto(slot.data, 0, size);
    slot.dataBuf.clear();
    slot.dataBuf.limit(size);
    ScrcpyProtocol.Frame f = slot.frame;
    f.ptsAndFlags = ptsAndFlags;
    f.data = slot.data;
    f.dataBuffer = slot.dataBuf;
    f.size = size;
  }

  private void audioReceiveLoop() {
    boolean raw = audioDecoder != null && audioDecoder.isRaw();
    try {
      while (!closed && !Thread.interrupted()) {
        AudioSlot slot = acquireAudioSlot();
        ScrcpyProtocol.Frame f;
        try {
          readFrameInto(stream.audioStream, slot);
          f = slot.frame;
        } catch (Exception e) {
          recycleAudioFrame(slot.frame);
          throw e;
        }
        if (f.isConfig()) { recycleAudioFrame(f); continue; }
        if (raw) {
          // raw PCM 低延迟：队列满时丢弃最老的帧，只保留最新的，避免延迟累积。
          // 接收线程全速排空上游无界缓冲，音频延迟被钳制在容量对应的时长内。
          if (!rawAudioQueue.offer(f)) {
            recycleAudioFrame(rawAudioQueue.poll()); // 丢最老
            rawAudioQueue.offer(f);                  // 放最新
          }
          continue;
        }
        // 编码模式：仅在上游积压明显超过阈值时丢弃旧包追最新（开启音画同步时阈值放宽到约 8 包，减少频繁丢音频造成的跳变）
        int packetBytes = 12 + f.size;
        int minDropBacklog = packetBytes * (AppData.setting != null && AppData.setting.getAvSyncEnabled() ? 8 : 4);
        int backlog = stream.audioStream.getSize();
        while (backlog > minDropBacklog && !closed && !Thread.interrupted()) {
          AudioSlot nextSlot = acquireAudioSlot();
          try {
            readFrameInto(stream.audioStream, nextSlot);
          } catch (Exception e) {
            recycleAudioFrame(nextSlot.frame);
            throw e;
          }
          if (nextSlot.frame.isConfig()) {
            recycleAudioFrame(nextSlot.frame);
            backlog = stream.audioStream.getSize();
            continue;
          }
          recycleAudioFrame(f);
          f = nextSlot.frame;
          backlog = stream.audioStream.getSize();
        }
        synchronized (audioLock) {
          if (latestAudioFrame != null) recycleAudioFrame(latestAudioFrame);
          latestAudioFrame = f;
          audioLock.notifyAll();
        }
      }
    } catch (Exception e) {
      if (!closed) {
        PublicTools.logToast("scrcpy", "audio: " + e.getMessage(), false);
        stream.close();
      }
    }
  }

  private void audioDecodeLoop() {
    boolean raw = audioDecoder != null && audioDecoder.isRaw();
    try {
      while (!closed && !Thread.interrupted()) {
        ScrcpyProtocol.Frame f;
        if (raw) {
          f = rawAudioQueue.poll(100, TimeUnit.MILLISECONDS);
          if (f == null) continue;
        } else {
          synchronized (audioLock) {
            while (latestAudioFrame == null && !closed) audioLock.wait();
            if (closed) break;
            f = latestAudioFrame;
            latestAudioFrame = null;
          }
        }
        try {
          ByteBuffer payload = f.dataBuffer != null ? f.dataBuffer : ByteBuffer.wrap(f.data);
          audioDecoder.decode(payload, f.pts());
        } finally {
          recycleAudioFrame(f);
        }
      }
    } catch (InterruptedException ignored) {
      Thread.currentThread().interrupt();
    } catch (Exception e) {
      // 音频解码器失效（如 onError / 输入槽丢失）：关流触发自动重连，绝不留在黑屏/无声假活状态
      if (!closed) {
        PublicTools.logToast("scrcpy", "audio decode: " + e.getMessage(), false);
        stream.close();
      }
    }
  }

  // SurfaceView 的 Surface 变化：切换解码器输出 Surface 并请求关键帧刷新画面
  public void setSurface(Surface newSurface) {
    if (closed || newSurface == null || !newSurface.isValid()) return;
    if (!surfaceLost && currentVideoSurface == newSurface) return;
    boolean wasLost = surfaceLost;
    currentVideoSurface = newSurface;
    surfaceLost = false;
    if (videoDecoder != null) {
      boolean recreated = videoDecoder.setSurface(newSurface);
      // setOutputSurface 原地切换成功且 Surface 未丢失时，解码器参考链完整无需重置编码器；
      // 仅当解码器重建或 Surface 曾销毁时才请求关键帧，避免普通布局变化触发无谓的重编码卡顿。
      if (recreated || wasLost) {
        videoDecoder.markWaitingForKeyFrame();
        sendControl(ScrcpyProtocol.resetVideo());
      }
    } else {
      videoDecoder.markWaitingForKeyFrame();
      sendControl(ScrcpyProtocol.resetVideo());
    }
  }

  public void onSurfaceDestroyed() {
    surfaceLost = true;
    if (videoDecoder != null) videoDecoder.onSurfaceDestroyed();
  }


  // 创建并启动高优先级线程：串流线程对延迟敏感，系统繁忙时优先调度
  private static Thread startHighPriority(Runnable r, String name) {
    boolean audio = name != null && name.contains("audio");
    Thread t = new Thread(() -> {
      try {
        Process.setThreadPriority(audio ? Process.THREAD_PRIORITY_URGENT_AUDIO : Process.THREAD_PRIORITY_URGENT_DISPLAY);
      } catch (Throwable ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      r.run();
    }, name);
    t.setPriority(Thread.MAX_PRIORITY);
    t.start();
    return t;
  }

  // 读首帧（音频 config 帧等一次性场景）使用
  private ScrcpyProtocol.Frame readFrame(ByteStream bs) throws Exception {
    byte[] metaBytes = bs.readByteArray(12).array();
    ByteBuffer meta = ByteBuffer.wrap(metaBytes);
    long ptsAndFlags = ScrcpyProtocol.readFrameMeta(meta);
    int size = ScrcpyProtocol.getPacketSize(meta);
    byte[] data = bs.readByteArray(size).array();
    ScrcpyProtocol.Frame f = new ScrcpyProtocol.Frame();
    f.ptsAndFlags = ptsAndFlags;
    f.data = data;
    f.dataBuffer = ByteBuffer.wrap(data);
    f.size = data.length;
    return f;
  }

  private final java.util.concurrent.LinkedBlockingQueue<ByteBuffer> controlQueue = new java.util.concurrent.LinkedBlockingQueue<>();

  public void sendControl(ByteBuffer data) {
    if (!closed) controlQueue.offer(data);
  }

  private void controlLoop() {
    try {
      while (!closed && !Thread.interrupted()) {
        ByteBuffer data = controlQueue.take();
        stream.writeControl(data);
      }
    } catch (Exception ignored) {
      if (!closed) stream.close();
    }
  }

  // 每秒计算一次实际传输速率（Mbps）并回调给 UI 显示（在 playHandler 上调度，无独立线程）
  private final Runnable bitrateTask = new Runnable() {
    @Override public void run() {
      if (closed) return;
      try {
        long now = System.currentTimeMillis();
        long bytes = videoBytes.getAndSet(0);
        long elapsed = now - bitrateLastTime;
        bitrateLastTime = now;
        if (elapsed <= 0) { playHandler.postDelayed(this, 1000L); return; }
        lastMbps = bytes * 8.0 / elapsed / 1000.0;
        long inFrames = videoInputFrames.getAndSet(0);
        long outFrames = videoRenderedFrames.getAndSet(0);
        double inFps = inFrames * 1000.0 / elapsed;
        double outFps = outFrames * 1000.0 / elapsed;
        long avDiffUs = videoStats.getLastAvDiffUs();
        double avDiffMs = avDiffUs == Long.MIN_VALUE ? Double.NaN : avDiffUs / 1000.0;
        if (top.saymzx.easycontrol.app.BuildConfig.ENABLE_DEBUG_FEATURE) {
          top.saymzx.easycontrol.app.helper.AppLog.i("Easycontrol_perf", String.format(java.util.Locale.ROOT,
            "inFps=%.1f outFps=%.1f mbps=%.2f decodeMs=%d q=%d decQ=%s dropped=%d avDiff=%.1fms",
            inFps, outFps, lastMbps, videoStats.getDecodeLatencyMs(), stream.videoStream != null ? stream.videoStream.getSize() : -1,
            videoStats.takeQueueLatencyStats(), videoStats.getDroppedFrames(), avDiffMs));
        }
        final double mbps = lastMbps;
        AppData.uiHandler.post(() -> {
          if (closed) return;
          ClientController cc = Client.getClientController(uuid);
          if (cc != null) cc.setBitrate(mbps);
        });
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
      if (!closed) playHandler.postDelayed(this, 1000L);
    }
  };

  public void close() {
    if (closed) return;
    closed = true;
    if (playThread != null) {
      playHandler.removeCallbacks(bitrateTask);
      playThread.quitSafely();
    }
    if (audioPlayThread != null) audioPlayThread.quitSafely();
    // 中断并唤醒所有阻塞在队列/poll/sleep 上的工作线程；随后释放解码器与流解除 socket 阻塞读
    if (videoThread != null) videoThread.interrupt();
    if (audioInThread != null) audioInThread.interrupt();
    if (audioDecodeThread != null) audioDecodeThread.interrupt();
    if (controlThread != null) controlThread.interrupt();
    ScrcpyProtocol.Frame leftover;
    while ((leftover = rawAudioQueue.poll()) != null) recycleAudioFrame(leftover);
    synchronized (audioLock) {
      if (latestAudioFrame != null) { recycleAudioFrame(latestAudioFrame); latestAudioFrame = null; }
      audioLock.notifyAll();
    }
    if (audioDecoder != null) audioDecoder.release();
    // 先关流唤醒 videoLoop 的阻塞读（避免边读边释放解码器），再释放视频解码器
    stream.close();
    if (videoDecoder != null) videoDecoder.release();
    // 断开时的亮屏/锁屏由 Client.close() 用独立 ADB 连接统一处理（见“断开时操作”配置），
    // 不在这里通过即将关闭的 control 通道发送，避免时序问题。
  }
}
