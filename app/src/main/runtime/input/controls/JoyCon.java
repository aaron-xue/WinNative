package com.winlator.cmod.runtime.input.controls;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * Recognition and default button mapping for a single Nintendo Joy-Con.
 *
 * A single Joy-Con exposes its buttons as raw Linux input codes (BTN_*). Android's built-in key
 * layout for these is incomplete/inconsistent, so normalize() remaps the raw scan code to the
 * standard gamepad key codes before the event reaches the ICP profile binding lookup or the
 * default external-controller path. This way the ICP profile still wins when it has an explicit
 * binding for the resulting standard key code, while without a profile the standard button mapping
 * applies.
 */
public final class JoyCon {
  public static final int SIDE_NONE = -1;
  public static final int SIDE_LEFT = 0;
  public static final int SIDE_RIGHT = 1;

  private static final int VENDOR = 0x057e;
  private static final int PRODUCT_LEFT = 0x2006;
  private static final int PRODUCT_RIGHT = 0x2007;

  private static final int BTN_SOUTH = 0x130;
  private static final int BTN_EAST = 0x131;
  private static final int BTN_NORTH = 0x133;
  private static final int BTN_WEST = 0x134;
  private static final int BTN_Z = 0x135;
  private static final int BTN_TL = 0x136;
  private static final int BTN_TR = 0x137;
  private static final int BTN_TL2 = 0x138;
  private static final int BTN_TR2 = 0x139;
  private static final int BTN_SELECT = 0x13a;
  private static final int BTN_START = 0x13b;
  private static final int BTN_MODE = 0x13c;
  private static final int BTN_THUMBL = 0x13d;
  private static final int BTN_THUMBR = 0x13e;
  private static final int BTN_DPAD_UP = 0x220;
  private static final int BTN_DPAD_DOWN = 0x221;
  private static final int BTN_DPAD_LEFT = 0x222;
  private static final int BTN_DPAD_RIGHT = 0x223;

  private JoyCon() {}

  public static boolean isJoyCon(InputDevice device) {
    return side(device) != SIDE_NONE;
  }

  public static int side(InputDevice device) {
    if (device == null || device.isVirtual() || device.getVendorId() != VENDOR) {
      return SIDE_NONE;
    }
    if (device.getProductId() == PRODUCT_LEFT) {
      return SIDE_LEFT;
    }
    if (device.getProductId() == PRODUCT_RIGHT) {
      return SIDE_RIGHT;
    }
    return SIDE_NONE;
  }

  /**
   * Returns whether a raw scan code is the SL/SR rail button on the given side. The rail buttons
   * sit on the inner edge and are hidden once the two Joy-Cons are merged, so the merged gamepad
   * must swallow them to avoid stray L1/R1/L2/R2 inputs.
   */
  public static boolean isRail(int side, int scanCode) {
    if (side == SIDE_LEFT) {
      return scanCode == BTN_TR || scanCode == BTN_TR2;
    }
    if (side == SIDE_RIGHT) {
      return scanCode == BTN_TL || scanCode == BTN_TL2;
    }
    return false;
  }

  /**
   * Returns the stick axes for the given side as {@code {xAxis, yAxis}}. The left Joy-Con always
   * uses AXIS_X/AXIS_Y; the right Joy-Con prefers AXIS_RX/AXIS_RY and falls back to
   * AXIS_Z/AXIS_RZ when the device does not expose the RX/RY ranges.
   */
  public static int[] stickAxes(int side, InputDevice device, int source) {
    if (side == SIDE_LEFT) {
      return new int[] {MotionEvent.AXIS_X, MotionEvent.AXIS_Y};
    }
    if (side == SIDE_RIGHT) {
      if (device != null
          && device.getMotionRange(MotionEvent.AXIS_RX, source) != null
          && device.getMotionRange(MotionEvent.AXIS_RY, source) != null) {
        return new int[] {MotionEvent.AXIS_RX, MotionEvent.AXIS_RY};
      }
      return new int[] {MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ};
    }
    return null;
  }

  public static int padKey(int side, int scanCode) {
    switch (side) {
      case SIDE_LEFT:
        switch (scanCode) {
          case BTN_TL:
            return KeyEvent.KEYCODE_BUTTON_L1;
          case BTN_TL2:
            return KeyEvent.KEYCODE_BUTTON_L2;
          case BTN_SELECT:
            return KeyEvent.KEYCODE_BUTTON_SELECT;
          case BTN_THUMBL:
            return KeyEvent.KEYCODE_BUTTON_THUMBL;
          case BTN_Z:
            return KeyEvent.KEYCODE_BUTTON_Z;
          case BTN_DPAD_UP:
            return KeyEvent.KEYCODE_DPAD_UP;
          case BTN_DPAD_DOWN:
            return KeyEvent.KEYCODE_DPAD_DOWN;
          case BTN_DPAD_LEFT:
            return KeyEvent.KEYCODE_DPAD_LEFT;
          case BTN_DPAD_RIGHT:
            return KeyEvent.KEYCODE_DPAD_RIGHT;
          default:
            return KeyEvent.KEYCODE_UNKNOWN;
        }
      case SIDE_RIGHT:
        switch (scanCode) {
          case BTN_SOUTH:
            return KeyEvent.KEYCODE_BUTTON_A;
          case BTN_EAST:
            return KeyEvent.KEYCODE_BUTTON_B;
          case BTN_NORTH:
            return KeyEvent.KEYCODE_BUTTON_Y;
          case BTN_WEST:
            return KeyEvent.KEYCODE_BUTTON_X;
          case BTN_TR:
            return KeyEvent.KEYCODE_BUTTON_R1;
          case BTN_TR2:
            return KeyEvent.KEYCODE_BUTTON_R2;
          case BTN_START:
            return KeyEvent.KEYCODE_BUTTON_START;
          case BTN_THUMBR:
            return KeyEvent.KEYCODE_BUTTON_THUMBR;
          case BTN_MODE:
            return KeyEvent.KEYCODE_BUTTON_MODE;
          default:
            return KeyEvent.KEYCODE_UNKNOWN;
        }
      default:
        return KeyEvent.KEYCODE_UNKNOWN;
    }
  }

  public static KeyEvent normalize(KeyEvent event) {
    int side = side(event.getDevice());
    if (side == SIDE_NONE) {
      return event;
    }
    int code = padKey(side, event.getScanCode());
    if (code == KeyEvent.KEYCODE_UNKNOWN || code == event.getKeyCode()) {
      return event;
    }
    return new KeyEvent(
        event.getDownTime(),
        event.getEventTime(),
        event.getAction(),
        code,
        event.getRepeatCount(),
        event.getMetaState(),
        event.getDeviceId(),
        event.getScanCode(),
        event.getFlags(),
        event.getSource());
  }
}