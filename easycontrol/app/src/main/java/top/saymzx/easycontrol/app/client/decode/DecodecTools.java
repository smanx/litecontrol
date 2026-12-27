package top.saymzx.easycontrol.app.client.decode;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;

import java.util.ArrayList;
import java.util.Objects;

import top.saymzx.easycontrol.app.entity.Device;

public class DecodecTools {
  // 硬解候选列表（排除软解与 .secure 安全解码器）
  private static ArrayList<String> hevcDecodecList = null;
  private static ArrayList<String> avcDecodecList = null;
  // 软解候选列表（OMX.google / c2.android 等 CPU 软解）
  private static ArrayList<String> hevcSwDecodecList = null;
  private static ArrayList<String> avcSwDecodecList = null;
  private static ArrayList<String> opusDecodecList = null;
  private static Boolean isSupportOpus = null;

  public static boolean isSoftwareCodecName(String name) {
    if (name == null || name.isEmpty()) return false;
    return name.startsWith("OMX.google") || name.startsWith("c2.android") || name.startsWith("OMX.ffmpeg");
  }

  private static boolean isSecureCodecName(String name) {
    return name != null && name.contains(".secure");
  }

  // 获取解码器列表（硬解与软解分开收集，供各解码模式排序与回退）
  private static void getDecodecList() {
    MediaCodecList mediaCodecList = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
    hevcDecodecList = new ArrayList<>();
    avcDecodecList = new ArrayList<>();
    hevcSwDecodecList = new ArrayList<>();
    avcSwDecodecList = new ArrayList<>();
    opusDecodecList = new ArrayList<>();
    for (MediaCodecInfo mediaCodecInfo : mediaCodecList.getCodecInfos()) {
      if (mediaCodecInfo.isEncoder()) continue;
      String codecName = mediaCodecInfo.getName();
      if (isSecureCodecName(codecName)) continue;
      for (String supportType : mediaCodecInfo.getSupportedTypes()) {
        if (Objects.equals(supportType, MediaFormat.MIMETYPE_AUDIO_OPUS)) {
          if (!opusDecodecList.contains(codecName)) opusDecodecList.add(codecName);
        } else if (Objects.equals(supportType, MediaFormat.MIMETYPE_VIDEO_HEVC)) {
          if (isSoftwareCodecName(codecName)) addUnique(hevcSwDecodecList, codecName);
          else addUnique(hevcDecodecList, codecName);
        } else if (Objects.equals(supportType, MediaFormat.MIMETYPE_VIDEO_AVC)) {
          if (isSoftwareCodecName(codecName)) addUnique(avcSwDecodecList, codecName);
          else addUnique(avcDecodecList, codecName);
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
    isSupportOpus = opusDecodecList.size() > 0;
    return isSupportOpus;
  }

  public static boolean isSupportH265() {
    return isSupportH265(Device.DECODE_HW_FIRST);
  }

  // 按解码模式判断服务端是否可用 H.265 编码：需保证所选模式下存在可用的 HEVC 解码候选
  public static boolean isSupportH265(int decodeMode) {
    if (hevcDecodecList == null || avcDecodecList == null) getDecodecList();
    boolean hasHw = !getHwCandidates(true).isEmpty();
    boolean hasSw = !getSwCandidates(true).isEmpty();
    if (decodeMode == Device.DECODE_HW_ONLY) return hasHw;
    if (decodeMode == Device.DECODE_SW_ONLY) return hasSw;
    return hasHw || hasSw;
  }

  // 硬解候选排序：low_latency 名字优先，其次 c2 硬解，再其余硬解；
  // x86 模拟器上排除 OMX.qcom.*（实测它是伪装成硬解的 CPU 软解壳，吞吐极低），让硬解优先模式自然落到原生软解上。
  private static ArrayList<String> getHwCandidates(boolean h265) {
    if (hevcDecodecList == null || avcDecodecList == null) getDecodecList();
    ArrayList<String> src = h265 ? hevcDecodecList : avcDecodecList;
    boolean isX86 = Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0
      && Build.SUPPORTED_ABIS[0].startsWith("x86");
    ArrayList<String> lowLat = new ArrayList<>();
    ArrayList<String> c2 = new ArrayList<>();
    ArrayList<String> rest = new ArrayList<>();
    for (String name : src) {
      if (name == null || name.isEmpty() || isSecureCodecName(name)) continue;
      if (isX86 && name.startsWith("OMX.qcom")) continue;
      if (name.contains("low_latency")) addUnique(lowLat, name);
      else if (name.startsWith("c2.")) addUnique(c2, name);
      else addUnique(rest, name);
    }
    ArrayList<String> out = new ArrayList<>();
    out.addAll(lowLat);
    out.addAll(c2);
    out.addAll(rest);
    return out;
  }

  // 软解候选排序：原生 AOSP OMX.google 在前（实测各 ROM 上最成熟稳定），c2.android 在后
  private static ArrayList<String> getSwCandidates(boolean h265) {
    if (hevcSwDecodecList == null || avcSwDecodecList == null) getDecodecList();
    ArrayList<String> src = h265 ? hevcSwDecodecList : avcSwDecodecList;
    ArrayList<String> out = new ArrayList<>();
    for (String name : src) if (name != null && name.startsWith("OMX.google")) addUnique(out, name);
    for (String name : src) if (name != null && !out.contains(name)) addUnique(out, name);
    return out;
  }

  /**
   * 按解码模式返回有序解码器候选名称列表（非空列表按顺序逐个尝试创建）：
   * - 硬解优先(0)：硬解列表 -> 软解列表 -> ""(系统默认) 兜底
   * - 软解优先(1)：软解列表 -> 硬解列表 -> ""(系统默认) 兜底
   * - 只硬解(2)：仅硬解列表（全部失败则报错，绝不回退软解）
   * - 只软解(3)：仅软解列表（全部失败则报错，绝不回退硬解）
   */
  public static ArrayList<String> getVideoDecoderCandidates(boolean h265, int decodeMode) {
    ArrayList<String> hw = getHwCandidates(h265);
    ArrayList<String> sw = getSwCandidates(h265);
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

  // 获取默认模式（硬解优先）首选解码器名（供兼容与调试使用）
  public static String getVideoDecoder(boolean h265) {
    ArrayList<String> list = getVideoDecoderCandidates(h265, Device.DECODE_HW_FIRST);
    return list.isEmpty() ? "" : list.get(0);
  }

  /**
   * 获取当前解码模式下首选解码器能安全处理的最大边长（宽/高能力上限较小者向下对齐 16）。
   * 检测失败回退 4096，避免误把强设备降画质。
   */
  public static int getVideoDecoderMaxDimension(boolean h265) {
    return getVideoDecoderMaxDimension(h265, Device.DECODE_HW_FIRST);
  }

  public static int getVideoDecoderMaxDimension(boolean h265, int decodeMode) {
    int result = 4096;
    try {
      ArrayList<String> candidates = getVideoDecoderCandidates(h265, decodeMode);
      String mime = h265 ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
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
