package com.example

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.BroadcastSessionHub
import com.example.service.RemoteTouchAccessibilityService
import com.example.ui.BroadcastStudioViewModel
import com.example.ui.components.BroadcastControlOverlay
import com.example.ui.components.ConnectBoardDialog
import com.example.ui.components.ConnectionDiagnosticsDialog
import com.example.ui.components.CustomColorPickerDialog
import com.example.ui.components.FloatingDrawingToolbar
import com.example.ui.components.LiveAnnotationCanvas
import com.example.ui.theme.EkranCastTheme

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      EkranCastTheme {
        BroadcastStudioRoute()
      }
    }
  }

  override fun onStart() {
    super.onStart()
    BroadcastSessionHub.setAppInForeground(true)
  }

  override fun onResume() {
    super.onResume()
    BroadcastSessionHub.setAppInForeground(true)
    refreshSystemPermissions()
    window?.decorView?.postDelayed({ refreshSystemPermissions() }, 450L)
  }

  private fun refreshSystemPermissions() {
    BroadcastSessionHub.setHasOverlayPermission(Settings.canDrawOverlays(this))
    BroadcastSessionHub.setAccessibilityEnabled(
      RemoteTouchAccessibilityService.isServiceEnabled(this)
    )
    BroadcastSessionHub.setHasAudioRecordPermission(
      ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.RECORD_AUDIO,
      ) == PackageManager.PERMISSION_GRANTED
    )
  }

  override fun onStop() {
    BroadcastSessionHub.setAppInForeground(false)
    super.onStop()
  }
}

@Composable
fun BroadcastStudioRoute(
  viewModel: BroadcastStudioViewModel = viewModel(),
) {
  val context = LocalContext.current
  val broadcastState by viewModel.broadcastState.collectAsStateWithLifecycle()
  val strokes by viewModel.strokes.collectAsStateWithLifecycle()
  val brushSettings by viewModel.brushSettings.collectAsStateWithLifecycle()
  val streamQuality by viewModel.streamQuality.collectAsStateWithLifecycle()
  val stageState by viewModel.stageState.collectAsStateWithLifecycle()
  val hasOverlayPermission by viewModel.hasOverlayPermission.collectAsStateWithLifecycle()
  val isAccessibilityEnabled by viewModel.isAccessibilityEnabled.collectAsStateWithLifecycle()
  val isFloatingButtonHidden by viewModel.isFloatingButtonHidden.collectAsStateWithLifecycle()
  val cloudBridgeState by viewModel.cloudBridgeState.collectAsStateWithLifecycle()
  val connectBoardModalState by viewModel.connectBoardModalState.collectAsStateWithLifecycle()
  val diagnosticsState by viewModel.diagnosticsState.collectAsStateWithLifecycle()

  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        viewModel.onReturnedToForeground()
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  var pendingStartAfterNotif by remember { mutableStateOf(false) }
  var showOverlayRecommendationDialog by remember { mutableStateOf(false) }
  var showResetRememberedBoardsDialog by remember { mutableStateOf(false) }

  val projectionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult(),
  ) { result ->
    val data: Intent? = result.data
    if (result.resultCode == Activity.RESULT_OK && data != null) {
      viewModel.startBroadcastWithPermission(data)
    } else {
      viewModel.onProjectionPermissionDenied(
        context.getString(R.string.error_projection_denied)
      )
    }
  }

  fun launchMediaProjectionPrompt() {
    val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    projectionLauncher.launch(manager.createScreenCaptureIntent())
  }

  fun proceedToNotificationAndProjection() {
    if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
      ) != PackageManager.PERMISSION_GRANTED
    ) {
      pendingStartAfterNotif = true
      return
    }
    launchMediaProjectionPrompt()
  }

  val notifPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission(),
  ) {
    if (pendingStartAfterNotif) {
      pendingStartAfterNotif = false
      launchMediaProjectionPrompt()
    }
  }

  val overlaySettingsLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult(),
  ) {
    viewModel.refreshOverlayPermission()
  }

  fun openOverlayPermissionSettings() {
    val intent = Intent(
      Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
      Uri.parse("package:${context.packageName}"),
    )
    runCatching { overlaySettingsLauncher.launch(intent) }
      .onFailure {
        runCatching {
          overlaySettingsLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
      }
  }

  fun openAccessibilityPermissionSettings() {
    val comp = android.content.ComponentName(
      context.packageName,
      RemoteTouchAccessibilityService::class.java.name,
    ).flattenToString()
    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
      val bundle = Bundle()
      bundle.putString(":settings:fragment_args_key", comp)
      putExtra(":settings:fragment_args_key", comp)
      putExtra(":settings:show_fragment_args", bundle)
    }
    runCatching { overlaySettingsLauncher.launch(intent) }
      .onFailure {
        runCatching {
          overlaySettingsLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
      }
  }

  val photoPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.PickVisualMedia(),
  ) { uri ->
    if (uri != null) {
      viewModel.setImportedImageUri(uri)
    }
  }

  val handleStartBroadcast = {
    val canDraw = Settings.canDrawOverlays(context)
    viewModel.refreshOverlayPermission()
    if (!canDraw) {
      showOverlayRecommendationDialog = true
    } else {
      if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(
          context,
          Manifest.permission.POST_NOTIFICATIONS,
        ) != PackageManager.PERMISSION_GRANTED
      ) {
        pendingStartAfterNotif = true
        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      } else {
        launchMediaProjectionPrompt()
      }
    }
  }

  val audioPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission(),
  ) { granted ->
    BroadcastSessionHub.setHasAudioRecordPermission(granted)
    if (granted) {
      viewModel.setAudioStreamEnabled(true)
      Toast.makeText(
        context,
        context.getString(R.string.toast_audio_stream_enabled),
        Toast.LENGTH_SHORT,
      ).show()
    } else {
      viewModel.setAudioStreamEnabled(false)
      Toast.makeText(
        context,
        context.getString(R.string.toast_audio_permission_denied),
        Toast.LENGTH_LONG,
      ).show()
    }
  }

  val handleToggleAudioStream = {
    if (broadcastState.isAudioStreamEnabled) {
      viewModel.setAudioStreamEnabled(false)
      Toast.makeText(
        context,
        context.getString(R.string.toast_audio_stream_disabled),
        Toast.LENGTH_SHORT,
      ).show()
    } else {
      val hasAudioPerm = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO,
      ) == PackageManager.PERMISSION_GRANTED
      BroadcastSessionHub.setHasAudioRecordPermission(hasAudioPerm)
      if (hasAudioPerm) {
        viewModel.setAudioStreamEnabled(true)
        Toast.makeText(
          context,
          context.getString(R.string.toast_audio_stream_enabled),
          Toast.LENGTH_SHORT,
        ).show()
      } else {
        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
      }
    }
  }

  val handleCopyUrl: (String) -> Unit = { url ->
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("EkranCast URL", url))
    Toast.makeText(
      context,
      context.getString(R.string.toast_url_copied),
      Toast.LENGTH_SHORT,
    ).show()
  }

  BoxWithConstraints(
    modifier = Modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background),
  ) {
    val isTabletLayout = maxWidth >= 560.dp
    val isCompactHeight = maxHeight < 420.dp

    if (isTabletLayout) {
      // TABLET LAYOUT (>= 560.dp):
      // Full-bleed interactive canvas stage in the background + Top Command Bar & 2-Column Dashboard + Bottom Toolbar
      LiveAnnotationCanvas(
        strokes = strokes,
        backdropMode = stageState.backdropMode,
        importedImageUri = stageState.importedImageUri,
        onPointerDown = viewModel::onStagePointerDown,
        onPointerMove = viewModel::onStagePointerMove,
        onPointerUp = viewModel::onStagePointerUp,
        modifier = Modifier.fillMaxSize(),
      )

      Box(
        modifier = Modifier
          .fillMaxSize()
          .windowInsetsPadding(WindowInsets.safeDrawing)
          .padding(
            start = 20.dp,
            end = 20.dp,
            top = if (isCompactHeight) 6.dp else 12.dp,
            bottom = if (isCompactHeight) 64.dp else 88.dp,
          ),
      ) {
        Column(
          modifier = Modifier
            .align(Alignment.TopCenter)
            .verticalScroll(rememberScrollState()),
        ) {
          BroadcastControlOverlay(
            broadcastState = broadcastState,
            streamQuality = streamQuality,
            hasOverlayPermission = hasOverlayPermission,
            isAccessibilityEnabled = isAccessibilityEnabled,
            isExpanded = stageState.isControlPanelExpanded,
            importedImageUri = stageState.importedImageUri,
            cloudBridgeState = cloudBridgeState,
            onToggleExpand = viewModel::setControlPanelExpanded,
            onCopyUrl = handleCopyUrl,
            onRefreshIp = viewModel::refreshNetworkIp,
            onOpenConnectBoard = viewModel::openConnectBoardModal,
            onOpenConnectionDiagnostics = viewModel::openConnectionDiagnostics,
            onTabletNameChange = viewModel::updateTabletName,
            onRememberBoardsChange = viewModel::setRememberBoardsEnabled,
            onRequestResetRememberedBoards = { showResetRememberedBoardsDialog = true },
            onRequestOverlayPermission = { openOverlayPermissionSettings() },
            onRequestAccessibilityPermission = { openAccessibilityPermissionSettings() },
            onResolutionScaleChange = viewModel::setResolutionScalePercent,
            onFpsChange = viewModel::setStreamFps,
            onQualityPercentChange = viewModel::setQualityPercent,
            onApplyPreset = viewModel::applyStreamPreset,
            onStartBroadcast = handleStartBroadcast,
            onStopBroadcast = viewModel::stopBroadcast,
            onToggleAudioStream = handleToggleAudioStream,
            isFloatingButtonHidden = isFloatingButtonHidden,
            onFloatingButtonHiddenChange = viewModel::setFloatingButtonHidden,
            onImportImage = {
              photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
              )
            },
            onClearImage = { viewModel.setImportedImageUri(null) },
            onCycleBackdrop = viewModel::cycleBackdropMode,
          )
        }
      }

      FloatingDrawingToolbar(
        selectedTool = brushSettings.selectedTool,
        selectedColorHex = brushSettings.selectedColorHex,
        strokeScale = brushSettings.strokeScale,
        isEphemeralMode = brushSettings.isEphemeralMode,
        canUndo = strokes.isNotEmpty(),
        onSelectTool = viewModel::selectTool,
        onToggleEphemeralMode = viewModel::toggleEphemeralMode,
        onSelectColorHex = viewModel::selectColorHex,
        onOpenCustomColorPicker = { viewModel.setColorPickerDialogOpen(true) },
        onStrokeScaleChange = viewModel::setStrokeScale,
        onUndo = viewModel::undoLastStroke,
        onClearAll = viewModel::clearAllStrokes,
        isCompactHeight = isCompactHeight,
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .windowInsetsPadding(WindowInsets.navigationBars)
          .padding(horizontal = 20.dp, vertical = if (isCompactHeight) 6.dp else 12.dp),
      )
    } else {
      // PHONE LAYOUT (< 560.dp):
      // Structured 3-part vertical layout: Top Bar + Scrollable Main Area (with Stage) + Fixed Bottom Toolbar
      Column(
        verticalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
          .fillMaxSize()
          .windowInsetsPadding(WindowInsets.safeDrawing)
          .padding(horizontal = 16.dp, vertical = 10.dp),
      ) {
        Column(
          modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        ) {
          BroadcastControlOverlay(
            broadcastState = broadcastState,
            streamQuality = streamQuality,
            hasOverlayPermission = hasOverlayPermission,
            isAccessibilityEnabled = isAccessibilityEnabled,
            isExpanded = stageState.isControlPanelExpanded,
            importedImageUri = stageState.importedImageUri,
            cloudBridgeState = cloudBridgeState,
            onToggleExpand = viewModel::setControlPanelExpanded,
            onCopyUrl = handleCopyUrl,
            onRefreshIp = viewModel::refreshNetworkIp,
            onOpenConnectBoard = viewModel::openConnectBoardModal,
            onOpenConnectionDiagnostics = viewModel::openConnectionDiagnostics,
            onTabletNameChange = viewModel::updateTabletName,
            onRememberBoardsChange = viewModel::setRememberBoardsEnabled,
            onRequestResetRememberedBoards = { showResetRememberedBoardsDialog = true },
            onRequestOverlayPermission = { openOverlayPermissionSettings() },
            onRequestAccessibilityPermission = { openAccessibilityPermissionSettings() },
            onResolutionScaleChange = viewModel::setResolutionScalePercent,
            onFpsChange = viewModel::setStreamFps,
            onQualityPercentChange = viewModel::setQualityPercent,
            onApplyPreset = viewModel::applyStreamPreset,
            onStartBroadcast = handleStartBroadcast,
            onStopBroadcast = viewModel::stopBroadcast,
            onToggleAudioStream = handleToggleAudioStream,
            isFloatingButtonHidden = isFloatingButtonHidden,
            onFloatingButtonHiddenChange = viewModel::setFloatingButtonHidden,
            onImportImage = {
              photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
              )
            },
            onClearImage = { viewModel.setImportedImageUri(null) },
            onCycleBackdrop = viewModel::cycleBackdropMode,
            phoneStageContent = {
              LiveAnnotationCanvas(
                strokes = strokes,
                backdropMode = stageState.backdropMode,
                importedImageUri = stageState.importedImageUri,
                onPointerDown = viewModel::onStagePointerDown,
                onPointerMove = viewModel::onStagePointerMove,
                onPointerUp = viewModel::onStagePointerUp,
                modifier = Modifier.fillMaxSize(),
              )
            },
          )
        }

        FloatingDrawingToolbar(
          selectedTool = brushSettings.selectedTool,
          selectedColorHex = brushSettings.selectedColorHex,
          strokeScale = brushSettings.strokeScale,
          isEphemeralMode = brushSettings.isEphemeralMode,
          canUndo = strokes.isNotEmpty(),
          onSelectTool = viewModel::selectTool,
          onToggleEphemeralMode = viewModel::toggleEphemeralMode,
          onSelectColorHex = viewModel::selectColorHex,
          onOpenCustomColorPicker = { viewModel.setColorPickerDialogOpen(true) },
          onStrokeScaleChange = viewModel::setStrokeScale,
          onUndo = viewModel::undoLastStroke,
          onClearAll = viewModel::clearAllStrokes,
          modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        )
      }
    }
  }

  if (connectBoardModalState.isOpen) {
    ConnectBoardDialog(
      modalState = connectBoardModalState,
      onDismiss = viewModel::closeConnectBoardModal,
      onSubmitCode = viewModel::submitBoardPairingCode,
      onInvalidQrScanned = viewModel::onInvalidQrScanned,
      onBrowserFallbackConnect = viewModel::launchManualBrowserFallback,
    )
  }

  diagnosticsState?.let { diagState ->
    ConnectionDiagnosticsDialog(
      state = diagState,
      onRerun = viewModel::openConnectionDiagnostics,
      onCopyReport = {
        val text = viewModel.currentDiagnosticsReportText()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("EkranCast Bağlantı Testi", text))
        Toast.makeText(
          context,
          context.getString(R.string.toast_diagnostics_copied),
          Toast.LENGTH_SHORT,
        ).show()
      },
      onDismiss = viewModel::closeConnectionDiagnostics,
    )
  }

  if (showResetRememberedBoardsDialog) {
    AlertDialog(
      onDismissRequest = { showResetRememberedBoardsDialog = false },
      title = { Text(stringResource(R.string.dialog_reset_boards_title)) },
      text = { Text(stringResource(R.string.dialog_reset_boards_body)) },
      confirmButton = {
        TextButton(
          onClick = {
            showResetRememberedBoardsDialog = false
            viewModel.resetRememberedBoards {
              Toast.makeText(
                context,
                context.getString(R.string.toast_boards_reset),
                Toast.LENGTH_SHORT,
              ).show()
            }
          },
          modifier = Modifier.testTag("dialog_confirm_reset_boards_button"),
        ) {
          Text(stringResource(R.string.dialog_reset_boards_confirm))
        }
      },
      dismissButton = {
        TextButton(
          onClick = { showResetRememberedBoardsDialog = false },
          modifier = Modifier.testTag("dialog_cancel_reset_boards_button"),
        ) {
          Text(stringResource(R.string.dialog_cancel))
        }
      },
    )
  }

  if (stageState.isColorPickerDialogOpen) {
    CustomColorPickerDialog(
      initialHex = brushSettings.selectedColorHex,
      onDismiss = { viewModel.setColorPickerDialogOpen(false) },
      onConfirmHex = viewModel::selectColorHex,
    )
  }

  if (showOverlayRecommendationDialog) {
    AlertDialog(
      onDismissRequest = { showOverlayRecommendationDialog = false },
      title = { Text(stringResource(R.string.dialog_overlay_title)) },
      text = { Text(stringResource(R.string.dialog_overlay_body)) },
      confirmButton = {
        TextButton(
          onClick = {
            showOverlayRecommendationDialog = false
            openOverlayPermissionSettings()
          },
          modifier = Modifier.testTag("dialog_grant_overlay_button"),
        ) {
          Text(stringResource(R.string.dialog_overlay_grant))
        }
      },
      dismissButton = {
        TextButton(
          onClick = {
            showOverlayRecommendationDialog = false
            if (
              Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
              ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
              ) != PackageManager.PERMISSION_GRANTED
            ) {
              pendingStartAfterNotif = true
              notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
              proceedToNotificationAndProjection()
            }
          },
          modifier = Modifier.testTag("dialog_skip_overlay_button"),
        ) {
          Text(stringResource(R.string.dialog_overlay_skip))
        }
      },
    )
  }
}
