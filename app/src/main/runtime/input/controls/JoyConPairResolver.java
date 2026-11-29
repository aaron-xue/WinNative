package com.winlator.cmod.runtime.input.controls;

import android.view.InputDevice;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pairs two Joy-Cons that belong to the same physical set.
 *
 * Nintendo pairs the left and right Joy-Con by Bluetooth MAC address: the first five bytes are
 * identical and the last byte is adjacent. This lets multiple Joy-Con sets coexist without mixing
 * up their sides. The pairing relationship is encoded deterministically into a virtual descriptor
 * ({@code joycon-pair:macA+macB}), so it needs no separate persistence: the same set always
 * resolves to the same descriptor across reconnects.
 */
public final class JoyConPairResolver {

  public static final String PAIR_ID_PREFIX = "joycon-pair:";

  // Virtual device ids assigned to merged Joy-Con pads. They occupy a reserved negative range so
  // they never collide with real InputDevice ids; the UI layer uses the same base to recognise
  // merged pads without depending on the running WinHandler.
  public static final int MERGED_DEVICE_ID_BASE = -2;

  /** True when the device id belongs to a merged (virtual) Joy-Con gamepad. */
  public static boolean isMergedDeviceId(int deviceId) {
    return deviceId <= MERGED_DEVICE_ID_BASE;
  }

  // A valid MAC address is 17 chars in the form "xx:xx:xx:xx:xx:xx".
  private static final Pattern MAC_PATTERN =
      Pattern.compile("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}");

  private JoyConPairResolver() {}

  /** Returns the Bluetooth MAC of the device, or {@code null} if it cannot be determined. */
  public static String macOf(InputDevice device) {
    if (device == null) return null;
    String mac = macViaReflection(device);
    if (mac == null) mac = macFromDescriptor(device);
    return mac;
  }

  private static String macViaReflection(InputDevice device) {
    try {
      Method method = InputDevice.class.getMethod("getBluetoothAddress");
      Object result = method.invoke(device);
      if (result instanceof String) {
        return normalizeMac((String) result);
      }
    } catch (Throwable ignored) {
    }
    return null;
  }

  private static String macFromDescriptor(InputDevice device) {
    return normalizeMac(extractMac(device.getDescriptor()));
  }

  private static String extractMac(String raw) {
    if (raw == null) return null;
    Matcher matcher = MAC_PATTERN.matcher(raw);
    return matcher.find() ? matcher.group() : null;
  }

  private static String normalizeMac(String mac) {
    if (mac == null) return null;
    mac = mac.trim();
    if (!MAC_PATTERN.matcher(mac).matches()) {
      mac = extractMac(mac);
    }
    return mac == null ? null : mac.toLowerCase(Locale.ROOT);
  }

  /** True when {@code a} and {@code b} are the left and right halves of the same Joy-Con set. */
  public static boolean samePair(InputDevice a, InputDevice b) {
    if (a == null || b == null) return false;
    int sideA = JoyCon.side(a);
    int sideB = JoyCon.side(b);
    if (sideA == JoyCon.SIDE_NONE || sideB == JoyCon.SIDE_NONE || sideA == sideB) return false;
    String macA = macOf(a);
    String macB = macOf(b);
    if (macA == null || macB == null) return false;
    return macPrefixEquals(macA, macB) && Math.abs(macLastByte(macA) - macLastByte(macB)) <= 1;
  }

  /**
   * Builds the virtual descriptor for a merged pair. The input order does not matter: the two MACs
   * are sorted so the same set always yields the same descriptor.
   */
  public static String pairDescriptor(InputDevice left, InputDevice right) {
    String macLeft = macOf(left);
    String macRight = macOf(right);
    if (macLeft != null && macRight != null) {
      return PAIR_ID_PREFIX
          + (macLeft.compareTo(macRight) <= 0 ? macLeft + "+" + macRight : macRight + "+" + macLeft);
    }
    // MAC unavailable: fall back to a less stable key (name:vid:pid). Sort the two keys so the
    // descriptor is independent of argument order (the caller may pass either side first).
    String keyLeft = fallbackKey(left);
    String keyRight = fallbackKey(right);
    return PAIR_ID_PREFIX
        + (keyLeft.compareTo(keyRight) <= 0 ? keyLeft + "+" + keyRight : keyRight + "+" + keyLeft);
  }

  /**
   * Returns the other Joy-Con of the same set among the currently connected devices, or
   * {@code null} when the device is unpaired.
   */
  public static InputDevice findPair(InputDevice device) {
    if (device == null || JoyCon.side(device) == JoyCon.SIDE_NONE) return null;
    List<InputDevice> joyCons = connectedJoyCons();
    // Prefer the exact MAC match: it is the only way to tell sets apart when several are in range.
    for (InputDevice other : joyCons) {
      if (other.getId() == device.getId()) continue;
      if (samePair(device, other)) {
        return other;
      }
    }
    // Android 12+ hides getBluetoothAddress (BLUETOOTH_CONNECT) and some descriptors omit the MAC,
    // so exact matching can fail even for a lone set. With exactly one opposite-side Joy-Con there
    // is no ambiguity: pair with it instead of exposing two half-pads as separate users.
    int opposite = JoyCon.side(device) == JoyCon.SIDE_LEFT ? JoyCon.SIDE_RIGHT : JoyCon.SIDE_LEFT;
    InputDevice fallback = null;
    int oppositeCount = 0;
    for (InputDevice other : joyCons) {
      if (other.getId() == device.getId()) continue;
      if (JoyCon.side(other) == opposite) {
        fallback = other;
        oppositeCount++;
      }
    }
    return oppositeCount == 1 ? fallback : null;
  }

  /**
   * Builds one virtual merged controller per connected Joy-Con pair. The resulting controllers are
   * not backed by a real InputDevice: they only carry a deterministic id (used by the .icp profile
   * to persist bindings) and a reserved negative device id (used to recognise them in the UI).
   */
  public static List<ExternalController> mergedControllers() {
    List<ExternalController> result = new ArrayList<>();
    List<InputDevice> lefts = new ArrayList<>();
    for (int deviceId : InputDevice.getDeviceIds()) {
      InputDevice device = InputDevice.getDevice(deviceId);
      if (JoyCon.side(device) == JoyCon.SIDE_LEFT) {
        lefts.add(device);
      }
    }
    int virtualId = MERGED_DEVICE_ID_BASE;
    for (InputDevice left : lefts) {
      InputDevice right = findPair(left);
      if (right != null && JoyCon.side(right) == JoyCon.SIDE_RIGHT) {
        ExternalController merged = new ExternalController();
        merged.setId(pairDescriptor(left, right));
        merged.setName("Joy-Con (L+R)");
        merged.setDeviceId(virtualId--);
        result.add(merged);
      }
    }
    return result;
  }

  /**
   * Resolves the physical left/right Joy-Con device ids for a merged descriptor, or {@code null}
   * when the pair is not currently connected. Used by the test dialog to route input events to the
   * right merged pad when several sets are connected at once.
   */
  public static int[] deviceIdsForDescriptor(String descriptor) {
    if (descriptor == null || !descriptor.startsWith(PAIR_ID_PREFIX)) return null;
    for (InputDevice a : connectedJoyCons()) {
      InputDevice b = findPair(a);
      if (b != null && pairDescriptor(a, b).equals(descriptor)) {
        int leftId = JoyCon.side(a) == JoyCon.SIDE_LEFT ? a.getId() : b.getId();
        int rightId = JoyCon.side(a) == JoyCon.SIDE_LEFT ? b.getId() : a.getId();
        return new int[] { leftId, rightId };
      }
    }
    return null;
  }

  private static List<InputDevice> connectedJoyCons() {
    List<InputDevice> joyCons = new ArrayList<>();
    for (int deviceId : InputDevice.getDeviceIds()) {
      InputDevice device = InputDevice.getDevice(deviceId);
      if (device != null && JoyCon.side(device) != JoyCon.SIDE_NONE) {
        joyCons.add(device);
      }
    }
    return joyCons;
  }

  private static String fallbackKey(InputDevice device) {
    return device.getName() + ":" + device.getVendorId() + ":" + device.getProductId();
  }

  private static boolean macPrefixEquals(String a, String b) {
    return a.length() >= 17 && b.length() >= 17 && a.substring(0, 15).equals(b.substring(0, 15));
  }

  private static int macLastByte(String mac) {
    return Integer.parseInt(mac.substring(15, 17), 16);
  }
}