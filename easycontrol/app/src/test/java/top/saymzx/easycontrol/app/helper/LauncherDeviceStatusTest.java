package top.saymzx.easycontrol.app.helper;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class LauncherDeviceStatusTest {

  // 实测 OPPO PDHM00 (Android 13 ColorOS) 满电浮充：binder CURRENT_NOW=0µA、voltage=4338mV
  private static final String OPPO_FULL_SAMPLE =
    "__B__\n"
      + "  Charger voltage : 4925\n"
      + "  Battery current : 0\n"
      + "  AC powered: true\n"
      + "  USB powered: false\n"
      + "  Wireless powered: false\n"
      + "  status: 5\n"
      + "  level: 100\n"
      + "  scale: 100\n"
      + "  voltage: 4338\n"
      + "__I__\n"
      + "Result: Parcel(\n"
      + "  0x00000000: 00000000 00000000 00000001 00000000 '................'\n"
      + "  0x00000010: 00000000                            '....            ')\n"
      + "__P__\n"
      + "  mWakefulness=Awake\n"
      + "__D__\n"
      + "  Display State=ON\n";

  @Test
  public void parsesBinderZeroCurrentAndVoltageOnFullCharge() {
    LauncherDeviceStatus.Status s = LauncherDeviceStatus.parse(OPPO_FULL_SAMPLE);
    assertEquals(100, s.batteryPct);
    assertEquals(true, s.fullOnPlug);
    assertEquals(true, s.awake);
    assertEquals(-1f, s.batteryPowerW, 0.0001f); // 0 电流视为不显示，保持 -1 哨兵
  }

  @Test
  public void parsesNegativeDischargeCurrentFromBinderParcel() {
    String hex = "Result: Parcel(\n"
      + "  0x00000000: 00000000 00000000 00000001 ffd8f598 '................'\n"
      + "  0x00000010: ffffffff                            '....            ')\n";
    long expected = (0xffffffffL << 32) | 0xffd8f598L;
    Long ua = LauncherDeviceStatus.parseCurrentNowRaw(hex);
    org.junit.Assert.assertNotNull(ua);
    assertEquals(expected, (long) ua);

    String full = OPPO_FULL_SAMPLE.replace("__I__\nResult: Parcel(\n  0x00000000: 00000000 00000000 00000001 00000000 '................'\n  0x00000010: 00000000                            '....            ')",
      "__I__\n" + hex).replace("level: 100", "level: 64").replace("status: 5", "status: 3").replace("AC powered: true", "AC powered: false");
    LauncherDeviceStatus.Status s = LauncherDeviceStatus.parse(full);
    assertEquals(false, s.charging);
    // P = 2564232e-6? 用 expected 计算精确功率，避免手算误差
    double expectedW = Math.abs(expected) * 4338.0 / 1e9;
    assertEquals(expectedW, s.batteryPowerW, 0.001f);
  }

  @Test
  public void fallsBackToSysfsWhenBinderReturnsMinValueOrDenied() {
    // ColorOS 上 Binder 不支持(CURRENT_AVERAGE 典型返回 Long.MIN_VALUE) + sysfs 可读时走整数行
    String binderUnsupported = "Result: Parcel(\n"
      + "  0x00000000: 00000000 00000001 00000001 00000000 '................'\n"
      + "  0x00000010: 80000000                            '....            ')\n";
    assertEquals(Long.valueOf(-1850000L),
      LauncherDeviceStatus.parseCurrentNowRaw(binderUnsupported + "-1850000\n"));
    assertNull(LauncherDeviceStatus.parseCurrentNowRaw(binderUnsupported
      + "cat: /sys/class/power_supply/battery/current_now: Permission denied\n"));
  }

  @Test
  public void convertsOppoMaScaleBinderCurrentToNonZeroWatts() {
    // 实测 OPPO 放电态（AC powered:false, status:4）：binder current_now 返回 173（实为 mA），OPLUS Battery current=86mA
    String sample = "__B__\n"
      + "  Battery current : 86\n"
      + "  AC powered: false\n"
      + "  status: 4\n"
      + "  level: 100\n"
      + "  scale: 100\n"
      + "  voltage: 4249\n"
      + "__I__\n"
      + "Result: Parcel(\n"
      + "  0x00000000: 00000000 00000000 00000001 000000ad '................'\n"
      + "  0x00000010: 00000000                            '....            ')\n"
      + "__P__\n__D__\n";
    LauncherDeviceStatus.Status s = LauncherDeviceStatus.parse(sample);
    assertEquals(false, s.charging);
    assertEquals(173000L, (long) LauncherDeviceStatus.normalizeCurrentUa(173L, 86));
    assertEquals(173000.0 * 4249.0 / 1e9, s.batteryPowerW, 0.001f); // ≈ 0.735W，不再显示 0.0W
    // 标准 µA 设备：binder 350000µA（350mA）带 mA 对照时不误判为 mA
    assertEquals(350000L, LauncherDeviceStatus.normalizeCurrentUa(350000L, 350));
    // 无 OPLUS 对照时：非零 <20000 按 mA，>=20000 按 µA
    assertEquals(133000L, LauncherDeviceStatus.normalizeCurrentUa(133L, null));
    assertEquals(450000L, LauncherDeviceStatus.normalizeCurrentUa(450000L, null));
  }

  @Test
  public void fallsBackToOplusCurrentAndNominalVoltageWhenBinderMissing() {
    String out = "__B__\n"
      + "  Battery current : 1500\n"
      + "  AC powered: true\n"
      + "  status: 2\n"
      + "  level: 40\n"
      + "  scale: 100\n"
      + "  voltage: 3\n" // 模拟器或部分机型异常 mV，回退标称 3850mV
      + "__I__\nParcel(NULL)\n"
      + "__P__\n__D__\n";
    LauncherDeviceStatus.Status s = LauncherDeviceStatus.parse(out);
    // 1.5A * 3.85V = 5.775W
    assertEquals(5.775f, s.batteryPowerW, 0.001f);
  }

  @Test
  public void handlesMissingCurrentWithoutNullPointer() {
    // 华为 nova2s（Android 9）：binder 返回不支持（0），且无 sysfs current_now 与 OPLUS Battery current
    String out = "__B__\n"
      + "  AC powered: false\n"
      + "  USB powered: false\n"
      + "  Wireless powered: false\n"
      + "  status: 3\n"
      + "  level: 49\n"
      + "  scale: 100\n"
      + "  voltage: 3699\n"
      + "__I__\n"
      + "Result: Parcel(00000000    '....')\n"
      + "cat: /sys/class/power_supply/battery/current_now: No such file or directory\n"
      + "__P__\n  mWakefulness=Awake\n"
      + "__D__\n  Display State=ON\n";
    LauncherDeviceStatus.Status s = LauncherDeviceStatus.parse(out);
    assertEquals(49, s.batteryPct);
    assertEquals(-1f, s.batteryPowerW, 0.0001f);
  }

  @Test
  public void fallsBackToTx3CurrentWhenTx1NullAndSysfsDenied() {
    // 荣耀 Note8（EMUI 8 / SDK 26）实测：交易码 1 返回 Parcel(NULL)，sysfs 被 SELinux 拒绝；
    // 交易码 3 返回 ffffff41 / ffffffff（-191，单位 mA），电压 4033mV
    String out = "__B__\n"
      + "  AC powered: false\n"
      + "  USB powered: false\n"
      + "  Wireless powered: false\n"
      + "  status: 3\n"
      + "  level: 87\n"
      + "  scale: 100\n"
      + "  voltage: 4033\n"
      + "__I__\n"
      + "Result: Parcel(NULL)\n"
      + "cat: /sys/class/power_supply/Battery/current_now: Permission denied\n"
      + "__I3__\n"
      + "Result: Parcel(\n"
      + "  0x00000000: 00000000 00000000 00000001 ffffff41 '............A...'\n"
      + "  0x00000010: ffffffff                            '....            ')\n"
      + "__P__\n  mWakefulness=Awake\n"
      + "__D__\n";
    LauncherDeviceStatus.Status s = LauncherDeviceStatus.parse(out);
    assertEquals(87, s.batteryPct);
    // -191 mA -> 191000 uA × 4.033 V ≈ 0.770 W
    assertEquals(191000.0 * 4033.0 / 1e9, s.batteryPowerW, 0.001f);
  }

  @Test
  public void prefersTx1CurrentOverTx3WhenBothPresent() {
    // 标准设备交易码 1 已有有效非零电流时优先使用交易码 1（TX1=350000µA，TX3=2000mA）
    String explicit = "__B__\n  AC powered: false\n  status: 3\n  level: 50\n  scale: 100\n  voltage: 4000\n"
      + "__I__\nResult: Parcel(\n  0x00000000: 00000000 00000000 00000001 00055730 '................'\n  0x00000010: 00000000                            '....            ')\n"
      + "__I3__\nResult: Parcel(\n  0x00000000: 00000000 00000000 00000001 000007d0 '................'\n  0x00000010: 00000000                            '....            ')\n"
      + "__P__\n__D__\n";
    LauncherDeviceStatus.Status st2 = LauncherDeviceStatus.parse(explicit);
    assertEquals(350000.0 * 4000.0 / 1e9, st2.batteryPowerW, 0.001f);
  }
}
