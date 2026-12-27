package top.saymzx.easycontrol.app.client.decode;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;

import java.util.ArrayList;
import java.util.Objects;

import top.saymzx.easycontrol.app.entity.Device;

public class DecodecTools {
  // 硬解与软解候选（按编码格式 H.264 / H.265 / AV1 分别缓存）
  private static ArrayList<String> avcHwList = null, avcSwList = null;
  private static ArrayList<String> hevcHwList = null, hevcSwList = null;
  private static ArrayList<String> av1HwList = null, av1SwList = null;
  private static ArrayList<String> opusDecodecList = null;
  private static Boolean isSupportOpus = null;

  public static String mimeForCodec(String codec) {
    if ("h265".equals(codec)) return MediaFormat.MIMETYPE_VIDEO_HEVC;
    if ("av1".equals(codec)) return "video/av01"; // MediaFormat.MIMETYPE_VIDEO_AV1（API 29 引入，字面量兼容低版本）
    return MediaFormat.MIMETYPE_VIDEO_AVC;
  }

  public static boolean isSoftwareCodecName(String name) {
    if (name == null || name.isEmpty()) return false;
    return name.startsWith("OMX.google") || name.startsWith("c2.android") || name.startsWith("OMX.ffmpeg");
  }

  private static boolean isSecureCodecName(String name) {
    return name != null && name.contains(".secure");
  }

  private static ArrayList<String> rawHwList(String codec) {
    if ("h265".equals(codec)) return hevcHwList;
    if ("av1".equals(codec)) return av1HwList;
    return avcHwList;
  }

  private static ArrayList<String> rawSwList(String codec) {
    if ("h265".equals(codec)) return hevcSwList;
    if ("av1".equals(codec)) return av1SwList;
    return avcSwList;
  }

  // 初始化全部编解码器列表
  private static void getDecodecList() {
    MediaCodecList mediaCodecList = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
    avcHwList = new ArrayList<>(); avcSwList = new ArrayList<>();
    hevcHwList = new ArrayList<>(); hevcSwList = new ArrayList<>();
    av1HwList = new ArrayList<>(); av1SwList = new ArrayList<>();
    opusDecodecList = new ArrayList<>();
    String[] videoMimes = {MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC, mimeForCodec("av1")};
    for (MediaCodecInfo info : mediaCodecList.getCodecInfos()) {
      if (info.isEncoder()) continue;
      String name = info.getName();
      if (isSecureCodecName(name)) continue;
      boolean sw = isSoftwareCodecName(name);
      for (String type : info.getSupportedTypes()) {
        if (Objects.equals(type, MediaFormat.MIMETYPE_AUDIO_OPUS)) {
          addUnique(opusDecodecList, name);
        } else if (Objects.equals(type, videoMimes[0])) {
          addUnique(sw ? avcSwList : avcHwList, name);
        } else if (Objects.equals(type, videoMimes[1])) {
          addUnique(sw ? hevcSwList : hevcHwList, name);
        } else if (Objects.equals(type, videoMimes[2])) {
          addUnique(sw ? av1SwList : av1HwList, name);
        }
      }
    }
  }

  private static void addUnique(ArrayList<String> list, String value) {
    if (!list.contains(value)) list.add(value);
  }

  public static boolean isSupportOpus() {
    if (isSupportOpus != null) return isSupportOpus;
    if (opusDecodecList == null) getDecodecList();
    isSupportOpus = !opusDecodecList.isEmpty();
    return isSupportOpus;
  }

  public static boolean isSupportH265() {
    return isSupportH265(Device.DECODE_HW_FIRST);
  }

  public static boolean isSupportH265(int decodeMode) {
    return isSupportCodec("h265", decodeMode);
  }

  // 判断指定解码模式下本机是否有该编码格式的可用解码候选（h264/h265/av1）
  public static boolean isSupportCodec(String codec, int decodeMode) {
    if (avcHwList == null || avcSwList == null) getDecodecList();
    boolean hasHw = !getHwCandidates(codec).isEmpty();
    boolean hasSw = !getSwCandidates(codec).isEmpty();
    if (decodeMode == Device.DECODE_HW_ONLY) return hasHw;
    if (decodeMode == Device.DECODE_SW_ONLY) return hasSw;
    return hasHw || hasSw;
  }

  public static boolean isSupportCodec(String codec) {
    return isSupportCodec(codec, Device.DECODE_HW_FIRST);
  }

  private static ArrayList<String> getHwCandidates(String codec) {
    if (avcHwList == null || avcSwList == null) getDecodecList();
    ArrayList<String> src = rawHwList(codec);
    boolean isX86 = Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0
      && Build.SUPPORTED_ABIS[0].startsWith("x86");
    ArrayList<String> lowLat = new ArrayList<>();
    ArrayList<String> c2 = new ArrayList<>();
    ArrayList<String> rest = new ArrayList<>();
    if (src != null) {
      for (String name : src) {
        if (name == null || name.isEmpty() || isSecureCodecName(name)) continue;
        // x86 模拟器上 OMX.qcom.* 常是伪装硬解的 CPU 软解壳，排除让优先硬解自然落到原生软解
        if (isX86 && name.startsWith("OMX.qcom")) continue;
        if (name.contains("low_latency")) addUnique(lowLat, name);
        else if (name.startsWith("c2.")) addUnique(c2, name);
        else addUnique(rest, name);
      }
    }
    ArrayList<String> out = new ArrayList<>();
    out.addAll(lowLat);
    out.addAll(c2);
    out.addAll(rest);
    return out;
  }

  private static ArrayList<String> getSwCandidates(String codec) {
    if (avcSwList == null) getDecodecList();
    ArrayList<String> src = rawSwList(codec);
    ArrayList<String> out = new ArrayList<>();
    if (src != null) {
      for (String name : src) if (name != null && name.startsWith("OMX.google")) addUnique(out, name);
      for (String name : src) if (name != null && !out.contains(name)) addUnique(out, name);
    }
    return out;
  }

  // 按编码格式与解码模式生成有序候选列表；只模式严格只给对应类别候选，优先模式允许跨类回退
  public static ArrayList<String> getVideoDecoderCandidates(String codec, int decodeMode) {
    ArrayList<String> hw = getHwCandidates(codec);
    ArrayList<String> sw = getSwCandidates(codec);
    ArrayList<String> out = new ArrayList<>();
    switch (decodeMode) {
      case Device.DECODE_SW_FIRST:
        out.addAll(sw);
        out.addAll(hw);
        addUnique(out, "");
        break;
      case Device.DECODE_HW_ONLY:
        out.addAll(hw);
        break;
      case Device.DECODE_SW_ONLY:
        out.addAll(sw);
        break;
      case Device.DECODE_HW_FIRST:
      default:
        out.addAll(hw);
        out.addAll(sw);
        addUnique(out, "");
        break;
    }
    return out;
  }

  public static ArrayList<String> getVideoDecoderCandidates(boolean h265, int decodeMode) {
    return getVideoDecoderCandidates(h265 ? "h265" : "h264", decodeMode);
  }

  public static String getVideoDecoder(boolean h265) {
    ArrayList<String> list = getVideoDecoderCandidates(h265 ? "h265" : "h264", Device.DECODE_HW_FIRST);
    return list.isEmpty() ? "" : list.get(0);
  }

  public static int getVideoDecoderMaxDimension(boolean h265) {
    return getVideoDecoderMaxDimension(h265 ? "h265" : "h264", Device.DECODE_HW_FIRST);
  }

  // 获取指定编码格式与解码模式下首选解码器能安全处理的最大边长（向下对齐 16；失败回退 4096）
  public static int getVideoDecoderMaxDimension(String codec, int decodeMode) {
    int result = 4096;
    try {
      ArrayList<String> candidates = getVideoDecoderCandidates(codec, decodeMode);
      String mime = mimeForCodec(codec);
      MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
      for (String codecName : candidates) {
        if (codecName == null || codecName.isEmpty()) continue;
        for (MediaCodecInfo info : list.getCodecInfos()) {
          if (!Objects.equals(info.getName(), codecName)) continue;
          MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
          if (caps == null || caps.getVideoCapabilities() == null) break;
          MediaCodecInfo.VideoCapabilities vc = caps.getVideoCapabilities();
          int min = Math.min(vc.getSupportedWidths().getUpper(), vc.getSupportedHeights().getUpper());
          if (min >= 480) result = (min / 16) * 16;
          return result;
        }
      }
    } catch (Throwable ignored) {
    }
    return result;
  }
}
