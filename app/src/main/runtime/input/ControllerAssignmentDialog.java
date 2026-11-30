package com.winlator.cmod.runtime.input;

import android.app.Activity;
import android.content.Context;
import android.hardware.input.InputManager;
import android.view.InputDevice;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.Spinner;
import android.widget.TextView;
import com.winlator.cmod.R;
import com.winlator.cmod.runtime.display.winhandler.WinHandler;
import com.winlator.cmod.runtime.input.controls.ControllerManager;
import com.winlator.cmod.shared.android.AppUtils;
import com.winlator.cmod.shared.ui.dialog.ContentDialog;
import java.util.ArrayList;
import java.util.List;

public class ControllerAssignmentDialog {
  private final ContentDialog dialog;
  private final ControllerManager controllerManager;
  private final WinHandler winHandler; // may be null
  private final Activity hostActivity;

  private final CheckBox[] checkBoxes = new CheckBox[4];
  private final Spinner[] assignSpinners = new Spinner[4];
  private final Button[] btnMacros = new Button[4]; // <-- Button array
  private final CheckBox[] vibrateBoxes = new CheckBox[4];
  private final Button[] resetButtons = new Button[4];

  // Guards onItemSelected during programmatic spinner refreshes (populateView).
  private boolean updatingSpinners = false;

  private final TextView restartRequiredView;
  private final int initialPlayerCount;

  private InputManager inputManager;
  private InputManager.InputDeviceListener inputDeviceListener;

  // ---------- Public entry points -----------------------------------------

  /**
   * Legacy call (e.g., from UnifiedActivity). Will try to grab WinHandler if context is
   * XServerDisplayActivity.
   */
  public static void show(Context context) {
    show(context, null);
  }

  /** Preferred call when you already have the handler. */
  public static void show(Context context, WinHandler winHandler) {
    int initialPlayerCount = ControllerManager.getInstance().getEnabledPlayerCount();
    Activity act = (Activity) context; // all current callers pass an Activity
    new ControllerAssignmentDialog(act, initialPlayerCount, winHandler).showContentDialog();
  }

  private static WinHandler extractWinHandler(Context ctx) {
    return null;
  }

  // ---------- Impl ---------------------------------------------------------

  private ControllerAssignmentDialog(
      Activity activity, int initialPlayerCount, WinHandler winHandler) {
    this.dialog = new ContentDialog(activity, R.layout.controller_assignment_dialog);
    this.dialog.setTitle(R.string.session_gamepad_controller_manager);

    this.controllerManager = ControllerManager.getInstance();
    this.initialPlayerCount = initialPlayerCount;
    this.winHandler = winHandler; // can be null
    this.hostActivity = activity;

    initializeViews();

    restartRequiredView = dialog.getContentView().findViewById(R.id.TVRestartRequired);

    populateView();
    setupListeners();
  }

  private static int dp(Context c, int v) {
    return Math.round(c.getResources().getDisplayMetrics().density * v);
  }

  public void showContentDialog() {
    dialog.show();
    registerDeviceListener();

    Window w = dialog.getWindow();
    if (w == null) return;

    int widthPx;
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
      android.view.WindowMetrics metrics = w.getWindowManager().getCurrentWindowMetrics();
      android.graphics.Rect b = metrics.getBounds();
      widthPx = b.width();
    } else {
      widthPx = dialog.getContext().getResources().getDisplayMetrics().widthPixels;
    }

    int capPx = dp(dialog.getContext(), 540);
    int target = Math.min((int) (widthPx * 0.90f), capPx);
    w.setLayout(target, WindowManager.LayoutParams.WRAP_CONTENT);
  }

  /**
   * While the assignment dialog is visible, listen for gamepad plug/unplug so a controller that
   * is connected after the dialog opened is picked up without closing and reopening it.
   */
  private void registerDeviceListener() {
    if (inputManager != null || inputDeviceListener != null) return;
    final InputManager manager =
        (InputManager) hostActivity.getSystemService(Context.INPUT_SERVICE);
    if (manager == null) return;

    final InputManager.InputDeviceListener listener =
        new InputManager.InputDeviceListener() {
          @Override
          public void onInputDeviceAdded(int deviceId) {
            refreshFromDeviceEvent();
          }

          @Override
          public void onInputDeviceRemoved(int deviceId) {
            refreshFromDeviceEvent();
          }

          @Override
          public void onInputDeviceChanged(int deviceId) {
            refreshFromDeviceEvent();
          }
        };

    manager.registerInputDeviceListener(listener, null);
    this.inputManager = manager;
    this.inputDeviceListener = listener;

    // Unregister when the dialog is dismissed so we don't leak a binder callback.
    dialog.setOnDismissListener(d -> unregisterDeviceListener());
  }

  private void unregisterDeviceListener() {
    if (inputManager != null && inputDeviceListener != null) {
      inputManager.unregisterInputDeviceListener(inputDeviceListener);
    }
    inputManager = null;
    inputDeviceListener = null;
  }

  private void refreshFromDeviceEvent() {
    // InputDeviceListener callbacks arrive on a binder thread; hop to the main thread.
    hostActivity.runOnUiThread(() -> populateView());
  }

  private void initializeViews() {
    View view = dialog.getContentView();

    // Player 1
    checkBoxes[0] = view.findViewById(R.id.CBPlayer1);
    assignSpinners[0] = view.findViewById(R.id.SPNAssignP1);
    vibrateBoxes[0] = view.findViewById(R.id.CBVibrateP1);
    resetButtons[0] = view.findViewById(R.id.BTNResetP1);
    btnMacros[0] = view.findViewById(R.id.BTNMacrosP1);
    btnMacros[0].setOnClickListener(v -> {});

    // Player 2
    checkBoxes[1] = view.findViewById(R.id.CBPlayer2);
    assignSpinners[1] = view.findViewById(R.id.SPNAssignP2);
    vibrateBoxes[1] = view.findViewById(R.id.CBVibrateP2);
    resetButtons[1] = view.findViewById(R.id.BTNResetP2);
    btnMacros[1] = view.findViewById(R.id.BTNMacrosP2);
    btnMacros[1].setOnClickListener(v -> {});

    // Player 3
    checkBoxes[2] = view.findViewById(R.id.CBPlayer3);
    assignSpinners[2] = view.findViewById(R.id.SPNAssignP3);
    vibrateBoxes[2] = view.findViewById(R.id.CBVibrateP3);
    resetButtons[2] = view.findViewById(R.id.BTNResetP3);
    btnMacros[2] = view.findViewById(R.id.BTNMacrosP3);
    btnMacros[2].setOnClickListener(v -> {});

    // Player 4
    checkBoxes[3] = view.findViewById(R.id.CBPlayer4);
    assignSpinners[3] = view.findViewById(R.id.SPNAssignP4);
    vibrateBoxes[3] = view.findViewById(R.id.CBVibrateP4);
    resetButtons[3] = view.findViewById(R.id.BTNResetP4);
    btnMacros[3] = view.findViewById(R.id.BTNMacrosP4);
    btnMacros[3].setOnClickListener(v -> {});
  }

  private void populateView() {
    controllerManager.scanForDevices();
    List<InputDevice> devices = controllerManager.getDetectedDevices();

    updatingSpinners = true;
    try {
      for (int i = 0; i < 4; i++) {
        checkBoxes[i].setChecked(controllerManager.isSlotEnabled(i));
        if (vibrateBoxes[i] != null) {
          vibrateBoxes[i].setChecked(controllerManager.isVibrationEnabled(i));
        }
        setupAssignSpinner(i, devices);
      }
    } finally {
      updatingSpinners = false;
    }
  }

  private void setupAssignSpinner(int slotIndex, List<InputDevice> devices) {
    List<String> names = new ArrayList<>();
    names.add(dialog.getContext().getString(R.string.session_gamepad_not_assigned));

    InputDevice assigned = controllerManager.getAssignedDeviceForSlot(slotIndex);
    String assignedIdentifier = ControllerManager.getDeviceIdentifier(assigned);
    int selectedIndex = 0;

    for (int i = 0; i < devices.size(); i++) {
      InputDevice device = devices.get(i);
      String identifier = ControllerManager.getDeviceIdentifier(device);
      // Skip controllers already assigned to another player (mutual exclusion).
      if (controllerManager.isDeviceAssignedToOtherSlot(identifier, slotIndex)
          && !identifier.equals(assignedIdentifier)) {
        continue;
      }
      names.add(device.getName());
      if (assignedIdentifier != null && assignedIdentifier.equals(identifier)) {
        selectedIndex = names.size() - 1;
      }
    }

    AppUtils.setupThemedSpinner(assignSpinners[slotIndex], dialog.getContext(), names);
    assignSpinners[slotIndex].setSelection(selectedIndex, false);
  }

  private void setupListeners() {
    for (int i = 0; i < 4; i++) {
      final int slotIndex = i;

      checkBoxes[i].setOnCheckedChangeListener(
          (buttonView, isChecked) -> {
            controllerManager.setSlotEnabled(slotIndex, isChecked);
            if (!isChecked) {
              for (int j = slotIndex + 1; j < 4; j++) {
                if (controllerManager.isSlotEnabled(j)) controllerManager.setSlotEnabled(j, false);
              }
            } else {
              for (int j = 0; j < slotIndex; j++) {
                if (!controllerManager.isSlotEnabled(j)) controllerManager.setSlotEnabled(j, true);
              }
            }
            populateView();

            if (controllerManager.getEnabledPlayerCount() != initialPlayerCount) {
              restartRequiredView.setVisibility(View.VISIBLE);
            } else {
              restartRequiredView.setVisibility(View.GONE);
            }
          });

      vibrateBoxes[i].setOnCheckedChangeListener(
          (b, checked) -> {
            controllerManager.setVibrationEnabled(slotIndex, checked);
            // Apply live so it takes effect without an activity restart.
            if (winHandler != null) {
              winHandler.setVibrationEnabledForSlot(slotIndex, checked);
            }
          });

      resetButtons[i].setOnClickListener(
          v -> {
            controllerManager.unassignSlot(slotIndex);
            populateView();
          });

      assignSpinners[i].setOnItemSelectedListener(
          new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
              if (updatingSpinners) return;
              if (position <= 0) {
                controllerManager.unassignSlot(slotIndex);
              } else {
                List<InputDevice> devices = controllerManager.getDetectedDevices();
                if (position - 1 < devices.size()) {
                  controllerManager.assignDeviceToSlot(slotIndex, devices.get(position - 1));
                }
              }
              populateView();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
          });
    }

    dialog.setOnConfirmCallback(() -> controllerManager.saveAssignments());
  }
}