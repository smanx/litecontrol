package top.saymzx.easycontrol.app.scrcpy;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;

import androidx.annotation.NonNull;

import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * scrcpy 音频播放：
 * - raw 模式（audio_codec=raw）：收到的就是 48kHz/立体声/S16LE 裸 PCM，直接写 AudioTrack，
 *   绕过 AAC 编解码算法延迟（AAC-LC 通常 1024~2048 samples，约 21~43ms）。
 * - 编码模式（AAC/OPUS）：MediaCodec 解码后写 AudioTrack。
 *
 * 兼容性：部分厂商定制的 Android 5 ROM（如华为 EMUI 3.1）缺少 AudioTrack$Builder 等
 * API 21 引入的类/重载，因此 AudioTrack 的构建与写入都做了多级降级。
 */
public class ScrcpyAudioDecoder {
  private static final int SAMPLE_RATE = 48000;
  private static final int CHANNELS = 2;
  private final boolean raw;
  private MediaCodec decodec;
  private final AudioTrack audioTrack;
  private volatile boolean codecFailed = false;
  private byte[] pcmCopyBuf = new byte[32 * 1024]; // 编码回调单线程复用，避免每个输出包 new byte[]
  private final LinkedBlockingQueue<Integer> inputQueue = new LinkedBlockingQueue<>();
  // 音频主时钟：以最近写入的 PCM 块末尾远端 PTS 为锚点，按 AudioTrack 已播放采样帧数回推扬声器当前播放时刻。
  // 每块用自身真实 pts 重算锚点，因此中途丢弃旧 PCM 包不会造成时间轴累积漂移。
  private final Object clockLock = new Object();
  private long lastEndPtsUs = Long.MIN_VALUE;
  private long lastEndPlayFrame = 0;
  private long totalFramesWritten = 0;
  private long playbackHeadLast = 0;
  private long playbackHeadPlayedBase = 0;
  private boolean playbackHeadInit = false;

  private final MediaCodec.Callback callback = new MediaCodec.Callback() {
    @Override
    public void onInputBufferAvailable(@NonNull MediaCodec codec, int inIndex) {
      inputQueue.offer(inIndex);
    }

    @Override
    public void onOutputBufferAvailable(@NonNull MediaCodec codec, int outIndex, @NonNull MediaCodec.BufferInfo info) {
      try {
        ByteBuffer buffer = codec.getOutputBuffer(outIndex);
        if (buffer != null && info.size > 0) writeAudio(buffer, info.size, info.presentationTimeUs);
        codec.releaseOutputBuffer(outIndex, false);
      } catch (IllegalStateException ignored) {
      }
    }

    @Override
    public void onError(@NonNull MediaCodec codec, @NonNull MediaCodec.CodecException e) {
      codecFailed = true;
      top.saymzx.easycontrol.app.helper.AppLog.ignored(e);
    }

    @Override
    public void onOutputFormatChanged(@NonNull MediaCodec codec, @NonNull MediaFormat format) { }
  };

  /**
   * @param csd0        编码模式下的解码器配置（AAC/OPUS 的 config 帧）；raw 模式传 null
   * @param codecId     ScrcpyProtocol.CODEC_RAW / CODEC_AAC / CODEC_OPUS
   * @param playHandler 编码模式下 MediaCodec 回调所在线程
   */
  public ScrcpyAudioDecoder(ByteBuffer csd0, Handler playHandler, int codecId) throws Exception {
    this.raw = (codecId == ScrcpyProtocol.CODEC_RAW);

    // 构建 AudioTrack（两种模式共用），带多级降级兼容旧 ROM
    int minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
    // 低延迟缓冲：取 minBuf 与 10ms 的较大者。raw 每包 4096 字节（≈21.3ms），minBuf 通常已足够避免 underrun。
    int bufSize = Math.max(minBuf, 48000 * 2 * 2 * 10 / 1000);
    audioTrack = createAudioTrack(bufSize);
    // API 24+ 尝试把实际缓冲压到约 20ms，减少 AudioTrack 内部积压帧（部分机型 minBuf 会给出 40ms+）
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      try {
        int curFrames = audioTrack.getBufferSizeInFrames();
        int targetFrames = 48000 * 20 / 1000; // 20ms
        if (curFrames > targetFrames) audioTrack.setBufferSizeInFrames(targetFrames);
      } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    audioTrack.play();

    if (raw) {
      decodec = null;
      return;
    }

    MediaCodec codec = null;
    try {
      String mime = (codecId == ScrcpyProtocol.CODEC_OPUS)
        ? MediaFormat.MIMETYPE_AUDIO_OPUS : MediaFormat.MIMETYPE_AUDIO_AAC;
      codec = MediaCodec.createDecoderByType(mime);
      MediaFormat format = MediaFormat.createAudioFormat(mime, SAMPLE_RATE, CHANNELS);
      if (csd0 != null) format.setByteBuffer("csd-0", csd0);
      if (codecId == ScrcpyProtocol.CODEC_OPUS) {
        ByteBuffer zero = ByteBuffer.wrap(new byte[]{0, 0, 0, 0, 0, 0, 0, 0});
        format.setByteBuffer("csd-1", zero);
        format.setByteBuffer("csd-2", zero);
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && playHandler != null)
        codec.setCallback(callback, playHandler);
      else codec.setCallback(callback);
      codec.configure(format, null, null, 0);
      decodec = codec;
      codec.start();
    } catch (Exception e) {
      // 构造中途失败必须完整回收已 play 的 AudioTrack 和半配置 codec，防止泄漏音频硬件与后台线程
      try { audioTrack.stop(); audioTrack.release(); } catch (Exception ignored) { }
      try { if (codec != null) { codec.stop(); codec.release(); } } catch (Exception ignored) { }
      decodec = null;
      throw e;
    }
  }

  /**
   * 构建 AudioTrack，按兼容性从高到低三级降级：
   * 1) Builder + 低延迟模式（API 21/26+，新设备）——延迟最低
   * 2) AudioAttributes 六参数构造（API 21）
   * 3) 最老构造函数（API 1，所有设备可用，含缺失 Builder 的旧 ROM）
   */
  private static AudioTrack createAudioTrack(int bufSize) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      // 1) API 23+ Builder 路径（低延迟模式需 API 26+）
      try {
        AudioAttributes attr = new AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_GAME)
          .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
        AudioFormat af = new AudioFormat.Builder()
          .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
          .setSampleRate(SAMPLE_RATE)
          .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build();
        AudioTrack.Builder b = new AudioTrack.Builder()
          .setAudioAttributes(attr).setAudioFormat(af)
          .setTransferMode(AudioTrack.MODE_STREAM)
          .setBufferSizeInBytes(bufSize);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
          b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
        return b.build();
      } catch (LinkageError | RuntimeException ignored) {
        // 旧 ROM 缺 AudioTrack$Builder / AudioAttributes$Builder / AudioFormat$Builder
      }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
      // 2) API 21 六参数构造（不依赖 Builder）
      try {
        AudioAttributes attr = new AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_GAME)
          .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
        AudioFormat af = new AudioFormat.Builder()
          .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
          .setSampleRate(SAMPLE_RATE)
          .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build();
        return new AudioTrack(attr, af, bufSize, AudioTrack.MODE_STREAM, 0);
      } catch (LinkageError | RuntimeException ignored) {
        // AudioAttributes/AudioFormat Builder 也缺
      }
    }
    // 3) 兜底：API 1 老构造函数，绝对可用
    return new AudioTrack(
      android.media.AudioManager.STREAM_MUSIC,
      SAMPLE_RATE,
      AudioFormat.CHANNEL_OUT_STEREO,
      AudioFormat.ENCODING_PCM_16BIT,
      bufSize,
      AudioTrack.MODE_STREAM);
  }

  /**
   * 写 PCM。只用 API 3 的 write(byte[],int,int)，不依赖 API 21 的 WRITE_BLOCKING 重载
   * （缺失 Builder 的旧 ROM 往往也没有该重载）。MODE_STREAM 下该写入天然阻塞形成背压。
   */
  private void writeAudio(ByteBuffer buffer, int size, long ptsUs) {
    if (size <= 0) return;
    int writtenTotal = 0;
    try {
      // 大包拆成小块分次写，缩短单次 write 的阻塞时长，让音频接收线程能更快排空上游、
      // 配合 2 包小队列把延迟钳在低位。每块约 5ms（48000*2*2*5/1000=960 字节）。
      final int chunk = 960;
      if (buffer.hasArray()) {
        byte[] arr = buffer.array();
        int off = buffer.arrayOffset() + buffer.position();
        int remaining = size;
        while (remaining > 0) {
          int n = Math.min(chunk, remaining);
          int written = audioTrack.write(arr, off, n);
          if (written <= 0) break;
          writtenTotal += written;
          off += written;
          remaining -= written;
        }
      } else {
        if (pcmCopyBuf.length < size) pcmCopyBuf = new byte[Math.max(size, pcmCopyBuf.length * 2)];
        byte[] tmp = pcmCopyBuf;
        buffer.duplicate().get(tmp, 0, size);
        int off = 0;
        while (off < size) {
          int n = Math.min(chunk, size - off);
          int written = audioTrack.write(tmp, off, n);
          if (written <= 0) break;
          writtenTotal += written;
          off += written;
        }
      }
    } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    if (writtenTotal > 0) {
      long frames = writtenTotal / 4; // 48kHz 立体声 16bit = 4 字节/帧
      long endPts = ptsUs + (frames * 1_000_000L) / SAMPLE_RATE;
      synchronized (clockLock) {
        totalFramesWritten += frames;
        lastEndPtsUs = endPts;
        lastEndPlayFrame = totalFramesWritten;
      }
    }
  }

  /**
   * 估算此刻扬声器正在播放的远端音频时间戳（us）；音频尚未开始播放或不可用时返回 Long.MIN_VALUE。
   * 供视频解码输出回调做音画同步对齐使用（非阻塞，仅做算术运算）。
   */
  public long getCurrentAudioPtsUs() {
    synchronized (clockLock) {
      if (lastEndPtsUs == Long.MIN_VALUE) return Long.MIN_VALUE;
      long raw;
      try {
        raw = audioTrack.getPlaybackHeadPosition() & 0xFFFFFFFFL;
      } catch (Exception e) {
        return lastEndPtsUs;
      }
      if (!playbackHeadInit) {
        playbackHeadInit = true;
        playbackHeadLast = raw;
      } else {
        long delta = (raw - playbackHeadLast) & 0xFFFFFFFFL;
        // 正常 100ms 查询间隔下 delta 仅几千帧；异常跳变（如音轨内部重置）不当作真实播放进度
        if (delta < SAMPLE_RATE * 5L) playbackHeadPlayedBase += delta;
        playbackHeadLast = raw;
      }
      long unplayedFrames = lastEndPlayFrame - playbackHeadPlayedBase;
      long pts = lastEndPtsUs - (unplayedFrames * 1_000_000L) / SAMPLE_RATE;
      // 音频欠载（缓冲播空）时最多向前外推 20ms，避免音轨停止推进或异常推进把视频时钟无限往前拉
      if (pts > lastEndPtsUs + 20_000L) pts = lastEndPtsUs + 20_000L;
      return pts;
    }
  }

  public boolean isRaw() {
    return raw;
  }

  // 返回值：true 已投喂/写入；false 本周期无输入槽或正在关闭（不阻塞网络读取线程）。
  // 解码器致命异常（onError / 槽位失效 / queue 异常）抛出 IOException 让上层关流重连，绝不静默卡死。
  public boolean decode(ByteBuffer data, long ptsUs) throws Exception {
    if (raw) {
      writeAudio(data, data.remaining(), ptsUs);
      return true;
    }
    if (codecFailed) throw new java.io.IOException("audio MediaCodec reported error");
    MediaCodec codec = decodec;
    if (codec == null) throw new java.io.IOException("audio MediaCodec released");
    Integer polled = inputQueue.poll(250, java.util.concurrent.TimeUnit.MILLISECONDS);
    if (polled == null) return false;
    int inIndex = polled;
    try {
      ByteBuffer in = codec.getInputBuffer(inIndex);
      if (in == null) {
        codecFailed = true;
        throw new java.io.IOException("audio input buffer is null (slot lost)");
      }
      int size = data.remaining();
      in.clear();
      in.put(data);
      codec.queueInputBuffer(inIndex, 0, size, ptsUs, 0);
      return true;
    } catch (java.io.IOException e) {
      throw e;
    } catch (Exception e) {
      codecFailed = true;
      throw new java.io.IOException("audio queueInputBuffer failed: " + e.getMessage(), e);
    }
  }

  public void release() {
    if (decodec != null) {
      try { decodec.stop(); decodec.release(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
    }
    try { audioTrack.stop(); audioTrack.release(); } catch (Exception ignored) { top.saymzx.easycontrol.app.helper.AppLog.ignored(ignored); }
  }
}
