package com.winlator.cmod.feature.settings
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.input.InputManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.winlator.cmod.app.shell.UnifiedActivity
import com.winlator.cmod.R
import com.winlator.cmod.runtime.display.winhandler.WinHandler
import com.winlator.cmod.runtime.input.ControllerHelper
import com.winlator.cmod.runtime.input.ControlsEditorActivity
import com.winlator.cmod.runtime.input.controls.Binding
import com.winlator.cmod.runtime.input.controls.ControlElement
import com.winlator.cmod.runtime.input.controls.ControllerManager
import com.winlator.cmod.runtime.input.controls.ControlsProfile
import com.winlator.cmod.runtime.input.controls.ExternalController
import com.winlator.cmod.runtime.input.controls.ExternalControllerBinding
import com.winlator.cmod.runtime.input.controls.GamepadIdentityStore
import com.winlator.cmod.runtime.input.controls.GestureProfileManager
import com.winlator.cmod.runtime.input.controls.InputControlsManager
import com.winlator.cmod.runtime.input.controls.JoyCon
import com.winlator.cmod.runtime.input.controls.JoyConPairResolver
import com.winlator.cmod.runtime.input.ui.InputControlsView
import com.winlator.cmod.runtime.input.ui.TouchGestureConfig
import com.winlator.cmod.shared.ui.toast.WinToast
import com.winlator.cmod.shared.android.DirectoryPickerDialog
import com.winlator.cmod.shared.io.FileUtils
import com.winlator.cmod.shared.math.Mathf
import com.winlator.cmod.shared.ui.dialog.ContentDialog
import com.winlator.cmod.shared.theme.WinNativeTheme
import com.winlator.cmod.runtime.input.controls.SteamControllerBackend
import com.winlator.cmod.shared.ui.controllertest.ControllerTestBus
import com.winlator.cmod.shared.ui.controllertest.ControllerTestDialog
import org.json.JSONObject
import java.io.File

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class InputControlsFragment : Fragment() {
    private lateinit var manager: InputControlsManager
    private lateinit var gestureProfileManager: GestureProfileManager
    private lateinit var preferences: SharedPreferences

    private var screenState by mutableStateOf(InputControlsScreenState())
    private var dialogState: InputControlsDialogUiState by mutableStateOf(InputControlsDialogUiState.None)
    private var pendingConfirmAction: (() -> Unit)? = null
    private var pendingPromptAction: ((String) -> Unit)? = null
    private var pendingChoiceAction: ((Int) -> Unit)? = null

    private var currentProfile: ControlsProfile? = null
    private var selectedGestureProfileId = -1
    private var gestureEditorExpanded = false
    private var gyroscopeExpanded = false
    private val expandedControllerIds = mutableSetOf<String>()
    private val editingBindings = mutableListOf<ExternalControllerBinding>()
    private var controllerSettingsControllerId: String? = null
    private val visibleControllers = mutableListOf<ExternalController>()

    private var activeBindingController: ExternalController? = null
    private var activeBindingL2WasPressed = false
    private var activeBindingR2WasPressed = false

    private var steamBackend: SteamControllerBackend? = null
    private val steamPads = linkedMapOf<String, ExternalController>()
    private val bluetoothPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        restartSteamBackend()
    }
    private var bluetoothPermissionPrompted = false
    private var showControllerTest by mutableStateOf(false)
    private var testControllerName: String? = null
    private var testTargetDeviceId: Int = Int.MIN_VALUE
    private val testController = ExternalController()
    private var testGuideDown = false
    private var testMergedJoyConLeftId: Int = -1
    private var testMergedJoyConRightId: Int = -1

    private var gyroSensorManager: SensorManager? = null
    private var gyroListener: SensorEventListener? = null
    private var gyroPreviewView: InputControlsView? = null

    private var inputManager: InputManager? = null
    private var inputDeviceListener: InputManager.InputDeviceListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manager = InputControlsManager(requireContext())
        gestureProfileManager = GestureProfileManager(requireContext())
        preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val deepLink = activity?.intent?.getIntExtra("gesture_profile_id", -1) ?: -1
        activity?.intent?.removeExtra("gesture_profile_id")
        selectedGestureProfileId = deepLink
        gestureEditorExpanded = deepLink >= 0

        val selectedProfileId = arguments?.getInt(ARG_SELECTED_PROFILE_ID, 0) ?: 0
        val profileId =
            if (selectedProfileId > 0) {
                selectedProfileId
            } else {
                preferences.getInt(PREF_SELECTED_PROFILE_ID, 0)
            }
        currentProfile = if (profileId > 0) manager.getProfile(profileId) else null
        refreshVisibleControllers()
        publishUiState()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                WinNativeTheme(
                    colorScheme =
                        darkColorScheme(
                            primary = Color(0xFF1A9FFF),
                            background = Color(0xFF18181D),
                            surface = Color(0xFF1C1C2A),
                        ),
                ) {
                    InputControlsScreen(
                        state = screenState,
                        bridge = (requireActivity() as? UnifiedActivity)?.settingsNavBridge,
                        actions =
                            InputControlsScreenActions(
                                onSelectProfile = ::showProfilePicker,
                                onOpenEditor = ::openControlsEditor,
                                onAddProfile = ::addProfile,
                                onEditProfile = ::editProfile,
                                onDuplicateProfile = ::duplicateProfile,
                                onResetProfile = ::resetProfile,
                                onRemoveProfile = ::removeProfile,
                                onDismissDialog = ::dismissComposeDialog,
                                onConfirmDialog = ::confirmComposeDialog,
                                onPromptDialogConfirm = ::confirmPromptDialog,
                                onChoiceDialogSelect = ::selectChoiceDialog,
                                onOverlayOpacityChanged = ::setOverlayOpacity,
                                onAutoHideTouchOnControllerChanged = { enabled ->
                                    preferences.edit()
                                        .putBoolean("auto_hide_touch_on_controller", enabled)
                                        .apply()
                                    publishUiState()
                                },
                                onGyroscopeEnabledChanged = { enabled ->
                                    val editor = preferences.edit()
                                    editor.putBoolean("gyro_enabled", enabled)
                                    editor.apply()
                                    publishUiState()
                                },
                                onGyroscopeModeSelected = { mode ->
                                    preferences.edit().putInt("gyro_mode", mode).apply()
                                    publishUiState()
                                },
                                onGyroOrientationModeChanged = { enabled ->
                                    preferences.edit().putBoolean("gyro_orientation_enabled", enabled).apply()
                                    publishUiState()
                                },
                                onGyroscopeActivatorClick = ::showActivatorPicker,
                                onRightStickGyroChanged = { enabled ->
                                    preferences.edit().putBoolean("process_gyro_with_left_trigger", enabled).apply()
                                    publishUiState()
                                },
                                onGyroMouseEnabledChanged = { enabled ->
                                    preferences.edit().putBoolean("mouse_gyro_enabled", enabled).apply()
                                    publishUiState()
                                },
                                onGyroMouseScaleChanged = { value ->
                                    preferences.edit().putFloat("gyro_mouse_scale", value.toFloat()).apply()
                                    publishUiState()
                                },
                                onGyroscopeExpandedChanged = { expanded ->
                                    gyroscopeExpanded = expanded
                                    if (!expanded) detachGyroPreview()
                                    publishUiState()
                                },
                                onGyroXSensitivityChanged = { value -> setFloatPreference("gyro_x_sensitivity", value) },
                                onGyroYSensitivityChanged = { value -> setFloatPreference("gyro_y_sensitivity", value) },
                                onGyroSmoothingChanged = { value -> setFloatPreference("gyro_smoothing", value) },
                                onGyroDeadzoneChanged = { value -> setFloatPreference("gyro_deadzone", value) },
                                onInvertGyroXChanged = { enabled ->
                                    preferences.edit().putBoolean("invert_gyro_x", enabled).apply()
                                    publishUiState()
                                },
                                onInvertGyroYChanged = { enabled ->
                                    preferences.edit().putBoolean("invert_gyro_y", enabled).apply()
                                    publishUiState()
                                },
                                onResetGyroPreview = {
                                    gyroPreviewView?.resetStickPosition()
                                    gyroPreviewView?.invalidate()
                                },
                                onAttachGyroPreview = ::attachGyroPreview,
                                onDetachGyroPreview = ::detachGyroPreview,
                                onSelectGestureProfile = ::showGestureProfilePicker,
                                onToggleGestureEditor = ::toggleGestureEditor,
                                onGestureConfigChanged = ::saveSelectedGestureConfig,
                                onNewGestureProfile = ::addGestureProfile,
                                onRenameGestureProfile = ::renameSelectedGestureProfile,
                                onDuplicateGestureProfile = ::duplicateSelectedGestureProfile,
                                onDeleteGestureProfile = ::removeSelectedGestureProfile,
                                onImportGestureProfile = ::promptImportGestureProfile,
                                onExportGestureProfile = ::exportSelectedGestureProfile,
                                onOpenControllerSettings = { controllerId ->
                                    controllerSettingsControllerId = controllerId
                                    publishUiState()
                                },
                                onDismissControllerSettings = {
                                    controllerSettingsControllerId = null
                                    publishUiState()
                                },
                                onControllerTriggerTypeChanged = { controllerId, index ->
                                    setControllerTriggerType(controllerId, index)
                                },
                                onControllerDeadzoneChanged = { controllerId, isLeftStick, percent ->
                                    setControllerDeadzone(controllerId, isLeftStick, percent)
                                },
                                onControllerMergeJoyConChanged = { controllerId, enabled ->
                                    setControllerMergeJoyCon(controllerId, enabled)
                                },
                                onControllerGyroEnabledChanged = { controllerId, enabled ->
                                    setControllerGyroEnabled(controllerId, enabled)
                                },
                                onControllerGyroMouseEnabledChanged = { controllerId, enabled ->
                                    setControllerGyroMouseEnabled(controllerId, enabled)
                                },
                                onControllerGyroMouseScaleChanged = { controllerId, value ->
                                    setControllerGyroMouseScale(controllerId, value)
                                },
                                onControllerVibrationChanged = { controllerId, enabled ->
                                    setControllerVibration(controllerId, enabled)
                                },
                                onImportProfile = { promptImportProfile() },
                                onExportProfile = ::exportProfile,
                                onControllerExpandedToggle = ::toggleControllerExpanded,
                                onRemoveController = ::removeController,
                                onReportRealIdentityChanged = ::setReportRealIdentity,
                                onBindingTypeClick = ::showBindingTypePicker,
                                onBindingValueClick = ::showBindingValuePicker,
                                onBindingNoteChanged = ::updateBindingNote,
                                onBindingNoteCommit = ::commitBindingNote,
                                onRemoveBinding = ::removeBinding,
                                onControllerBindingsConfirm = ::commitControllerBindings,
                                onOpenControllerTest = { controllerId ->
                                    val controller = findVisibleController(controllerId)
                                    testControllerName = controller?.name
                                    testMergedJoyConLeftId = -1
                                    testMergedJoyConRightId = -1
                                    if (controller != null && controller.id.startsWith(JoyConPairResolver.PAIR_ID_PREFIX)) {
                                        val ids = JoyConPairResolver.deviceIdsForDescriptor(controller.id)
                                        testMergedJoyConLeftId = ids?.getOrNull(0) ?: -1
                                        testMergedJoyConRightId = ids?.getOrNull(1) ?: -1
                                    }
                                    testTargetDeviceId = controller?.deviceId ?: Int.MIN_VALUE
                                    testController.state.clear()
                                    testGuideDown = false
                                    if (controller != null && JoyConPairResolver.isMergedDeviceId(controller.deviceId)) {
                                        testController.setDeviceId(controller.deviceId)
                                        testController.id = controller.id
                                        testController.name = controller.name
                                        testController.triggerType = ExternalController.TRIGGER_IS_BUTTON
                                    }
                                    ControllerTestBus.setTargetDevice(testTargetDeviceId)
                                    ControllerTestBus.onIdentify = Runnable { identifyController() }
                                    ControllerTestBus.onRumble = { motorIndex -> rumbleTest(motorIndex) }
                                    ControllerTestBus.setVibrationRedirectEnabled(
                                        preferences.getBoolean(ControllerManager.PREF_VIBRATION_GLOBAL, true)
                                    )
                                    showControllerTest = true
                                    ControllerTestBus.setDialogOpen(true)
                                    publishTestControllerCapabilities()
                                    publishSteamState()
                                },
                                onSteamTrackpadModeSelected = ::setSteamTrackpadMode,
                                onSteamPaddleClick = ::pickSteamPaddleBinding,
                            ),
                    )
                    if (showControllerTest) {
                        ControllerTestDialog(
                            padName = testControllerName,
                            onDismiss = { showControllerTest = false },
                        )
                    }
                }
            }
        }

    override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?,
    ) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? AppCompatActivity)?.supportActionBar?.setTitle(R.string.common_ui_input_controls)
    }

    override fun onResume() {
        super.onResume()
        requestSteamBluetoothPermission()
        startSteamBackend()
        refreshVisibleControllers()
        publishUiState()
        registerInputDeviceListener()
    }

    override fun onPause() {
        unregisterInputDeviceListener()
        stopSteamBackend()
        super.onPause()
    }

    override fun onDestroyView() {
        unregisterInputDeviceListener()
        stopSteamBackend()
        showControllerTest = false
        testControllerName = null
        testTargetDeviceId = Int.MIN_VALUE
        testMergedJoyConLeftId = -1
        testMergedJoyConRightId = -1
        detachGyroPreview()
        stopControllerInputCapture()
        ControllerTestBus.setDialogOpen(false)
        ControllerTestBus.onIdentify = null
        super.onDestroyView()
    }

    /**
     * Listens for gamepad plug/unplug while this page is visible so a controller that is
     * connected after the fragment has already been shown is picked up without leaving the page.
     */
    private fun registerInputDeviceListener() {
        if (inputManager != null) return
        val context = context ?: return
        val manager = context.getSystemService(Context.INPUT_SERVICE) as? InputManager ?: return
        val listener =
            object : InputManager.InputDeviceListener {
                override fun onInputDeviceAdded(deviceId: Int) = refreshControllersFromDeviceEvent(deviceId, added = true)
                override fun onInputDeviceRemoved(deviceId: Int) = refreshControllersFromDeviceEvent(deviceId, added = false)
                override fun onInputDeviceChanged(deviceId: Int) = refreshControllersFromDeviceEvent(deviceId, added = null)
            }
        manager.registerInputDeviceListener(listener, null)
        this.inputManager = manager
        this.inputDeviceListener = listener
    }

    private fun unregisterInputDeviceListener() {
        val manager = inputManager
        val listener = inputDeviceListener
        if (manager != null && listener != null) {
            manager.unregisterInputDeviceListener(listener)
        }
        inputManager = null
        inputDeviceListener = null
    }

    private fun refreshControllersFromDeviceEvent(deviceId: Int, added: Boolean?) {
        view?.post {
            if (!isAdded) return@post
            when (added) {
                true -> if (showControllerTest) syncTestTargetDevice()
                false -> ControllerTestBus.disconnect(deviceId)
                null -> Unit
            }
            refreshVisibleControllers()
            publishUiState()
        }
    }

    /**
     * Re-publishes the tested controller after an input device is added. If the tested controller
     * was disconnected and reconnected under a new device id, re-match it by descriptor so the
     * test dialog picks it up again instead of staying stuck on the stale id.
     */
    private fun syncTestTargetDevice() {
        if (testTargetDeviceId == Int.MIN_VALUE) return
        val current = android.view.InputDevice.getDevice(testTargetDeviceId)
        if (current != null && ExternalController.isGameController(current)) {
            publishTestControllerCapabilities()
            return
        }
        val descriptor = testController.id
        if (descriptor.isNullOrEmpty()) return
        for (id in android.view.InputDevice.getDeviceIds()) {
            val dev = android.view.InputDevice.getDevice(id) ?: continue
            if (dev.descriptor == descriptor && ExternalController.isGameController(dev)) {
                testTargetDeviceId = id
                ControllerTestBus.setTargetDevice(id)
                publishTestControllerCapabilities()
                return
            }
        }
    }

    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val normalized = JoyCon.normalize(event)
        if (normalized !== event) return dispatchKeyEvent(normalized)
        if (steamPads.isNotEmpty() && event.device?.vendorId == SteamControllerBackend.VALVE_VENDOR_ID) return true
        if (showControllerTest) {
            val device = event.device
            if (ExternalController.isGameController(device)) {
                if (!testEventMatches(event.deviceId)) return false
                val mergedTest = isTestingMergedJoyCon() && (event.deviceId == testMergedJoyConLeftId || event.deviceId == testMergedJoyConRightId)
                if (event.repeatCount == 0) {
                    if (!mergedTest) {
                        prepareTestController(device)
                    }
                    if (event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE) {
                        testGuideDown = event.action == KeyEvent.ACTION_DOWN
                    }
                    testController.updateStateFromKeyEvent(event)
                    if (mergedTest) publishMergedTestController(testGuideDown, clearState = false)
                    else ControllerTestBus.publish(testController, device, testGuideDown)
                }
                return true
            }
        }
        val controller = activeBindingController ?: return false
        if (!eventMatchesController(controller, event.deviceId)) return false
        if (event.repeatCount != 0) return true
        if (event.action == KeyEvent.ACTION_DOWN) {
            onControllerButtonPressed(controller, event.keyCode)
        }
        return true
    }

    fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (steamPads.isNotEmpty() && event.device?.vendorId == SteamControllerBackend.VALVE_VENDOR_ID) return true
        if (showControllerTest) {
            val device = event.device
            if (ExternalController.isGameController(device)) {
                if (!testEventMatches(event.deviceId)) return false
                val mergedTest = isTestingMergedJoyCon() && (event.deviceId == testMergedJoyConLeftId || event.deviceId == testMergedJoyConRightId)
                if (!mergedTest) {
                    prepareTestController(device)
                }
                if (testController.updateStateFromMotionEvent(event)) {
                    if (mergedTest) publishMergedTestController(testGuideDown, clearState = false)
                    else ControllerTestBus.publish(testController, device, testGuideDown)
                }
                return true
            }
        }
        val controller = activeBindingController ?: return false
        if (!eventMatchesController(controller, event.deviceId)) return false
        if (!controller.updateStateFromMotionEvent(event)) return false

        val l2Pressed =
            controller.state.isPressed(ExternalController.IDX_BUTTON_L2.toInt()) || controller.state.triggerL > 0.5f
        val r2Pressed =
            controller.state.isPressed(ExternalController.IDX_BUTTON_R2.toInt()) || controller.state.triggerR > 0.5f
        if (l2Pressed && !activeBindingL2WasPressed) {
            onControllerButtonPressed(controller, KeyEvent.KEYCODE_BUTTON_L2)
        }
        if (r2Pressed && !activeBindingR2WasPressed) {
            onControllerButtonPressed(controller, KeyEvent.KEYCODE_BUTTON_R2)
        }
        activeBindingL2WasPressed = l2Pressed
        activeBindingR2WasPressed = r2Pressed

        val axes =
            intArrayOf(
                MotionEvent.AXIS_X,
                MotionEvent.AXIS_Y,
                MotionEvent.AXIS_Z,
                MotionEvent.AXIS_RZ,
                MotionEvent.AXIS_HAT_X,
                MotionEvent.AXIS_HAT_Y,
            )
        val values =
            floatArrayOf(
                controller.state.thumbLX,
                controller.state.thumbLY,
                controller.state.thumbRX,
                controller.state.thumbRY,
                controller.state.getDPadX().toFloat(),
                controller.state.getDPadY().toFloat(),
            )

        for (index in axes.indices) {
            val sign = Mathf.sign(values[index])
            if (sign.toInt() != 0) {
                val axisKeyCode = ExternalControllerBinding.getKeyCodeForAxis(axes[index], sign)
                onControllerButtonPressed(controller, axisKeyCode)
            }
        }
        return true
    }

    private fun publishUiState() {
        val ctx = context ?: return
        val profile = currentProfile
        val bindingTypeEntries = resources.getStringArray(R.array.binding_type_entries)

        screenState =
            InputControlsScreenState(
                selectedProfileName = profile?.name,
                selectedProfileElementCount = profile?.elementCountFromFile ?: 0,
                selectedProfileCanReset = profile != null && manager.canResetProfile(profile),
                overlayOpacity = (preferences.getFloat("overlay_opacity", InputControlsView.DEFAULT_OVERLAY_OPACITY) * 100).toInt(),
                autoHideTouchOnController = preferences.getBoolean("auto_hide_touch_on_controller", true),
                gyroscopeEnabled = preferences.getBoolean("gyro_enabled", false),
                gyroscopeModeIndex = preferences.getInt("gyro_mode", 0),
                gyroOrientationEnabled = preferences.getBoolean("gyro_orientation_enabled", false),
                gyroscopeActivatorLabel = currentGyroActivatorLabel(),
                rightStickGyroEnabled = preferences.getBoolean("process_gyro_with_left_trigger", false),
                gyroMouseEnabled = preferences.getBoolean("mouse_gyro_enabled", false),
                gyroMouseScale = preferences.getFloat("gyro_mouse_scale", 50.0f).toInt(),
                gyroscopeExpanded = gyroscopeExpanded,
                gyroXSensitivity = (preferences.getFloat("gyro_x_sensitivity", 1.0f) * 100).toInt(),
                gyroYSensitivity = (preferences.getFloat("gyro_y_sensitivity", 1.0f) * 100).toInt(),
                gyroSmoothing = (preferences.getFloat("gyro_smoothing", 0.5f) * 100).toInt(),
                gyroDeadzone = (preferences.getFloat("gyro_deadzone", 0.05f) * 100).toInt(),
                invertGyroX = preferences.getBoolean("invert_gyro_x", false),
                invertGyroY = preferences.getBoolean("invert_gyro_y", false),
                selectedGestureProfileName = selectedGestureProfile().name,
                gestureEditorExpanded = gestureEditorExpanded,
                selectedGestureConfig = TouchGestureConfig.fromJson(selectedGestureProfile().configJson),
                controllerCards =
                    visibleControllers.map { controller ->
                        InputControllerCardState(
                            controllerId = controller.id,
                            name = controller.name,
                            bindingCount = controller.controllerBindingCount,
                            connected = steamPads.containsKey(controller.id) || controller.isConnected || isMergedJoyConConnected(controller),
                            expanded = profile != null && controller.id in expandedControllerIds,
                            showBindings = profile != null,
                            bindings =
                                if (profile != null && controller.id in expandedControllerIds) {
                                    buildBindingState(controller, editingBindings, bindingTypeEntries)
                                } else {
                                    emptyList()
                                },
                            reportRealIdentity = controller.isUseRealIdentity,
                            settingsExpanded = controller.id == controllerSettingsControllerId,
                            triggerTypeIndex =
                                when {
                                    !controller.isTriggerTypeExplicit -> 0
                                    controller.triggerType == ExternalController.TRIGGER_IS_BUTTON -> 1
                                    else -> 2
                                },
                            deadzoneLeftPercent = (controller.deadzoneLeft * 100).toInt(),
                            deadzoneRightPercent = (controller.deadzoneRight * 100).toInt(),
                            isSteamController = steamPads.containsKey(controller.id),
                            steamTrackpadModeIndex = controller.getSteamTrackpadMode(),
                            steamPaddleLabels =
                                (0 until SteamControllerBackend.PADDLE_COUNT).map { index ->
                                    controller.getSteamPaddleBinding(index).toString()
                                },
                            isJoyCon = isJoyConController(controller),
                            mergeJoyConEnabled = controller.isMergeJoyConEnabled,
                            hasGyro = controllerHasGyro(controller),
                            gyroEnabled = controller.isGyroEnabled,
                            gyroMouseEnabled = controller.isGyroMouseEnabled,
                            gyroMouseScale = controller.getGyroMouseScale(),
                            vibrationEnabled = controller.isVibrationEnabled,
                            batteryLevel = controller.getBatteryLevel(),
                        )
                    },
                dialog = dialogState,
            )
    }

    // Per-pad opt-in to reporting the real name/VID/PID instead of the Xbox 360 spoof.
    private fun setReportRealIdentity(
        controllerId: String,
        useRealIdentity: Boolean,
    ) {
        val controller = findVisibleController(controllerId) ?: return
        val activity = activity ?: return
        controller.setUseRealIdentity(useRealIdentity)
        controller.savePreferences(activity)
        lifecycleScope.launch(Dispatchers.IO) {
            launch(Dispatchers.Main) {
                publishUiState()
            }
        }
    }

    // Per-pad trigger type override, persisted in the .icp profile.
    // Index 0 = auto-detect, 1 = button, 2 = axis.
    private fun setControllerTriggerType(
        controllerId: String,
        triggerTypeIndex: Int,
    ) {
        val controller = findVisibleController(controllerId) ?: return
        when (triggerTypeIndex) {
            0 -> controller.resetTriggerType()
            1 -> controller.setTriggerType(ExternalController.TRIGGER_IS_BUTTON)
            else -> controller.setTriggerType(ExternalController.TRIGGER_IS_AXIS)
        }
        persistControllerSettings(controller)
        publishUiState()
    }

    // Per-pad stick deadzone override, persisted in the .icp profile (percent 0..100 -> 0f..1f).
    private fun setControllerDeadzone(
        controllerId: String,
        isLeftStick: Boolean,
        percent: Int,
    ) {
        val controller = findVisibleController(controllerId) ?: return
        val deadzone = percent.coerceIn(0, 100) / 100.0f
        if (isLeftStick) {
            controller.setDeadzoneLeft(deadzone)
        } else {
            controller.setDeadzoneRight(deadzone)
        }
        persistControllerSettings(controller)
        publishUiState()
    }

    // Per-pad auto-merge toggle for Joy-Cons, persisted in the .icp profile. When either half of
    // a pair has it disabled, WinHandler skips creating the merged virtual gamepad.
    private fun setControllerMergeJoyCon(
        controllerId: String,
        enabled: Boolean,
    ) {
        val controller = findVisibleController(controllerId) ?: return
        controller.setMergeJoyConEnabled(enabled)
        persistControllerSettings(controller)
        publishUiState()
    }

    // Per-pad built-in gyro toggle, persisted in the .icp profile. Independent from the global
    // phone/tablet gyro toggle so each controller decides whether its own IMU drives the aim.
    private fun setControllerGyroEnabled(
        controllerId: String,
        enabled: Boolean,
    ) {
        val controller = findVisibleController(controllerId) ?: return
        controller.setGyroEnabled(enabled)
        persistControllerSettings(controller)
        publishUiState()
    }

    // Per-pad experimental mouse-movement toggle: routes this controller's gyro to relative mouse
    // movement instead of the right stick. Persisted in the .icp profile like the other switches.
    private fun setControllerGyroMouseEnabled(
        controllerId: String,
        enabled: Boolean,
    ) {
        val controller = findVisibleController(controllerId) ?: return
        controller.setGyroMouseEnabled(enabled)
        persistControllerSettings(controller)
        publishUiState()
    }

    // Per-pad mouse scale for the experimental mouse-movement mode. Kept separate from the global
    // phone/tablet mouse scale so each controller tunes its own cursor speed.
    private fun setControllerGyroMouseScale(
        controllerId: String,
        value: Int,
    ) {
        val controller = findVisibleController(controllerId) ?: return
        controller.setGyroMouseScale(value)
        persistControllerSettings(controller)
        publishUiState()
    }

    // Per-pad vibration toggle, persisted in the .icp profile. When disabled the controller
    // ignores rumble commands from the game.
    private fun setControllerVibration(
        controllerId: String,
        enabled: Boolean,
    ) {
        val controller = findVisibleController(controllerId) ?: return
        controller.setVibrationEnabled(enabled)
        persistControllerSettings(controller)
        publishUiState()
    }

    // Writes the controller's current trigger/Steam settings into the active .icp profile,
    // the same persistence path used by controller bindings.
    private fun persistControllerSettings(controller: ExternalController) {
        val profile = currentProfile ?: return
        profile.putController(controller)
        lifecycleScope.launch(Dispatchers.IO) { profile.save() }
    }

    private fun buildBindingState(
        controller: ExternalController,
        bindings: List<ExternalControllerBinding>,
        bindingTypeEntries: Array<String>,
    ): List<InputControllerBindingState> =
        buildList {
            for (binding in bindings) {
                val rawLabel = binding.toString()
                val isPlayStation =
                    controller.deviceId >= 0 && ControllerHelper.isPlayStationControllerById(controller.deviceId)
                add(
                    InputControllerBindingState(
                        keyCode = binding.keyCodeForAxis,
                        label =
                            if (isPlayStation) {
                                ExternalControllerBinding.getPlayStationLabel(rawLabel)
                            } else {
                                rawLabel
                            },
                        typeLabel = bindingTypeEntries[bindingTypeIndex(binding)],
                        bindingLabel = binding.binding.toString(),
                        note = binding.note,
                    ),
                )
            }
        }

    private fun refreshVisibleControllers() {
        val activeId = activeBindingController?.id
        visibleControllers.clear()

        val liveControllers = ExternalController.getControllers()
            .filterNot { steamPads.isNotEmpty() && android.view.InputDevice.getDevice(it.deviceId)?.vendorId == SteamControllerBackend.VALVE_VENDOR_ID }
            .plus(steamPads.values)
            .toMutableList()
        // Merged Joy-Con pads are virtual (no real InputDevice); expose one per connected pair so
        // its bindings can be edited and tested like a regular controller.
        liveControllers.addAll(JoyConPairResolver.mergedControllers())
        // Prefs still supply the base defaults (auto-detected trigger, legacy global Steam).
        liveControllers.forEach { controller -> controller.loadPreferences(activity) }

        val profile = currentProfile
        if (profile != null) {
            val profileControllers = profile.loadControllers()

            for (pController in profileControllers) {
                val liveMatch = liveControllers.find { it.id == pController.id }
                if (liveMatch != null) {
                    for (i in 0 until pController.controllerBindingCount) {
                        liveMatch.addControllerBinding(pController.getControllerBindingAt(i))
                    }
                    liveMatch.setUseRealIdentity(pController.isUseRealIdentity())
                    liveMatch.applyProfileConfig(pController)
                    visibleControllers.add(liveMatch)
                } else {
                    visibleControllers.add(pController)
                }
            }

            var added = false
            for (controller in liveControllers) {
                if (visibleControllers.none { it.id == controller.id }) {
                    // Newly connected controller: persist its current (default) settings so
                    // trigger/Steam values round-trip through the .icp profile like bindings.
                    profile.putController(controller)
                    visibleControllers.add(controller)
                    added = true
                }
            }
            if (added) {
                lifecycleScope.launch(Dispatchers.IO) { profile.save() }
            }
        } else {
            visibleControllers.addAll(liveControllers)
        }

        activeBindingController =
            activeId?.let { id ->
                visibleControllers.firstOrNull { it.id == id }
            }
        if (activeBindingController == null) {
            stopControllerInputCapture()
        }
    }

    private fun persistSelectedProfileId() {
        preferences.edit().putInt(PREF_SELECTED_PROFILE_ID, currentProfile?.id ?: 0).apply()
    }

    private fun setOverlayOpacity(value: Int) {
        preferences.edit().putFloat("overlay_opacity", value / 100.0f).apply()
        publishUiState()
    }

    private fun setFloatPreference(
        key: String,
        value: Int,
    ) {
        preferences.edit().putFloat(key, value / 100.0f).apply()
        publishUiState()
    }

    private fun showProfilePicker() {
        val profiles = manager.profiles
        if (profiles.isEmpty()) {
            WinToast.show(requireContext(), R.string.input_controls_editor_no_profile_found)
            return
        }

        val names = profiles.map { it.name }.toTypedArray()
        val checkedIndex = profiles.indexOfFirst { it.id == currentProfile?.id }.let { if (it >= 0) it else 0 }
        showChoiceDialog(
            title = getString(R.string.input_controls_editor_select_profile),
            items = names,
            checkedIndex = checkedIndex,
        ) { which ->
            currentProfile = profiles[which]
            persistSelectedProfileId()
            expandedControllerIds.clear()
            stopControllerInputCapture()
            refreshVisibleControllers()
            publishUiState()
        }
    }

    private fun selectProfile(profile: ControlsProfile) {
        currentProfile = profile
        persistSelectedProfileId()
        expandedControllerIds.clear()
        stopControllerInputCapture()
        refreshVisibleControllers()
        publishUiState()
    }

    private fun createProfileNamed(name: String) {
        currentProfile = manager.createProfile(name)
        persistSelectedProfileId()
        refreshVisibleControllers()
        publishUiState()
    }

    private fun identifyController() {
        val deviceId = ControllerTestBus.currentDeviceId()
        if (deviceId <= SteamControllerBackend.DEVICE_ID_BASE && deviceId != Int.MIN_VALUE) {
            val host = activity
            if (host is UnifiedActivity) host.identifySteamInput(deviceId)
            else steamBackend?.rumble(deviceId, 0xFFFF, 0xFFFF, 320)
            return
        }
        val device = android.view.InputDevice.getDevice(deviceId) ?: return
        if (JoyCon.isJoyCon(device)) {
            ControllerTestBus.vibrateDevice(device, -1)
            return
        }
        val vibrator = device.vibrator ?: return
        if (!vibrator.hasVibrator()) return
        vibrator.vibrate(
            android.os.VibrationEffect.createOneShot(320L, android.os.VibrationEffect.DEFAULT_AMPLITUDE),
        )
    }

    private fun rumbleTest(motorIndex: Int) {
        val deviceId = ControllerTestBus.currentDeviceId()
        if (deviceId == Int.MIN_VALUE) return

        if (deviceId <= SteamControllerBackend.DEVICE_ID_BASE) {
            val host = activity
            if (host is UnifiedActivity) host.identifySteamInput(deviceId)
            else steamBackend?.rumble(deviceId, 0xFFFF, 0xFFFF, 600)
            return
        }

        // A merged Joy-Con pad has no real InputDevice; pulse the physical halves instead. The two
        // test motors map to the left and right Joy-Con respectively.
        if (JoyConPairResolver.isMergedDeviceId(deviceId)) {
            val left = android.view.InputDevice.getDevice(testMergedJoyConLeftId)
            val right = android.view.InputDevice.getDevice(testMergedJoyConRightId)
            when {
                motorIndex < 0 -> {
                    ControllerTestBus.vibrateDevice(left, -1)
                    ControllerTestBus.vibrateDevice(right, -1)
                }
                motorIndex == 0 -> ControllerTestBus.vibrateDevice(left, -1)
                motorIndex == 1 -> ControllerTestBus.vibrateDevice(right, -1)
            }
            return
        }

        ControllerTestBus.vibrateDevice(android.view.InputDevice.getDevice(deviceId), motorIndex)
    }

    private fun prepareTestController(device: android.view.InputDevice?) {
        if (device == null) return
        if (testController.deviceId != device.id) {
            testController.state.clear()
            testController.setDeviceId(device.id)
            testController.id = device.descriptor
            testController.name = device.name
            testController.triggerType = ExternalController.TRIGGER_IS_BOTH
            testGuideDown = false
        }
    }

    // The test dialog is targeting a merged (virtual) Joy-Con pad rather than a physical device.
    private fun isTestingMergedJoyCon(): Boolean =
        testTargetDeviceId != Int.MIN_VALUE && JoyConPairResolver.isMergedDeviceId(testTargetDeviceId)

    // Whether an input event belongs to the currently tested target. For merged pads the event is
    // delivered by one of the two physical Joy-Cons, so both sides match the virtual target.
    private fun testEventMatches(deviceId: Int): Boolean {
        if (testTargetDeviceId == Int.MIN_VALUE) return true
        if (deviceId == testTargetDeviceId) return true
        return isTestingMergedJoyCon() &&
            (deviceId == testMergedJoyConLeftId || deviceId == testMergedJoyConRightId)
    }

    // Whether an event device belongs to the controller being rebound. Merged Joy-Con pads accept
    // events from either of their two physical Joy-Cons, so both sides match the virtual controller.
    private fun eventMatchesController(controller: ExternalController, deviceId: Int): Boolean {
        if (controller.deviceId == deviceId) return true
        if (JoyConPairResolver.isMergedDeviceId(controller.deviceId)) {
            val ids = JoyConPairResolver.deviceIdsForDescriptor(controller.id) ?: return false
            return ids[0] == deviceId || ids[1] == deviceId
        }
        return false
    }

    // Number of rumble motors exposed by the two physical halves of the tested merged Joy-Con pair.
    private fun mergedJoyConMotorCount(): Int {
        val left = android.view.InputDevice.getDevice(testMergedJoyConLeftId)
        val right = android.view.InputDevice.getDevice(testMergedJoyConRightId)
        return ControllerTestBus.vibratorMotorCount(left) + ControllerTestBus.vibratorMotorCount(right)
    }

    private fun publishMergedTestController(guideDown: Boolean, clearState: Boolean) {
        if (clearState) testController.state.clear()
        val motorCount = mergedJoyConMotorCount()
        ControllerTestBus.publish(
            testController,
            null,
            guideDown,
            hasVibrator = motorCount > 0,
            vibratorCount = motorCount,
            isJoyCon = true,
            gyroSourceDeviceId = testMergedJoyConRightId,
        )
    }

    private fun publishTestControllerCapabilities() {
        if (testTargetDeviceId == Int.MIN_VALUE) return
        if (JoyConPairResolver.isMergedDeviceId(testTargetDeviceId)) {
            publishMergedTestController(false, clearState = true)
            return
        }
        val device = android.view.InputDevice.getDevice(testTargetDeviceId) ?: return
        if (!ExternalController.isGameController(device)) return
        prepareTestController(device)
        testController.state.clear()
        ControllerTestBus.publish(testController, device, false)
    }

    private var sharedSteamListener: SteamControllerBackend.Listener? = null

    private fun startSteamBackend() {
        val host = activity ?: return
        if (steamBackend != null || sharedSteamListener != null) return
        val listener = object : SteamControllerBackend.Listener {
            override fun onSteamPadConnected(pad: ExternalController) {
                steamPads[pad.id] = pad
                refreshVisibleControllers()
                publishUiState()
            }

            override fun onSteamPadDisconnected(pad: ExternalController) {
                steamPads.remove(pad.id)
                ControllerTestBus.disconnect(pad.deviceId)
                refreshVisibleControllers()
                publishUiState()
            }

            override fun onSteamPadState(pad: ExternalController, guideDown: Boolean, quickAccessDown: Boolean, pressedKeyCodes: IntArray) {
                ControllerTestBus.publishSteamPad(pad, guideDown, quickAccessDown)
                if (showControllerTest) return
                val controller = activeBindingController?.takeIf { it.id == pad.id } ?: return
                pressedKeyCodes.forEach { onControllerButtonPressed(controller, it) }
                if (pad.state.triggerL > 0.5f) onControllerButtonPressed(controller, KeyEvent.KEYCODE_BUTTON_L2)
                if (pad.state.triggerR > 0.5f) onControllerButtonPressed(controller, KeyEvent.KEYCODE_BUTTON_R2)
                val axes = intArrayOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ, MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y)
                val values = floatArrayOf(pad.state.thumbLX, pad.state.thumbLY, pad.state.thumbRX, pad.state.thumbRY, pad.state.getDPadX().toFloat(), pad.state.getDPadY().toFloat())
                axes.indices.filter { kotlin.math.abs(values[it]) > ControlElement.STICK_DEAD_ZONE }.forEach {
                    onControllerButtonPressed(controller, ExternalControllerBinding.getKeyCodeForAxis(axes[it], Mathf.sign(values[it])))
                }
            }

            override fun onSteamPadGyro(pad: ExternalController, x: Float, y: Float, z: Float, timestampNanos: Long) {
                ControllerTestBus.publishSteamGyro(pad, x, y, z)
            }

            override fun onSteamPadBinding(binding: Binding, down: Boolean) = Unit
            override fun onSteamPadMouseMove(dx: Int, dy: Int) = Unit
            override fun onSteamPadMouseButton(secondary: Boolean, down: Boolean) = Unit
        }
        if (host is UnifiedActivity) {
            sharedSteamListener = listener
            host.attachSteamInputSettings(listener) { showControllerTest || activeBindingController != null }
            return
        }
        val backend = SteamControllerBackend(host, SteamControllerBackend.TRACKPAD_MOUSE_OFF, null, listener)
        if (backend.start()) steamBackend = backend
    }

    private fun publishSteamState() {
        val host = activity
        if (host is UnifiedActivity) host.publishSteamInputState()
        else steamBackend?.publishCurrentState()
    }

    private fun stopSteamBackend() {
        sharedSteamListener?.let { listener ->
            (activity as? UnifiedActivity)?.detachSteamInputSettings(listener)
        }
        sharedSteamListener = null
        steamBackend?.stop()
        steamBackend = null
    }

    private fun restartSteamBackend() {
        val host = activity
        if (host is UnifiedActivity) {
            host.restartSteamInput()
            if (isResumed) startSteamBackend()
        } else {
            stopSteamBackend()
            if (isResumed) startSteamBackend()
        }
    }

    private fun requestSteamBluetoothPermission() {
        if (bluetoothPermissionPrompted) return
        bluetoothPermissionPrompted = true
        if (android.os.Build.VERSION.SDK_INT < 31) return
        if (SteamControllerBackend.hasBluetoothPermission(requireContext())) return
        bluetoothPermission.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
    }

    private fun setSteamTrackpadMode(
        controllerId: String,
        mode: Int,
    ) {
        val controller = findVisibleController(controllerId) ?: return
        controller.setSteamTrackpadMode(mode)
        persistControllerSettings(controller)
        publishSteamState()
        publishUiState()
    }

    private fun pickSteamPaddleBinding(
        controllerId: String,
        index: Int,
    ) {
        val controller = findVisibleController(controllerId) ?: return
        val values = steamPaddleBindingValues()
        val labels = values.map { it.toString() }.toTypedArray()
        val current = controller.getSteamPaddleBinding(index)
        val checked = values.indexOf(current).let { if (it >= 0) it else 0 }
        showChoiceDialog(
            title = getString(R.string.steam_controller_extra_buttons),
            items = labels,
            checkedIndex = checked,
        ) { which ->
            controller.setSteamPaddleBinding(index, values[which])
            persistControllerSettings(controller)
            publishUiState()
        }
    }

    private fun steamPaddleBindingValues(): List<Binding> =
        buildList {
            add(Binding.NONE)
            addAll(Binding.gamepadBindingValues().filterNot { it.name.contains("_THUMB_") })
            addAll(Binding.keyboardBindingValues())
            addAll(Binding.mouseBindingValues())
        }.distinct()

    private fun openControlsEditor() {
        val profile = currentProfile
        if (profile != null) {
            startActivity(
                Intent(requireContext(), ControlsEditorActivity::class.java).apply {
                    putExtra("profile_id", profile.id)
                },
            )
        } else {
            WinToast.show(requireContext(), R.string.input_controls_editor_no_profile_selected)
        }
    }

    private fun addProfile() {
        showPromptDialog(
            title = getString(R.string.input_controls_editor_profile_name),
            initialValue = "",
            confirmLabel = getString(R.string.common_ui_ok),
        ) { name ->
            currentProfile = manager.createProfile(name)
            persistSelectedProfileId()
            refreshVisibleControllers()
            publishUiState()
        }
    }

    private fun editProfile() {
        val profile = currentProfile
        if (profile != null) {
            showPromptDialog(
                title = getString(R.string.input_controls_editor_profile_name),
                initialValue = profile.name,
                confirmLabel = getString(R.string.common_ui_ok),
            ) { name ->
                profile.name = name
                profile.save()
                publishUiState()
            }
        } else {
            WinToast.show(requireContext(), R.string.input_controls_editor_no_profile_selected)
        }
    }

    private fun duplicateProfile() {
        val profile = currentProfile
        if (profile != null) {
            showConfirmDialog(
                message = getString(R.string.input_controls_editor_confirm_duplicate_profile),
                confirmLabel = getString(R.string.common_ui_duplicate),
                tone = InputDialogTone.Accent,
            ) {
                currentProfile = manager.duplicateProfile(profile)
                persistSelectedProfileId()
                expandedControllerIds.clear()
                stopControllerInputCapture()
                refreshVisibleControllers()
                publishUiState()
            }
        } else {
            WinToast.show(requireContext(), R.string.input_controls_editor_no_profile_selected)
        }
    }

    private fun resetProfile() {
        val profile = currentProfile
        if (profile == null) {
            WinToast.show(requireContext(), R.string.input_controls_editor_no_profile_selected)
            return
        }
        if (!manager.canResetProfile(profile)) {
            WinToast.show(requireContext(), R.string.input_controls_editor_reset_unavailable)
            return
        }
        showConfirmDialog(
            message = getString(R.string.input_controls_editor_confirm_reset_profile),
            confirmLabel = getString(R.string.common_ui_reset),
            tone = InputDialogTone.Danger,
        ) {
            currentProfile = manager.resetProfile(profile)
            persistSelectedProfileId()
            expandedControllerIds.clear()
            stopControllerInputCapture()
            refreshVisibleControllers()
            publishUiState()
            WinToast.show(requireContext(), R.string.input_controls_editor_profile_reset)
        }
    }

    private fun removeProfile() {
        val profile = currentProfile
        if (profile != null) {
            showConfirmDialog(
                message = getString(R.string.input_controls_editor_confirm_remove_profile),
                confirmLabel = getString(R.string.common_ui_remove),
                tone = InputDialogTone.Danger,
            ) {
                manager.removeProfile(profile)
                currentProfile = null
                persistSelectedProfileId()
                expandedControllerIds.clear()
                stopControllerInputCapture()
                refreshVisibleControllers()
                publishUiState()
            }
        } else {
            WinToast.show(requireContext(), R.string.input_controls_editor_no_profile_selected)
        }
    }

    private fun promptImportProfile() {
        val activity = activity ?: return
        DirectoryPickerDialog.showFile(
            activity = activity,
            title = getString(R.string.input_controls_editor_import_profile),
            allowedExtensions = setOf("icp"),
        ) { path ->
            if (!isAdded) return@showFile
            importProfileFromJson(FileUtils.readString(File(path)))
        }
    }

    private fun importProfileFromJson(jsonString: String?) {
        try {
            if (jsonString.isNullOrBlank()) {
                WinToast.show(
                    requireContext(),
                    getString(R.string.input_controls_editor_unable_to_import) + ": Empty file",
                )
                return
            }

            val imported =
                runCatching {
                    manager.importProfile(JSONObject(jsonString))
                }.getOrNull()

            if (imported != null) {
                currentProfile = imported
                persistSelectedProfileId()
                refreshVisibleControllers()
                publishUiState()
            } else {
                manager.loadProfiles(false)
                refreshVisibleControllers()
                publishUiState()
                WinToast.show(
                    requireContext(),
                    getString(R.string.input_controls_editor_unable_to_import) + ": Invalid profile data",
                )
            }
        } catch (e: Exception) {
            WinToast.show(
                requireContext(),
                getString(R.string.input_controls_editor_unable_to_import) + ": " + e.message,
            )
        }
    }

    private fun exportProfile() {
        val profile = currentProfile
        if (profile != null) {
            val exportedFile = manager.exportProfile(profile)
            if (exportedFile != null) {
                WinToast.show(
                    requireContext(),
                    getString(R.string.input_controls_editor_profile_exported_to) + " " + exportedFile.path,
                )
            }
        } else {
            WinToast.show(requireContext(), R.string.input_controls_editor_no_profile_selected)
        }
    }

    private fun selectedGestureProfile() =
        gestureProfileManager.getProfile(selectedGestureProfileId)
            ?: gestureProfileManager.profiles.firstOrNull()
            ?: gestureProfileManager.defaultProfile

    private fun showGestureProfilePicker() {
        val profiles =
            gestureProfileManager.profiles.ifEmpty { listOf(gestureProfileManager.defaultProfile) }
        val names = profiles.map { it.name }.toTypedArray()
        val current = selectedGestureProfile().id
        val checkedIndex = profiles.indexOfFirst { it.id == current }.let { if (it >= 0) it else 0 }
        showChoiceDialog(
            title = getString(R.string.input_controls_editor_select_profile),
            items = names,
            checkedIndex = checkedIndex,
        ) { which ->
            selectedGestureProfileId = profiles[which].id
            publishUiState()
        }
    }

    private fun toggleGestureEditor() {
        gestureEditorExpanded = !gestureEditorExpanded
        publishUiState()
    }

    private fun saveSelectedGestureConfig(config: TouchGestureConfig) {
        val profile = selectedGestureProfile()
        profile.configJson = config.toJson()
        gestureProfileManager.saveProfile(profile)
        selectedGestureProfileId = profile.id
        publishUiState()
    }

    private fun addGestureProfile() {
        showPromptDialog(
            title = getString(R.string.input_controls_editor_profile_name),
            initialValue = "",
            confirmLabel = getString(R.string.common_ui_ok),
        ) { name ->
            val profile = gestureProfileManager.createProfile(name)
            selectedGestureProfileId = profile.id
            gestureEditorExpanded = true
            publishUiState()
        }
    }

    private fun renameSelectedGestureProfile() {
        val profile = selectedGestureProfile()
        showPromptDialog(
            title = getString(R.string.input_controls_editor_profile_name),
            initialValue = profile.name,
            confirmLabel = getString(R.string.common_ui_ok),
        ) { name ->
            gestureProfileManager.renameProfile(profile, name)
            publishUiState()
        }
    }

    private fun duplicateSelectedGestureProfile() {
        val duplicate = gestureProfileManager.duplicateProfile(selectedGestureProfile())
        selectedGestureProfileId = duplicate.id
        publishUiState()
    }

    private fun removeSelectedGestureProfile() {
        val profile = selectedGestureProfile()
        showConfirmDialog(
            message = getString(R.string.input_controls_editor_confirm_remove_profile),
            confirmLabel = getString(R.string.common_ui_remove),
            tone = InputDialogTone.Danger,
        ) {
            gestureProfileManager.removeProfile(profile)
            selectedGestureProfileId = gestureProfileManager.profiles.firstOrNull()?.id ?: -1
            publishUiState()
        }
    }

    private fun promptImportGestureProfile() {
        val activity = activity ?: return
        DirectoryPickerDialog.showFile(
            activity = activity,
            title = getString(R.string.gesture_profile_import),
            allowedExtensions = setOf("gcp"),
        ) { path ->
            if (!isAdded) return@showFile
            importGestureProfileFromJson(FileUtils.readString(File(path)))
        }
    }

    private fun importGestureProfileFromJson(jsonString: String?) {
        try {
            if (jsonString.isNullOrBlank()) {
                WinToast.show(
                    requireContext(),
                    getString(R.string.input_controls_editor_unable_to_import) + ": Empty file",
                )
                return
            }
            val imported =
                runCatching {
                    gestureProfileManager.importProfile(JSONObject(jsonString))
                }.getOrNull()
            if (imported != null) {
                selectedGestureProfileId = imported.id
                publishUiState()
            } else {
                publishUiState()
                WinToast.show(
                    requireContext(),
                    getString(R.string.input_controls_editor_unable_to_import) + ": Invalid profile data",
                )
            }
        } catch (e: Exception) {
            WinToast.show(
                requireContext(),
                getString(R.string.input_controls_editor_unable_to_import) + ": " + e.message,
            )
        }
    }

    private fun exportSelectedGestureProfile() {
        val profile = selectedGestureProfile()
        val exportedFile = gestureProfileManager.exportProfile(profile)
        if (exportedFile != null) {
            WinToast.show(
                requireContext(),
                getString(R.string.input_controls_editor_profile_exported_to) + " " + exportedFile.path,
            )
        }
    }

    private fun currentGyroActivatorLabel(): String {
        if (preferences.getBoolean("mouse_gyro_enabled", false)) {
            return WinHandler.getGyroMouseActivator(preferences).toString()
        }
        val names = resources.getStringArray(R.array.button_options)
        val keycodes = resources.getIntArray(R.array.button_keycodes)
        val currentKeycode = preferences.getInt("gyro_trigger_button", KeyEvent.KEYCODE_BUTTON_L1)
        val index = keycodes.indexOf(currentKeycode)
        return names.getOrElse(index.takeIf { it >= 0 } ?: 6) { names[0] }
    }

    private fun showActivatorPicker() {
        if (preferences.getBoolean("mouse_gyro_enabled", false)) {
            showMouseGyroActivatorPicker()
            return
        }
        val names = resources.getStringArray(R.array.button_options)
        val keycodes = resources.getIntArray(R.array.button_keycodes)
        val currentKeycode = preferences.getInt("gyro_trigger_button", KeyEvent.KEYCODE_BUTTON_L1)
        val checkedIndex = keycodes.indexOf(currentKeycode).let { if (it >= 0) it else 6 }
        showSingleChoiceDialog(
            title = getString(R.string.session_gyroscope_activator_button),
            items = names,
            checkedIndex = checkedIndex,
        ) { which ->
            preferences.edit().putInt("gyro_trigger_button", keycodes[which]).apply()
            publishUiState()
        }
    }

    private fun showMouseGyroActivatorPicker() {
        val bindings = Binding.activatorBindingValues()
        val current = WinHandler.getGyroMouseActivator(preferences)
        showSingleChoiceDialog(
            title = getString(R.string.session_gyroscope_activator_button),
            items = bindings.map { it.toString() }.toTypedArray(),
            checkedIndex = bindings.indexOf(current).coerceAtLeast(0),
        ) { which ->
            preferences.edit().putString("gyro_mouse_trigger_binding", bindings[which].name).apply()
            publishUiState()
        }
    }

    private fun attachGyroPreview(view: InputControlsView) {
        if (gyroPreviewView === view) return
        gyroPreviewView = view
        view.setEditMode(false)
        view.post {
            if (gyroPreviewView !== view) return@post
            if (view.stickElement == null) {
                val centerX = view.width / 2f
                val centerY = view.height / 2f
                view.initializeStickElement(centerX, centerY, 1.5f)
                view.stickElement?.setType(ControlElement.Type.STICK)
                view.invalidate()
            }
            if (gyroscopeExpanded) startGyroSensor()
        }
    }

    private fun detachGyroPreview() {
        stopGyroSensor()
        gyroPreviewView = null
    }

    private fun startGyroSensor() {
        stopGyroSensor()
        val preview = gyroPreviewView ?: return
        val sensorManager = requireContext().getSystemService(Activity.SENSOR_SERVICE) as SensorManager
        val gyroscopeSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return

        val smoothGyroX = floatArrayOf(0f)
        val smoothGyroY = floatArrayOf(0f)

        val listener =
            object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val smoothingFactor = preferences.getFloat("gyro_smoothing", 0.5f)
                    val gyroDeadzone = preferences.getFloat("gyro_deadzone", 0.05f)
                    val invertGyroX = preferences.getBoolean("invert_gyro_x", false)
                    val invertGyroY = preferences.getBoolean("invert_gyro_y", false)
                    val gyroSensitivityX = preferences.getFloat("gyro_x_sensitivity", 1.0f)
                    val gyroSensitivityY = preferences.getFloat("gyro_y_sensitivity", 1.0f)
                    var rawGyroX = event.values[0]
                    var rawGyroY = event.values[1]

                    if (kotlin.math.abs(rawGyroX) < gyroDeadzone) rawGyroX = 0f
                    if (kotlin.math.abs(rawGyroY) < gyroDeadzone) rawGyroY = 0f
                    if (invertGyroX) rawGyroX = -rawGyroX
                    if (invertGyroY) rawGyroY = -rawGyroY

                    rawGyroX *= gyroSensitivityX
                    rawGyroY *= gyroSensitivityY
                    smoothGyroX[0] = smoothGyroX[0] * smoothingFactor + rawGyroX * (1 - smoothingFactor)
                    smoothGyroY[0] = smoothGyroY[0] * smoothingFactor + rawGyroY * (1 - smoothingFactor)

                    val stickElement = preview.stickElement ?: return
                    val stickCenterX = stickElement.x
                    val stickCenterY = stickElement.y
                    val stickRadius = 100

                    var newX = stickElement.currentPosition.x + smoothGyroX[0]
                    var newY = stickElement.currentPosition.y + smoothGyroY[0]

                    val deltaX = newX - stickCenterX
                    val deltaY = newY - stickCenterY
                    val distance = kotlin.math.sqrt((deltaX * deltaX + deltaY * deltaY).toDouble()).toFloat()
                    if (distance > stickRadius) {
                        val scaleFactor = stickRadius / distance
                        newX = stickCenterX + deltaX * scaleFactor
                        newY = stickCenterY + deltaY * scaleFactor
                    }

                    preview.updateStickPosition(newX, newY)
                    preview.invalidate()
                }

                override fun onAccuracyChanged(
                    sensor: Sensor,
                    accuracy: Int,
                ) = Unit
            }

        sensorManager.registerListener(listener, gyroscopeSensor, SensorManager.SENSOR_DELAY_GAME)
        gyroSensorManager = sensorManager
        gyroListener = listener
    }

    private fun stopGyroSensor() {
        gyroListener?.let { listener ->
            gyroSensorManager?.unregisterListener(listener)
        }
        gyroListener = null
        gyroSensorManager = null
    }

    private fun toggleControllerExpanded(controllerId: String) {
        val profile = currentProfile
        if (profile == null) {
            WinToast.show(requireContext(), R.string.input_controls_editor_no_profile_selected)
            return
        }

        val controller = findVisibleController(controllerId) ?: return
        if (controllerId in expandedControllerIds) {
            expandedControllerIds.remove(controllerId)
            editingBindings.clear()
            if (activeBindingController?.id == controllerId) stopControllerInputCapture()
        } else {
            expandedControllerIds.clear()
            stopControllerInputCapture()
            expandedControllerIds.add(controllerId)
            profile.putController(controller)
            startControllerInputCapture(controller)
            editingBindings.clear()
            for (index in 0 until controller.controllerBindingCount) {
                val binding = controller.getControllerBindingAt(index)
                editingBindings.add(
                    ExternalControllerBinding().apply {
                        setKeyCode(binding.getKeyCodeForAxis())
                        setBinding(binding.getBinding())
                        setNote(binding.getNote())
                    },
                )
            }
        }
        publishUiState()
    }

    private fun commitControllerBindings(controllerId: String) {
        val profile = currentProfile ?: return
        val controller = findVisibleController(controllerId) ?: return
        if (controllerId !in expandedControllerIds) return

        controller.clearControllerBindings()
        for (binding in editingBindings) {
            controller.addControllerBinding(binding)
        }
        profile.putController(controller)

        expandedControllerIds.remove(controllerId)
        if (activeBindingController?.id == controllerId) stopControllerInputCapture()
        editingBindings.clear()

        lifecycleScope.launch(Dispatchers.IO) {
            profile.save()
            launch(Dispatchers.Main) {
                publishUiState()
            }
        }
    }

    private fun removeController(controllerId: String) {
        val profile = currentProfile ?: return
        val controller = findVisibleController(controllerId) ?: return
        ContentDialog.confirm(requireContext(), R.string.session_gamepad_confirm_remove_controller) {
            expandedControllerIds.remove(controllerId)
            if (activeBindingController?.id == controllerId) stopControllerInputCapture()
            profile.removeController(controller)
            lifecycleScope.launch(Dispatchers.IO) {
                profile.save()
                launch(Dispatchers.Main) {
                    refreshVisibleControllers()
                    publishUiState()
                }
            }
        }
    }

    private fun startControllerInputCapture(controller: ExternalController) {
        activeBindingController = controller
        activeBindingL2WasPressed = false
        activeBindingR2WasPressed = false
    }

    private fun stopControllerInputCapture() {
        activeBindingController = null
        activeBindingL2WasPressed = false
        activeBindingR2WasPressed = false
    }

    private fun onControllerButtonPressed(
        controller: ExternalController,
        keyCode: Int,
    ) {
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) return
        if (controller.id !in expandedControllerIds) return

        val existing = editingBindings.firstOrNull { it.keyCodeForAxis == keyCode }
        if (existing == null) {
            editingBindings.add(
                ExternalControllerBinding().apply {
                    setKeyCode(keyCode)
                    setBinding(Binding.NONE)
                },
            )
            publishUiState()
        }
    }

    private fun updateBindingNote(
        controllerId: String,
        keyCode: Int,
        note: String,
    ) {
        val binding = findEditingBinding(controllerId, keyCode) ?: return
        if (binding.note == note) return
        binding.note = note
    }

    private fun commitBindingNote(
        controllerId: String,
        keyCode: Int,
    ) {
        findEditingBinding(controllerId, keyCode) ?: return
    }

    private fun showBindingTypePicker(
        controllerId: String,
        keyCode: Int,
    ) {
        val binding = findEditingBinding(controllerId, keyCode) ?: return
        val entries = resources.getStringArray(R.array.binding_type_entries)
        showSingleChoiceDialog(
            title = getString(R.string.input_controls_editor_type),
            items = entries,
            checkedIndex = bindingTypeIndex(binding),
        ) { which ->
            binding.binding =
                when (which) {
                    0 -> Binding.keyboardBindingValues().getOrNull(1) ?: Binding.NONE
                    1 -> Binding.mouseBindingValues().getOrNull(1) ?: Binding.NONE
                    2 -> Binding.gamepadBindingValues().getOrNull(1) ?: Binding.NONE
                    else -> Binding.NONE
                }
            publishUiState()
        }
    }

    private fun showBindingValuePicker(
        controllerId: String,
        keyCode: Int,
    ) {
        val binding = findEditingBinding(controllerId, keyCode) ?: return
        val entries =
            when {
                binding.binding.isKeyboard -> Binding.keyboardBindingLabels()
                binding.binding.isMouse -> Binding.mouseBindingLabels()
                binding.binding.isGamepad -> Binding.gamepadBindingLabels()
                else -> Binding.keyboardBindingLabels()
            }
        val values =
            when {
                binding.binding.isKeyboard -> Binding.keyboardBindingValues()
                binding.binding.isMouse -> Binding.mouseBindingValues()
                binding.binding.isGamepad -> Binding.gamepadBindingValues()
                else -> Binding.keyboardBindingValues()
            }
        val checkedIndex = values.indexOfFirst { it == binding.binding }.let { if (it >= 0) it else 0 }
        showSingleChoiceDialog(
            title = getString(R.string.input_controls_editor_binding),
            items = entries,
            checkedIndex = checkedIndex,
        ) { which ->
            binding.binding = values[which]
            publishUiState()
        }
    }

    private fun removeBinding(
        controllerId: String,
        keyCode: Int,
    ) {
        val binding = findEditingBinding(controllerId, keyCode) ?: return
        editingBindings.remove(binding)
        publishUiState()
    }

    private fun findVisibleController(controllerId: String): ExternalController? = visibleControllers.firstOrNull { it.id == controllerId }

    // The merge toggle lives on the physical Joy-Con halves: each half decides whether it may be
    // auto-merged, and a pair only merges when both halves still allow it. The virtual merged pad
    // is the result of that decision, so it does not carry its own toggle.
    private fun isJoyConController(controller: ExternalController): Boolean {
        val device = android.view.InputDevice.getDevice(controller.deviceId) ?: return false
        return JoyCon.side(device) != JoyCon.SIDE_NONE
    }

    // A merged Joy-Con is only "connected" while both physical halves are still online AND both
    // halves still allow auto-merge in the active profile. Once either half disconnects, or its
    // merge toggle is turned off, the virtual pad must no longer read as connected.
    private fun isMergedJoyConConnected(controller: ExternalController): Boolean {
        if (!controller.id.startsWith(JoyConPairResolver.PAIR_ID_PREFIX)) return false
        val ids = JoyConPairResolver.deviceIdsForDescriptor(controller.id) ?: return false
        if (android.view.InputDevice.getDevice(ids[0]) == null ||
            android.view.InputDevice.getDevice(ids[1]) == null
        ) return false
        val profile = currentProfile ?: return true
        val left = profile.getController(ids[0])
        val right = profile.getController(ids[1])
        if ((left != null && !left.isMergeJoyConEnabled) ||
            (right != null && !right.isMergeJoyConEnabled)
        ) return false
        return true
    }

    // Whether a per-controller gyro switch should be shown. A merged Joy-Con is virtual but still
    // exposes gyro through its right half, so it is considered gyro-capable here.
    private fun controllerHasGyro(controller: ExternalController): Boolean {
        if (controller.steamHasGyro) return true
        if (JoyConPairResolver.isMergedDeviceId(controller.deviceId)) return true
        val device = android.view.InputDevice.getDevice(controller.deviceId) ?: return false
        val side = JoyCon.side(device)
        if (side != JoyCon.SIDE_NONE) return true
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return false
        return try {
            device.sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
        } catch (e: Exception) {
            false
        }
    }

    private fun findEditingBinding(
        controllerId: String,
        keyCode: Int,
    ): ExternalControllerBinding? {
        if (controllerId !in expandedControllerIds) return null
        return editingBindings.firstOrNull { it.keyCodeForAxis == keyCode }
    }

    private fun bindingTypeIndex(binding: ExternalControllerBinding): Int =
        when {
            binding.binding.isKeyboard -> 0
            binding.binding.isMouse -> 1
            binding.binding.isGamepad -> 2
            else -> 0
        }

    private fun showSingleChoiceDialog(
        title: String,
        items: Array<String>,
        checkedIndex: Int,
        onSelected: (Int) -> Unit,
    ) {
        showChoiceDialog(title, items, checkedIndex, onSelected)
    }

    private fun showPromptDialog(
        title: String,
        initialValue: String,
        confirmLabel: String,
        onConfirmed: (String) -> Unit,
    ) {
        pendingConfirmAction = null
        pendingChoiceAction = null
        pendingPromptAction = onConfirmed
        dialogState =
            InputControlsDialogUiState.Prompt(
                title = title,
                initialValue = initialValue,
                confirmLabel = confirmLabel,
            )
        publishUiState()
    }

    private fun showConfirmDialog(
        message: String,
        confirmLabel: String,
        tone: InputDialogTone,
        onConfirmed: () -> Unit,
    ) {
        pendingPromptAction = null
        pendingChoiceAction = null
        pendingConfirmAction = onConfirmed
        dialogState =
            InputControlsDialogUiState.Confirm(
                message = message,
                confirmLabel = confirmLabel,
                tone = tone,
            )
        publishUiState()
    }

    private fun showChoiceDialog(
        title: String,
        items: Array<String>,
        checkedIndex: Int,
        onSelected: (Int) -> Unit,
    ) {
        pendingPromptAction = null
        pendingConfirmAction = null
        pendingChoiceAction = onSelected
        dialogState =
            InputControlsDialogUiState.Choice(
                title = title,
                options = items.toList(),
                selectedIndex = checkedIndex,
            )
        publishUiState()
    }

    private fun dismissComposeDialog() {
        pendingConfirmAction = null
        pendingPromptAction = null
        pendingChoiceAction = null
        dialogState = InputControlsDialogUiState.None
        publishUiState()
    }

    private fun confirmComposeDialog() {
        val action = pendingConfirmAction
        dismissComposeDialog()
        action?.invoke()
    }

    private fun confirmPromptDialog(value: String) {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) {
            dismissComposeDialog()
            return
        }
        val action = pendingPromptAction
        dismissComposeDialog()
        action?.invoke(trimmed)
    }

    private fun selectChoiceDialog(index: Int) {
        val action = pendingChoiceAction
        dismissComposeDialog()
        action?.invoke(index)
    }

    companion object {
        private const val ARG_SELECTED_PROFILE_ID = "selectedProfileId"
        private const val PREF_SELECTED_PROFILE_ID = "input_controls_selected_profile_id"

        fun newInstance(profileId: Int = 0): InputControlsFragment =
            InputControlsFragment().apply {
                arguments =
                    Bundle().apply {
                        putInt(ARG_SELECTED_PROFILE_ID, profileId)
                    }
            }
    }
}