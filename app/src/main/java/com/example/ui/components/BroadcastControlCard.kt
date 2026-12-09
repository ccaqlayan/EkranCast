package com.example.ui.components

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.HideImage
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.TabletAndroid
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.CloudBridgeClient
import com.example.data.CloudBridgeConnectionStatus
import com.example.data.CloudBridgeUiState
import com.example.model.BroadcastState
import com.example.model.BroadcastStatus
import com.example.model.StreamQualityConfig
import com.example.ui.theme.JetBrainsMonoFontFamily
import java.util.Locale

@Composable
fun BroadcastControlOverlay(
  broadcastState: BroadcastState,
  streamQuality: StreamQualityConfig,
  cloudBridgeState: CloudBridgeUiState,
  hasOverlayPermission: Boolean,
  isAccessibilityEnabled: Boolean,
  isExpanded: Boolean,
  importedImageUri: Uri?,
  onToggleExpand: (Boolean) -> Unit,
  onCopyUrl: (String) -> Unit,
  onRefreshIp: () -> Unit,
  onOpenConnectBoard: () -> Unit,
  onOpenConnectionDiagnostics: () -> Unit,
  onTabletNameChange: (String) -> Unit,
  onRememberBoardsChange: (Boolean) -> Unit,
  onRequestResetRememberedBoards: () -> Unit,
  onRequestOverlayPermission: () -> Unit,
  onRequestAccessibilityPermission: () -> Unit,
  isIgnoringBatteryOptimizations: Boolean = true,
  onRequestBatteryOptimizationPermission: () -> Unit = {},
  onResolutionScaleChange: (Int) -> Unit,
  onFpsChange: (Int) -> Unit,
  onQualityPercentChange: (Int) -> Unit,
  onApplyPreset: (scale: Int, fps: Int, quality: Int) -> Unit,
  onStartBroadcast: () -> Unit,
  onStopBroadcast: () -> Unit,
  onToggleAudioStream: () -> Unit = {},
  isFloatingButtonHidden: Boolean = false,
  onFloatingButtonHiddenChange: (Boolean) -> Unit = {},
  inkingHoldMs: Long = com.example.data.BroadcastSessionHub.DEFAULT_INKING_HOLD_MS,
  onInkingHoldChange: (Long) -> Unit = {},
  onImportImage: () -> Unit,
  onClearImage: () -> Unit,
  onCycleBackdrop: () -> Unit,
  phoneStageContent: (@Composable () -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  var showSettingsPanel by remember { mutableStateOf(false) }

  BoxWithConstraints(
    modifier = modifier.fillMaxWidth(),
  ) {
    val isTabletLayout = maxWidth >= 560.dp
    val isWideTablet = maxWidth >= 720.dp
    val isCompactHeight = maxHeight < 420.dp

    if (isTabletLayout) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 8.dp else 12.dp),
        modifier = Modifier
          .widthIn(max = 1180.dp)
          .fillMaxWidth(),
      ) {
        FixedTopBroadcastBar(
          broadcastState = broadcastState,
          isTabletLayout = true,
          isWideTablet = isWideTablet,
          isCompactHeight = isCompactHeight,
          onToggleExpand = { onToggleExpand(!isExpanded) },
          onOpenSettings = { showSettingsPanel = true },
          onToggleAudioStream = onToggleAudioStream,
          onStartBroadcast = onStartBroadcast,
          onStopBroadcast = onStopBroadcast,
        )

        TabletDashboardCard(
          broadcastState = broadcastState,
          streamQuality = streamQuality,
          cloudBridgeState = cloudBridgeState,
          hasOverlayPermission = hasOverlayPermission,
          isAccessibilityEnabled = isAccessibilityEnabled,
          importedImageUri = importedImageUri,
          isTwoColumn = isWideTablet,
          onCopyUrl = onCopyUrl,
          onRefreshIp = onRefreshIp,
          onOpenConnectBoard = onOpenConnectBoard,
          onToggleAudioStream = onToggleAudioStream,
          onRequestOverlayPermission = onRequestOverlayPermission,
          onRequestAccessibilityPermission = onRequestAccessibilityPermission,
          onResolutionScaleChange = onResolutionScaleChange,
          onFpsChange = onFpsChange,
          onQualityPercentChange = onQualityPercentChange,
          onApplyPreset = onApplyPreset,
          onImportImage = onImportImage,
          onClearImage = onClearImage,
          onCycleBackdrop = onCycleBackdrop,
        )
      }
    } else {
      Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        FixedTopBroadcastBar(
          broadcastState = broadcastState,
          isTabletLayout = false,
          isWideTablet = false,
          isCompactHeight = false,
          onToggleExpand = { onToggleExpand(!isExpanded) },
          onOpenSettings = { showSettingsPanel = true },
          onToggleAudioStream = onToggleAudioStream,
          onStartBroadcast = onStartBroadcast,
          onStopBroadcast = onStopBroadcast,
        )

        PhoneMainContent(
          broadcastState = broadcastState,
          cloudBridgeState = cloudBridgeState,
          hasOverlayPermission = hasOverlayPermission,
          isAccessibilityEnabled = isAccessibilityEnabled,
          importedImageUri = importedImageUri,
          onStartBroadcast = onStartBroadcast,
          onStopBroadcast = onStopBroadcast,
          onToggleAudioStream = onToggleAudioStream,
          onOpenConnectBoard = onOpenConnectBoard,
          onCopyUrl = onCopyUrl,
          onRefreshIp = onRefreshIp,
          onRequestOverlayPermission = onRequestOverlayPermission,
          onRequestAccessibilityPermission = onRequestAccessibilityPermission,
          onImportImage = onImportImage,
          onClearImage = onClearImage,
          onCycleBackdrop = onCycleBackdrop,
          phoneStageContent = phoneStageContent,
        )
      }
    }

    if (showSettingsPanel) {
      SettingsSheetOrSidePanel(
        isTabletLayout = isTabletLayout,
        streamQuality = streamQuality,
        cloudBridgeState = cloudBridgeState,
        hasOverlayPermission = hasOverlayPermission,
        isAccessibilityEnabled = isAccessibilityEnabled,
        isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
        isFloatingButtonHidden = isFloatingButtonHidden,
        onFloatingButtonHiddenChange = onFloatingButtonHiddenChange,
        inkingHoldMs = inkingHoldMs,
        onInkingHoldChange = onInkingHoldChange,
        onDismiss = { showSettingsPanel = false },
        onTabletNameChange = onTabletNameChange,
        onRememberBoardsChange = onRememberBoardsChange,
        onRequestOverlayPermission = onRequestOverlayPermission,
        onRequestAccessibilityPermission = onRequestAccessibilityPermission,
        onRequestBatteryOptimizationPermission = onRequestBatteryOptimizationPermission,
        onOpenConnectionDiagnostics = {
          showSettingsPanel = false
          onOpenConnectionDiagnostics()
        },
        onRequestResetRememberedBoards = {
          showSettingsPanel = false
          onRequestResetRememberedBoards()
        },
        onResolutionScaleChange = onResolutionScaleChange,
        onFpsChange = onFpsChange,
        onQualityPercentChange = onQualityPercentChange,
        onApplyPreset = onApplyPreset,
      )
    }
  }
}

@Composable
private fun FixedTopBroadcastBar(
  broadcastState: BroadcastState,
  isTabletLayout: Boolean,
  isWideTablet: Boolean,
  isCompactHeight: Boolean,
  onToggleExpand: () -> Unit,
  onOpenSettings: () -> Unit,
  onToggleAudioStream: () -> Unit,
  onStartBroadcast: () -> Unit,
  onStopBroadcast: () -> Unit,
) {
  val isLive = broadcastState.status == BroadcastStatus.LIVE
  val isPaused = broadcastState.status == BroadcastStatus.PAUSED
  val isStarting = broadcastState.status == BroadcastStatus.STARTING
  val isAudioOn = broadcastState.isAudioStreamEnabled

  val pulseTransition = rememberInfiniteTransition(label = "live_pulse")
  val dotAlpha by pulseTransition.animateFloat(
    initialValue = 1f,
    targetValue = 0.35f,
    animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
    label = "dot_alpha",
  )

  Surface(
    shape = RoundedCornerShape(20.dp),
    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
    border = BorderStroke(
      width = 1.dp,
      color = if (isLive) {
        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.75f)
      } else {
        MaterialTheme.colorScheme.outline
      },
    ),
    shadowElevation = 8.dp,
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = if (isCompactHeight) 48.dp else 56.dp)
      .testTag("compact_broadcast_pill"),
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
      modifier = Modifier
        .fillMaxWidth()
        .padding(
          horizontal = if (isTabletLayout) 16.dp else 12.dp,
          vertical = if (isCompactHeight) 4.dp else 6.dp,
        ),
    ) {
      // Left: Status dot + EkranCast + StatusBadge + (Tablet telemetry chips)
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.weight(1f, fill = false),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.clickable(onClick = onToggleExpand),
        ) {
          Box(
            modifier = Modifier
              .size(10.dp)
              .alpha(if (isLive) dotAlpha else 1f)
              .clip(CircleShape)
              .background(
                if (isLive) MaterialTheme.colorScheme.tertiary
                else MaterialTheme.colorScheme.primary
              )
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = stringResource(R.string.app_name),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
          )
          Spacer(modifier = Modifier.width(6.dp))
          // Yuklu surum (app/build.gradle.kts icindeki versionName)
          Text(
            text = "v" + com.example.BuildConfig.VERSION_NAME,
            fontSize = 12.sp,
            fontFamily = JetBrainsMonoFontFamily,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.testTag("app_version_label"),
          )
        }

        StatusBadge(broadcastState = broadcastState)

        if (isTabletLayout) {
          // On narrow tablet (560..720 dp), viewer chip shows only icon + count so nothing ever truncates
          val viewerText = if (isWideTablet) {
            stringResource(R.string.label_connected_viewers, broadcastState.connectedViewers)
          } else {
            "${broadcastState.connectedViewers}"
          }
          TelemetryChip(
            icon = Icons.Filled.CastConnected,
            text = viewerText,
            highlighted = broadcastState.connectedViewers > 0,
          )
          val usbBoards by com.example.service.UsbVideoHub.clientCount.collectAsState()
          if (usbBoards > 0) {
            TelemetryChip(
              icon = Icons.Outlined.Usb,
              text = stringResource(R.string.label_usb_chip),
              highlighted = true,
            )
          }
          TelemetryChip(
            icon = Icons.Outlined.Speed,
            text = broadcastState.latencyMs?.let {
              stringResource(R.string.label_latency_short, it)
            } ?: stringResource(R.string.label_latency_idle),
            highlighted = broadcastState.latencyMs != null,
          )
        }
      }

      Spacer(modifier = Modifier.width(8.dp))

      // Right:
      // - On Phone: viewer count ("1 izleyici") + Audio toggle icon + Gear icon
      // - On Tablet: Audio toggle button + Primary Start/Stop button + Gear icon
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (!isTabletLayout) {
          TelemetryChip(
            icon = Icons.Filled.CastConnected,
            text = stringResource(
              R.string.label_connected_viewers_short,
              broadcastState.connectedViewers,
            ),
            highlighted = broadcastState.connectedViewers > 0,
          )
          IconButton(
            onClick = onToggleAudioStream,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("top_bar_audio_toggle_button"),
          ) {
            Icon(
              imageVector = if (isAudioOn) {
                Icons.AutoMirrored.Filled.VolumeUp
              } else {
                Icons.AutoMirrored.Filled.VolumeOff
              },
              contentDescription = stringResource(
                if (isAudioOn) R.string.action_audio_stream_on else R.string.action_audio_stream_off
              ),
              tint = if (isAudioOn) {
                MaterialTheme.colorScheme.secondary
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
            )
          }
        } else {
          OutlinedButton(
            onClick = onToggleAudioStream,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(
              width = 1.dp,
              color = if (isAudioOn) {
                MaterialTheme.colorScheme.secondary
              } else {
                MaterialTheme.colorScheme.outline
              },
            ),
            colors = ButtonDefaults.outlinedButtonColors(
              containerColor = if (isAudioOn) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
              } else {
                Color.Transparent
              },
              contentColor = if (isAudioOn) {
                MaterialTheme.colorScheme.secondary
              } else {
                MaterialTheme.colorScheme.onSurface
              },
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            modifier = Modifier
              .height(48.dp)
              .testTag("top_bar_audio_toggle_button"),
          ) {
            Icon(
              imageVector = if (isAudioOn) {
                Icons.AutoMirrored.Filled.VolumeUp
              } else {
                Icons.AutoMirrored.Filled.VolumeOff
              },
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            if (isWideTablet) {
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = stringResource(
                  if (isAudioOn) R.string.action_audio_stream_on else R.string.action_audio_stream_off
                ),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
              )
            }
          }

          if (isLive) {
            Button(
              onClick = onStopBroadcast,
              shape = RoundedCornerShape(16.dp),
              colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.tertiary,
                contentColor = MaterialTheme.colorScheme.onTertiary,
              ),
              contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
              modifier = Modifier
                .height(48.dp)
                .testTag("toggle_broadcast_button"),
            ) {
              Icon(
                imageVector = Icons.Filled.Stop,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = stringResource(R.string.action_stop_broadcast),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
              )
            }
          } else {
            Button(
              onClick = onStartBroadcast,
              enabled = !isStarting,
              shape = RoundedCornerShape(16.dp),
              colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
              ),
              contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
              modifier = Modifier
                .height(48.dp)
                .testTag("toggle_broadcast_button"),
            ) {
              Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = when {
                  isStarting -> stringResource(R.string.status_starting)
                  isPaused -> stringResource(R.string.action_resume_broadcast)
                  else -> stringResource(R.string.action_start_broadcast)
                },
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
              )
            }
          }
        }

        IconButton(
          onClick = onOpenSettings,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("settings_button"),
        ) {
          Icon(
            imageVector = Icons.Outlined.Settings,
            contentDescription = stringResource(R.string.action_show_settings),
            tint = MaterialTheme.colorScheme.onSurface,
          )
        }
      }
    }
  }
}

/**
 * Phone (< 560 dp) main area:
 * a) Primary action — Full-width 64 dp "Ekran Yayınını Başlat" / "Yayını Durdur" (only filled primary button)
 * b) "Tahtaya Bağlan" card (with caqlayan.com.tr status on top-right, "Kodu Okut", and non-truncated IP row)
 * c) Missing permission warnings (only shown when missing; tap to expand explanation)
 * d) Drawing stage + backdrop action buttons
 */
@Composable
private fun PhoneMainContent(
  broadcastState: BroadcastState,
  cloudBridgeState: CloudBridgeUiState,
  hasOverlayPermission: Boolean,
  isAccessibilityEnabled: Boolean,
  importedImageUri: Uri?,
  onStartBroadcast: () -> Unit,
  onStopBroadcast: () -> Unit,
  onToggleAudioStream: () -> Unit,
  onOpenConnectBoard: () -> Unit,
  onCopyUrl: (String) -> Unit,
  onRefreshIp: () -> Unit,
  onRequestOverlayPermission: () -> Unit,
  onRequestAccessibilityPermission: () -> Unit,
  onImportImage: () -> Unit,
  onClearImage: () -> Unit,
  onCycleBackdrop: () -> Unit,
  phoneStageContent: (@Composable () -> Unit)?,
) {
  val isLive = broadcastState.status == BroadcastStatus.LIVE
  val isPaused = broadcastState.status == BroadcastStatus.PAUSED
  val isStarting = broadcastState.status == BroadcastStatus.STARTING

  Column(
    verticalArrangement = Arrangement.spacedBy(12.dp),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("broadcast_control_card"),
  ) {
    // a) Primary Action — Full-width, min height 64.dp, the ONLY filled primary button on screen
    if (isLive) {
      Button(
        onClick = onStopBroadcast,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
          containerColor = MaterialTheme.colorScheme.tertiary,
          contentColor = MaterialTheme.colorScheme.onTertiary,
        ),
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = 64.dp)
          .testTag("toggle_broadcast_button"),
      ) {
        Icon(
          imageVector = Icons.Filled.Stop,
          contentDescription = null,
          modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = stringResource(R.string.action_stop_broadcast),
          fontSize = 16.sp,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
        )
      }
    } else {
      Button(
        onClick = onStartBroadcast,
        enabled = !isStarting,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
          containerColor = MaterialTheme.colorScheme.primary,
          contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = 64.dp)
          .testTag("toggle_broadcast_button"),
      ) {
        Icon(
          imageVector = Icons.Filled.PlayArrow,
          contentDescription = null,
          modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = when {
            isStarting -> stringResource(R.string.status_starting)
            isPaused -> stringResource(R.string.action_resume_broadcast)
            else -> stringResource(R.string.action_start_broadcast)
          },
          fontSize = 16.sp,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
        )
      }
    }

    if (!broadcastState.errorMessage.isNullOrBlank()) {
      Text(
        text = broadcastState.errorMessage,
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.error,
      )
    }

    // Audio Stream Toggle Card on Main Screen
    AudioStreamControlCard(
      isAudioStreamEnabled = broadcastState.isAudioStreamEnabled,
      onToggleAudioStream = onToggleAudioStream,
    )

    // b) "Tahtaya Bağlan" card
    ConnectToBoardAndUrlCard(
      broadcastState = broadcastState,
      cloudBridgeState = cloudBridgeState,
      isTablet = false,
      onOpenConnectBoard = onOpenConnectBoard,
      onCopyUrl = onCopyUrl,
      onRefreshIp = onRefreshIp,
    )

    // c) Permission warnings (ONLY if missing)
    if (!hasOverlayPermission) {
      MissingPermissionWarningBanner(
        icon = Icons.Outlined.Layers,
        title = stringResource(R.string.label_overlay_status_missing),
        hint = stringResource(R.string.hint_overlay_permission),
        actionTag = "grant_overlay_button",
        onRequestPermission = onRequestOverlayPermission,
      )
    }

    if (!isAccessibilityEnabled) {
      MissingPermissionWarningBanner(
        icon = Icons.Outlined.TouchApp,
        title = stringResource(R.string.label_a11y_status_missing),
        hint = stringResource(R.string.hint_a11y_permission),
        actionTag = "grant_accessibility_button",
        onRequestPermission = onRequestAccessibilityPermission,
      )
    }

    // d) Drawing stage header actions + canvas surface
    StageBackdropActionsRow(
      importedImageUri = importedImageUri,
      onImportImage = onImportImage,
      onClearImage = onClearImage,
      onCycleBackdrop = onCycleBackdrop,
    )

    if (phoneStageContent != null) {
      Surface(
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = 260.dp)
          .clip(RoundedCornerShape(20.dp)),
      ) {
        Box(modifier = Modifier.height(280.dp)) {
          phoneStageContent()
        }
      }
    }
  }
}

/**
 * Tablet (>= 560 dp) main area:
 * - On wide tablet (>= 720 dp): 2 columns side-by-side (16.dp gap)
 *   - Left column: "Tahtaya Bağlan" card + AudioStreamControlCard + Stage backdrop buttons ("Görsel Yükle" & "Izgara Görünümü")
 *   - Right column: Missing permission warnings (completely hidden when both granted) + StreamQualitySettingsSection
 * - On narrow tablet (560..720 dp): 1 column stacking Left column then Right column
 */
@Composable
private fun TabletDashboardCard(
  broadcastState: BroadcastState,
  streamQuality: StreamQualityConfig,
  cloudBridgeState: CloudBridgeUiState,
  hasOverlayPermission: Boolean,
  isAccessibilityEnabled: Boolean,
  importedImageUri: Uri?,
  isTwoColumn: Boolean,
  onCopyUrl: (String) -> Unit,
  onRefreshIp: () -> Unit,
  onOpenConnectBoard: () -> Unit,
  onToggleAudioStream: () -> Unit,
  onRequestOverlayPermission: () -> Unit,
  onRequestAccessibilityPermission: () -> Unit,
  onResolutionScaleChange: (Int) -> Unit,
  onFpsChange: (Int) -> Unit,
  onQualityPercentChange: (Int) -> Unit,
  onApplyPreset: (scale: Int, fps: Int, quality: Int) -> Unit,
  onImportImage: () -> Unit,
  onClearImage: () -> Unit,
  onCycleBackdrop: () -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("broadcast_control_card"),
  ) {
    if (isTwoColumn) {
      Row(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth(),
      ) {
        // LEFT COLUMN: "Tahtaya Bağlan" card + AudioStreamControlCard + Stage backdrop buttons
        Column(
          verticalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier.weight(1f),
        ) {
          ConnectToBoardAndUrlCard(
            broadcastState = broadcastState,
            cloudBridgeState = cloudBridgeState,
            isTablet = true,
            onOpenConnectBoard = onOpenConnectBoard,
            onCopyUrl = onCopyUrl,
            onRefreshIp = onRefreshIp,
          )

          AudioStreamControlCard(
            isAudioStreamEnabled = broadcastState.isAudioStreamEnabled,
            onToggleAudioStream = onToggleAudioStream,
          )

          StageBackdropActionsRow(
            importedImageUri = importedImageUri,
            onImportImage = onImportImage,
            onClearImage = onClearImage,
            onCycleBackdrop = onCycleBackdrop,
          )

          if (!broadcastState.errorMessage.isNullOrBlank()) {
            Text(
              text = broadcastState.errorMessage,
              fontSize = 13.sp,
              color = MaterialTheme.colorScheme.error,
            )
          }
        }

        // RIGHT COLUMN: Missing permission warnings (only if missing) + StreamQualitySettingsSection
        Column(
          verticalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier.weight(1f),
        ) {
          if (!hasOverlayPermission) {
            MissingPermissionWarningBanner(
              icon = Icons.Outlined.Layers,
              title = stringResource(R.string.label_overlay_status_missing),
              hint = stringResource(R.string.hint_overlay_permission),
              actionTag = "grant_overlay_button",
              onRequestPermission = onRequestOverlayPermission,
            )
          }

          if (!isAccessibilityEnabled) {
            MissingPermissionWarningBanner(
              icon = Icons.Outlined.TouchApp,
              title = stringResource(R.string.label_a11y_status_missing),
              hint = stringResource(R.string.hint_a11y_permission),
              actionTag = "grant_accessibility_button",
              onRequestPermission = onRequestAccessibilityPermission,
            )
          }

          StreamQualitySettingsSection(
            streamQuality = streamQuality,
            onResolutionScaleChange = onResolutionScaleChange,
            onFpsChange = onFpsChange,
            onQualityPercentChange = onQualityPercentChange,
            onApplyPreset = onApplyPreset,
            isTablet = true,
          )
        }
      }
    } else {
      // Narrow tablet (560..720 dp): single column
      Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        ConnectToBoardAndUrlCard(
          broadcastState = broadcastState,
          cloudBridgeState = cloudBridgeState,
          isTablet = true,
          onOpenConnectBoard = onOpenConnectBoard,
          onCopyUrl = onCopyUrl,
          onRefreshIp = onRefreshIp,
        )

        AudioStreamControlCard(
          isAudioStreamEnabled = broadcastState.isAudioStreamEnabled,
          onToggleAudioStream = onToggleAudioStream,
        )

        StageBackdropActionsRow(
          importedImageUri = importedImageUri,
          onImportImage = onImportImage,
          onClearImage = onClearImage,
          onCycleBackdrop = onCycleBackdrop,
        )

        if (!hasOverlayPermission) {
          MissingPermissionWarningBanner(
            icon = Icons.Outlined.Layers,
            title = stringResource(R.string.label_overlay_status_missing),
            hint = stringResource(R.string.hint_overlay_permission),
            actionTag = "grant_overlay_button",
            onRequestPermission = onRequestOverlayPermission,
          )
        }

        if (!isAccessibilityEnabled) {
          MissingPermissionWarningBanner(
            icon = Icons.Outlined.TouchApp,
            title = stringResource(R.string.label_a11y_status_missing),
            hint = stringResource(R.string.hint_a11y_permission),
            actionTag = "grant_accessibility_button",
            onRequestPermission = onRequestAccessibilityPermission,
          )
        }

        StreamQualitySettingsSection(
          streamQuality = streamQuality,
          onResolutionScaleChange = onResolutionScaleChange,
          onFpsChange = onFpsChange,
          onQualityPercentChange = onQualityPercentChange,
          onApplyPreset = onApplyPreset,
          isTablet = true,
        )

        if (!broadcastState.errorMessage.isNullOrBlank()) {
          Text(
            text = broadcastState.errorMessage,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.error,
          )
        }
      }
    }
  }
}

@Composable
private fun AudioStreamControlCard(
  isAudioStreamEnabled: Boolean,
  onToggleAudioStream: () -> Unit,
) {
  val accentColor = if (isAudioStreamEnabled) {
    MaterialTheme.colorScheme.secondary
  } else {
    MaterialTheme.colorScheme.onSurfaceVariant
  }

  Surface(
    shape = RoundedCornerShape(20.dp),
    color = if (isAudioStreamEnabled) {
      MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.25f)
    } else {
      MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)
    },
    border = BorderStroke(
      width = 1.dp,
      color = if (isAudioStreamEnabled) {
        MaterialTheme.colorScheme.secondary.copy(alpha = 0.75f)
      } else {
        MaterialTheme.colorScheme.outline
      },
    ),
    shadowElevation = 4.dp,
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(20.dp))
      .clickable(onClick = onToggleAudioStream)
      .testTag("main_audio_toggle_button"),
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
          .weight(1f)
          .padding(end = 12.dp),
      ) {
        Icon(
          imageVector = if (isAudioStreamEnabled) {
            Icons.AutoMirrored.Filled.VolumeUp
          } else {
            Icons.AutoMirrored.Filled.VolumeOff
          },
          contentDescription = null,
          tint = accentColor,
          modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = stringResource(
              if (isAudioStreamEnabled) {
                R.string.title_audio_stream_card_on
              } else {
                R.string.title_audio_stream_card_off
              }
            ),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Text(
            text = stringResource(
              if (isAudioStreamEnabled) {
                R.string.subtitle_audio_stream_card_on
              } else {
                R.string.subtitle_audio_stream_card_off
              }
            ),
            fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      Switch(
        checked = isAudioStreamEnabled,
        onCheckedChange = { onToggleAudioStream() },
        modifier = Modifier.testTag("audio_stream_switch"),
      )
    }
  }
}

/**
 * Clean single-surface "Tahtaya Bağlan" card (no box-inside-box):
 * - Header row: "Tahtaya Bağlan" on left + caqlayan.com.tr status on top-right
 * - Single-line explanation below title
 * - Full-width secondary/tonal button: QR icon + "Kodu Okut" (`connect_board_button`)
 * - Thin HorizontalDivider + "ya da tarayıcıya yazın" label + non-truncated IP address row with copy & refresh icons
 */
@Composable
private fun ConnectToBoardAndUrlCard(
  broadcastState: BroadcastState,
  cloudBridgeState: CloudBridgeUiState,
  isTablet: Boolean,
  onOpenConnectBoard: () -> Unit,
  onCopyUrl: (String) -> Unit,
  onRefreshIp: () -> Unit,
) {
  val streamUrl = broadcastState.streamUrl
  val statusText = rememberCloudBridgeStatusText(cloudBridgeState)
  val statusColor = rememberCloudBridgeStatusColor(cloudBridgeState)

  Surface(
    shape = RoundedCornerShape(20.dp),
    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    shadowElevation = 6.dp,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier
        .fillMaxWidth()
        .padding(if (isTablet) 20.dp else 16.dp),
    ) {
      // Header row: "Tahtaya Bağlan" + caqlayan.com.tr status indicator
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = stringResource(R.string.action_connect_board),
          fontSize = 18.sp,
          fontWeight = FontWeight.SemiBold,
          color = MaterialTheme.colorScheme.onSurface,
        )

        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.testTag("cloud_bridge_status_text"),
        ) {
          Box(
            modifier = Modifier
              .size(8.dp)
              .clip(CircleShape)
              .background(statusColor)
          )
          Spacer(modifier = Modifier.width(6.dp))
          Text(
            text = statusText,
            fontSize = 12.sp,
            color = statusColor,
            maxLines = 1,
          )
        }
      }

      // Explanation line
      Text(
        text = stringResource(R.string.hint_connect_board),
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      // Full-width secondary button: QR icon + "Kodu Okut"
      FilledTonalButton(
        onClick = onOpenConnectBoard,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
          .testTag("connect_board_button"),
      ) {
        Icon(
          imageVector = Icons.Filled.QrCodeScanner,
          contentDescription = null,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = stringResource(R.string.action_scan_code),
          fontSize = 15.sp,
          fontWeight = FontWeight.SemiBold,
          maxLines = 1,
        )
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

      // Fallback Local IP Address Section
      Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = stringResource(R.string.label_or_type_in_browser),
          fontSize = 13.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
          modifier = Modifier.fillMaxWidth(),
        ) {
          if (streamUrl != null) {
            BoxWithConstraints(
              contentAlignment = Alignment.CenterStart,
              modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .clickable { onCopyUrl(streamUrl) }
                .padding(vertical = 4.dp),
            ) {
              // Ensure the URL fits on a single line without ever truncating with "…"
              val maxWidthDp = maxWidth.value
              val charCount = streamUrl.length.coerceAtLeast(1)
              val idealSp = (maxWidthDp / (charCount * 0.62f)).coerceIn(10.5f, 14f)
              Text(
                text = streamUrl,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = idealSp.sp,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
              )
            }
          } else {
            Text(
              text = stringResource(R.string.hint_no_wifi),
              fontSize = 13.sp,
              color = MaterialTheme.colorScheme.tertiary,
              modifier = Modifier.weight(1f),
            )
          }

          Row(verticalAlignment = Alignment.CenterVertically) {
            if (streamUrl != null) {
              IconButton(
                onClick = { onCopyUrl(streamUrl) },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("copy_url_button"),
              ) {
                Icon(
                  imageVector = Icons.Filled.ContentCopy,
                  contentDescription = stringResource(R.string.action_copy_url),
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(18.dp),
                )
              }
            }

            IconButton(
              onClick = onRefreshIp,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("refresh_ip_button"),
            ) {
              Icon(
                imageVector = Icons.Outlined.Refresh,
                contentDescription = stringResource(R.string.action_refresh_ip),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }
    }
  }
}

/**
 * Single-line missing permission warning banner on the main screen:
 * - Only rendered when permission is missing.
 * - Shows warning icon + short title + right "Aç" button.
 * - Tapping the row expands/collapses the longer explanation text.
 */
@Composable
private fun MissingPermissionWarningBanner(
  icon: ImageVector,
  title: String,
  hint: String,
  actionTag: String,
  onRequestPermission: () -> Unit,
) {
  var showDetails by remember { mutableStateOf(false) }
  val warningColor = Color(0xFFFACC15)

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
    border = BorderStroke(1.dp, warningColor.copy(alpha = 0.65f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .clickable { showDetails = !showDetails }
        .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.weight(1f),
        ) {
          Icon(
            imageVector = icon,
            contentDescription = null,
            tint = warningColor,
            modifier = Modifier.size(18.dp),
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          Spacer(modifier = Modifier.width(4.dp))
          Icon(
            imageVector = if (showDetails) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
          )
        }

        TextButton(
          onClick = onRequestPermission,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag(actionTag),
        ) {
          Text(
            text = stringResource(R.string.action_open_permission_short),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
          )
        }
      }

      AnimatedVisibility(
        visible = showDetails,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
      ) {
        Text(
          text = hint,
          fontSize = 13.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
        )
      }
    }
  }
}

@Composable
private fun StageBackdropActionsRow(
  importedImageUri: Uri?,
  onImportImage: () -> Unit,
  onClearImage: () -> Unit,
  onCycleBackdrop: () -> Unit,
) {
  Row(
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    modifier = Modifier.fillMaxWidth(),
  ) {
    if (importedImageUri == null) {
      FilledTonalButton(
        onClick = onImportImage,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
          .weight(1f)
          .height(48.dp)
          .testTag("import_image_button"),
      ) {
        Icon(
          imageVector = Icons.Outlined.Image,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text = stringResource(R.string.action_import_image),
          fontSize = 14.sp,
          maxLines = 1,
        )
      }
    } else {
      OutlinedButton(
        onClick = onClearImage,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
          .weight(1f)
          .height(48.dp)
          .testTag("clear_image_button"),
      ) {
        Icon(
          imageVector = Icons.Outlined.HideImage,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text = stringResource(R.string.action_clear_image),
          fontSize = 14.sp,
          maxLines = 1,
        )
      }
    }

    OutlinedButton(
      onClick = onCycleBackdrop,
      shape = RoundedCornerShape(16.dp),
      modifier = Modifier
        .weight(1f)
        .height(48.dp)
        .testTag("toggle_backdrop_button"),
    ) {
      Icon(
        imageVector = Icons.Outlined.GridOn,
        contentDescription = null,
        modifier = Modifier.size(18.dp),
      )
      Spacer(modifier = Modifier.width(6.dp))
      Text(
        text = stringResource(R.string.action_toggle_grid),
        fontSize = 14.sp,
        maxLines = 1,
      )
    }
  }
}

/**
 * Settings Sheet (ModalBottomSheet on Phone < 560.dp) or Right Side Sheet (~420.dp on Tablet >= 560.dp).
 * Sections from top to bottom:
 * 1. Tablet: Tablet adı + Tahtalar beni hatırlasın
 * 2. Görüntü ve hız (only on phone; on tablet it is on the main screen)
 * 3. İzinler (both permissions shown with status & open buttons even when granted)
 * 4. Sorun giderme: Bağlantı Testi + caqlayan.com.tr status detail
 * 5. Tehlikeli bölge: Hatırlanan tahtaları sıfırla (red-outlined full-width button)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheetOrSidePanel(
  isTabletLayout: Boolean,
  streamQuality: StreamQualityConfig,
  cloudBridgeState: CloudBridgeUiState,
  hasOverlayPermission: Boolean,
  isAccessibilityEnabled: Boolean,
  isIgnoringBatteryOptimizations: Boolean,
  isFloatingButtonHidden: Boolean,
  onFloatingButtonHiddenChange: (Boolean) -> Unit,
  inkingHoldMs: Long,
  onInkingHoldChange: (Long) -> Unit,
  onDismiss: () -> Unit,
  onTabletNameChange: (String) -> Unit,
  onRememberBoardsChange: (Boolean) -> Unit,
  onRequestOverlayPermission: () -> Unit,
  onRequestAccessibilityPermission: () -> Unit,
  onRequestBatteryOptimizationPermission: () -> Unit,
  onOpenConnectionDiagnostics: () -> Unit,
  onRequestResetRememberedBoards: () -> Unit,
  onResolutionScaleChange: (Int) -> Unit,
  onFpsChange: (Int) -> Unit,
  onQualityPercentChange: (Int) -> Unit,
  onApplyPreset: (scale: Int, fps: Int, quality: Int) -> Unit,
) {
  if (isTabletLayout) {
    Dialog(
      onDismissRequest = onDismiss,
      properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
      Box(
        contentAlignment = Alignment.CenterEnd,
        modifier = Modifier
          .fillMaxSize()
          .clickable(onClick = onDismiss),
      ) {
        Surface(
          shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          shadowElevation = 20.dp,
          modifier = Modifier
            .width(420.dp)
            .fillMaxHeight()
            .clickable(enabled = false) {}
            .testTag("settings_panel"),
        ) {
          // Android 15+ pencereyi sistem cubuklarinin arkasina uzatiyor; en alttaki
          // "Hatirlanan tahtalari sifirla" dugmesi alt gezinme cubugunun altinda kaliyordu.
          Box(modifier = Modifier.windowInsetsPadding(WindowInsets.systemBars)) {
          SettingsPanelContent(
            includeStreamQuality = false,
            streamQuality = streamQuality,
            cloudBridgeState = cloudBridgeState,
            hasOverlayPermission = hasOverlayPermission,
            isAccessibilityEnabled = isAccessibilityEnabled,
            isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
            isFloatingButtonHidden = isFloatingButtonHidden,
            onFloatingButtonHiddenChange = onFloatingButtonHiddenChange,
            inkingHoldMs = inkingHoldMs,
            onInkingHoldChange = onInkingHoldChange,
            onDismiss = onDismiss,
            onTabletNameChange = onTabletNameChange,
            onRememberBoardsChange = onRememberBoardsChange,
            onRequestOverlayPermission = onRequestOverlayPermission,
            onRequestAccessibilityPermission = onRequestAccessibilityPermission,
            onRequestBatteryOptimizationPermission = onRequestBatteryOptimizationPermission,
            onOpenConnectionDiagnostics = onOpenConnectionDiagnostics,
            onRequestResetRememberedBoards = onRequestResetRememberedBoards,
            onResolutionScaleChange = onResolutionScaleChange,
            onFpsChange = onFpsChange,
            onQualityPercentChange = onQualityPercentChange,
            onApplyPreset = onApplyPreset,
          )
          }
        }
      }
    }
  } else {
    ModalBottomSheet(
      onDismissRequest = onDismiss,
      sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
      containerColor = MaterialTheme.colorScheme.surface,
      modifier = Modifier.testTag("settings_panel"),
    ) {
      SettingsPanelContent(
        includeStreamQuality = true,
        streamQuality = streamQuality,
        cloudBridgeState = cloudBridgeState,
        hasOverlayPermission = hasOverlayPermission,
        isAccessibilityEnabled = isAccessibilityEnabled,
        isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
        isFloatingButtonHidden = isFloatingButtonHidden,
        onFloatingButtonHiddenChange = onFloatingButtonHiddenChange,
        inkingHoldMs = inkingHoldMs,
        onInkingHoldChange = onInkingHoldChange,
        onDismiss = onDismiss,
        onTabletNameChange = onTabletNameChange,
        onRememberBoardsChange = onRememberBoardsChange,
        onRequestOverlayPermission = onRequestOverlayPermission,
        onRequestAccessibilityPermission = onRequestAccessibilityPermission,
        onRequestBatteryOptimizationPermission = onRequestBatteryOptimizationPermission,
        onOpenConnectionDiagnostics = onOpenConnectionDiagnostics,
        onRequestResetRememberedBoards = onRequestResetRememberedBoards,
        onResolutionScaleChange = onResolutionScaleChange,
        onFpsChange = onFpsChange,
        onQualityPercentChange = onQualityPercentChange,
        onApplyPreset = onApplyPreset,
      )
    }
  }
}

@Composable
private fun SettingsPanelContent(
  includeStreamQuality: Boolean,
  streamQuality: StreamQualityConfig,
  cloudBridgeState: CloudBridgeUiState,
  hasOverlayPermission: Boolean,
  isAccessibilityEnabled: Boolean,
  isIgnoringBatteryOptimizations: Boolean,
  isFloatingButtonHidden: Boolean,
  onFloatingButtonHiddenChange: (Boolean) -> Unit,
  inkingHoldMs: Long,
  onInkingHoldChange: (Long) -> Unit,
  onDismiss: () -> Unit,
  onTabletNameChange: (String) -> Unit,
  onRememberBoardsChange: (Boolean) -> Unit,
  onRequestOverlayPermission: () -> Unit,
  onRequestAccessibilityPermission: () -> Unit,
  onRequestBatteryOptimizationPermission: () -> Unit,
  onOpenConnectionDiagnostics: () -> Unit,
  onRequestResetRememberedBoards: () -> Unit,
  onResolutionScaleChange: (Int) -> Unit,
  onFpsChange: (Int) -> Unit,
  onQualityPercentChange: (Int) -> Unit,
  onApplyPreset: (scale: Int, fps: Int, quality: Int) -> Unit,
) {
  val statusText = rememberCloudBridgeStatusText(cloudBridgeState)
  val statusColor = rememberCloudBridgeStatusColor(cloudBridgeState)

  Column(
    verticalArrangement = Arrangement.spacedBy(16.dp),
    modifier = Modifier
      .fillMaxWidth()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 20.dp, vertical = 16.dp)
      .padding(bottom = 24.dp),
  ) {
    // Header
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Text(
        text = stringResource(R.string.action_show_settings),
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
      )
      IconButton(
        onClick = onDismiss,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("close_settings_button"),
      ) {
        Icon(
          imageVector = Icons.Filled.Close,
          contentDescription = stringResource(R.string.action_close),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    // 1. Tablet Section
    Column(
      verticalArrangement = Arrangement.spacedBy(12.dp),
      modifier = Modifier
        .fillMaxWidth()
        .testTag("cloud_bridge_settings_section"),
    ) {
      Text(
        text = stringResource(R.string.settings_section_tablet),
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
      )

      OutlinedTextField(
        value = cloudBridgeState.tabletName,
        onValueChange = { onTabletNameChange(it.take(CloudBridgeClient.MAX_TABLET_NAME_LENGTH)) },
        singleLine = true,
        label = { Text(stringResource(R.string.label_tablet_name)) },
        placeholder = { Text(CloudBridgeClient.defaultDeviceTabletName()) },
        leadingIcon = {
          Icon(
            imageVector = Icons.Outlined.TabletAndroid,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
          )
        },
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("tablet_name_input"),
      )

      // Standalone row for "Tahtalar beni hatırlasın"
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          verticalArrangement = Arrangement.spacedBy(2.dp),
          modifier = Modifier
            .weight(1f)
            .padding(end = 12.dp),
        ) {
          Text(
            text = stringResource(R.string.label_remember_boards),
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Text(
            text = stringResource(R.string.subtitle_remember_boards),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        Switch(
          checked = cloudBridgeState.rememberBoardsEnabled,
          onCheckedChange = onRememberBoardsChange,
          modifier = Modifier.testTag("remember_boards_switch"),
        )
      }

      // Standalone row for "Yüzen kalem düğmesi"
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          verticalArrangement = Arrangement.spacedBy(2.dp),
          modifier = Modifier
            .weight(1f)
            .padding(end = 12.dp),
        ) {
          Text(
            text = stringResource(R.string.label_floating_pen_button),
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Text(
            text = stringResource(R.string.subtitle_floating_pen_button),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        Switch(
          checked = !isFloatingButtonHidden,
          onCheckedChange = { enabled -> onFloatingButtonHiddenChange(!enabled) },
          modifier = Modifier.testTag("floating_pen_button_switch"),
        )
      }

      // "Yazarken düşük kare hızı süresi": kalem kalktıktan sonra görüntü bu kadar daha düşük kare hızında kalır.
      Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = stringResource(R.string.label_inking_hold),
          fontSize = 15.sp,
          fontWeight = FontWeight.Medium,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = stringResource(R.string.subtitle_inking_hold, com.example.data.BroadcastSessionHub.BOARD_INKING_FPS),
          fontSize = 13.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          com.example.data.BroadcastSessionHub.INKING_HOLD_CHOICES_MS.forEach { ms ->
            val label = if (ms % 1000L == 0L) "${ms / 1000L} sn" else "${ms / 1000L},${(ms % 1000L) / 100L} sn"
            FilterChip(
              selected = inkingHoldMs == ms,
              onClick = { onInkingHoldChange(ms) },
              label = {
                Text(
                  text = label,
                  fontSize = 12.sp,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              },
              modifier = Modifier
                .weight(1f)
                .testTag("inking_hold_chip_$ms"),
            )
          }
        }
      }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

    // 2. Görüntü ve hız (only in Settings on Phone; on Tablet it is on the main screen)
    if (includeStreamQuality) {
      Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        StreamQualitySettingsInner(
          streamQuality = streamQuality,
          onResolutionScaleChange = onResolutionScaleChange,
          onFpsChange = onFpsChange,
          onQualityPercentChange = onQualityPercentChange,
          onApplyPreset = onApplyPreset,
        )
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
    }

    // 3. İzinler (both permissions always shown here even when granted)
    Column(
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Text(
        text = stringResource(R.string.settings_section_permissions),
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
      )

      SettingsPermissionItem(
        isGranted = hasOverlayPermission,
        icon = Icons.Outlined.Layers,
        readyLabel = stringResource(R.string.label_overlay_status_ready),
        missingLabel = stringResource(R.string.label_overlay_status_missing),
        hint = stringResource(R.string.hint_overlay_permission),
        actionLabel = stringResource(R.string.action_grant_overlay),
        actionTag = if (hasOverlayPermission) "grant_overlay_button" else "settings_grant_overlay_button",
        onRequestPermission = onRequestOverlayPermission,
      )

      SettingsPermissionItem(
        isGranted = isAccessibilityEnabled,
        icon = Icons.Outlined.TouchApp,
        readyLabel = stringResource(R.string.label_a11y_status_ready),
        missingLabel = stringResource(R.string.label_a11y_status_missing),
        hint = stringResource(R.string.hint_a11y_permission),
        actionLabel = stringResource(R.string.action_grant_a11y),
        actionTag = if (isAccessibilityEnabled) "grant_accessibility_button" else "settings_grant_accessibility_button",
        onRequestPermission = onRequestAccessibilityPermission,
      )

      SettingsPermissionItem(
        isGranted = isIgnoringBatteryOptimizations,
        icon = Icons.Outlined.WarningAmber,
        readyLabel = stringResource(R.string.label_battery_opt_ready),
        missingLabel = stringResource(R.string.label_battery_opt_missing),
        hint = stringResource(R.string.hint_battery_opt),
        actionLabel = stringResource(R.string.action_grant_battery_opt),
        actionTag = "settings_grant_battery_opt_button",
        onRequestPermission = onRequestBatteryOptimizationPermission,
      )
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

    // USB kabloyla tahtaya baglanma
    UsbConnectSection()

    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

    // 4. Sorun giderme
    Column(
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Text(
        text = stringResource(R.string.settings_section_troubleshooting),
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
      )

      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Box(
          modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(statusColor)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = statusText,
          fontSize = 13.sp,
          color = statusColor,
        )
      }

      OutlinedButton(
        onClick = onOpenConnectionDiagnostics,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
          .testTag("open_connection_diagnostics_button"),
      ) {
        Icon(
          imageVector = Icons.Outlined.NetworkCheck,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = stringResource(R.string.action_connection_test),
          fontSize = 15.sp,
          fontWeight = FontWeight.Medium,
          maxLines = 1,
        )
      }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

    // 5. Tehlikeli bölge
    Column(
      verticalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Text(
        text = stringResource(R.string.settings_section_danger),
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.tertiary,
      )

      OutlinedButton(
        onClick = onRequestResetRememberedBoards,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.7f)),
        colors = ButtonDefaults.outlinedButtonColors(
          contentColor = MaterialTheme.colorScheme.tertiary,
        ),
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
          .testTag("reset_remembered_boards_button"),
      ) {
        Icon(
          imageVector = Icons.Outlined.DeleteSweep,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.tertiary,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = stringResource(R.string.action_reset_remembered_boards),
          fontSize = 14.sp,
          fontWeight = FontWeight.SemiBold,
          maxLines = 1,
        )
      }
    }
  }
}

@Composable
private fun SettingsPermissionItem(
  isGranted: Boolean,
  icon: ImageVector,
  readyLabel: String,
  missingLabel: String,
  hint: String,
  actionLabel: String,
  actionTag: String,
  onRequestPermission: () -> Unit,
) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      verticalAlignment = Alignment.Top,
      modifier = Modifier
        .weight(1f)
        .padding(end = 8.dp),
    ) {
      Icon(
        imageVector = if (isGranted) Icons.Filled.CheckCircle else icon,
        contentDescription = null,
        tint = if (isGranted) {
          MaterialTheme.colorScheme.secondary
        } else {
          Color(0xFFFACC15)
        },
        modifier = Modifier
          .padding(top = 2.dp)
          .size(18.dp),
      )
      Spacer(modifier = Modifier.width(10.dp))
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = if (isGranted) readyLabel else missingLabel,
          fontSize = 15.sp,
          fontWeight = FontWeight.Medium,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = hint,
          fontSize = 13.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    TextButton(
      onClick = onRequestPermission,
      modifier = Modifier
        .minimumInteractiveComponentSize()
        .testTag(actionTag),
    ) {
      Text(
        text = actionLabel,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
      )
    }
  }
}

@Composable
private fun StatusBadge(broadcastState: BroadcastState) {
  val isLive = broadcastState.status == BroadcastStatus.LIVE
  val isPaused = broadcastState.status == BroadcastStatus.PAUSED
  val hasIp = broadcastState.localIp != null
  val label = when {
    isLive -> stringResource(R.string.status_live)
    isPaused -> stringResource(R.string.status_paused)
    broadcastState.status == BroadcastStatus.STARTING -> stringResource(R.string.status_starting)
    hasIp -> stringResource(R.string.status_ready)
    else -> stringResource(R.string.status_no_network)
  }
  val container = when {
    isLive -> MaterialTheme.colorScheme.tertiaryContainer
    isPaused -> MaterialTheme.colorScheme.secondaryContainer
    hasIp -> MaterialTheme.colorScheme.primaryContainer
    else -> MaterialTheme.colorScheme.surfaceVariant
  }
  val contentColor = when {
    isLive -> MaterialTheme.colorScheme.tertiary
    isPaused -> MaterialTheme.colorScheme.secondary
    hasIp -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
  }

  Surface(
    shape = CircleShape,
    color = container,
    border = BorderStroke(1.dp, contentColor.copy(alpha = 0.5f)),
    modifier = Modifier.wrapContentWidth(),
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
      Box(
        modifier = Modifier
          .size(8.dp)
          .clip(CircleShape)
          .background(contentColor)
      )
      Spacer(modifier = Modifier.width(6.dp))
      Text(
        text = label,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = contentColor,
        maxLines = 1,
        softWrap = false,
      )
    }
  }
}

@Composable
private fun TelemetryChip(
  icon: ImageVector,
  text: String,
  highlighted: Boolean,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = CircleShape,
    color = if (highlighted) {
      MaterialTheme.colorScheme.secondaryContainer
    } else {
      MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    },
    border = BorderStroke(
      width = 1.dp,
      color = if (highlighted) {
        MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)
      } else {
        MaterialTheme.colorScheme.outline
      },
    ),
    modifier = modifier.wrapContentWidth(),
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (highlighted) {
          MaterialTheme.colorScheme.secondary
        } else {
          MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier.size(15.dp),
      )
      Spacer(modifier = Modifier.width(6.dp))
      Text(
        text = text,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = if (highlighted) {
          MaterialTheme.colorScheme.onSecondaryContainer
        } else {
          MaterialTheme.colorScheme.onSurfaceVariant
        },
        maxLines = 1,
        softWrap = false,
      )
    }
  }
}

@Composable
private fun StreamQualitySettingsSection(
  streamQuality: StreamQualityConfig,
  onResolutionScaleChange: (Int) -> Unit,
  onFpsChange: (Int) -> Unit,
  onQualityPercentChange: (Int) -> Unit,
  onApplyPreset: (scale: Int, fps: Int, quality: Int) -> Unit,
  isTablet: Boolean = true,
) {
  Surface(
    shape = RoundedCornerShape(20.dp),
    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    shadowElevation = 6.dp,
    modifier = Modifier
      .fillMaxWidth()
      .testTag("stream_quality_section"),
  ) {
    Column(
      modifier = Modifier.padding(if (isTablet) 20.dp else 16.dp),
    ) {
      StreamQualitySettingsInner(
        streamQuality = streamQuality,
        onResolutionScaleChange = onResolutionScaleChange,
        onFpsChange = onFpsChange,
        onQualityPercentChange = onQualityPercentChange,
        onApplyPreset = onApplyPreset,
      )
    }
  }
}

@Composable
private fun StreamQualitySettingsInner(
  streamQuality: StreamQualityConfig,
  onResolutionScaleChange: (Int) -> Unit,
  onFpsChange: (Int) -> Unit,
  onQualityPercentChange: (Int) -> Unit,
  onApplyPreset: (scale: Int, fps: Int, quality: Int) -> Unit,
) {
  val mbpsText = String.format(Locale.US, "~%.1f Mbps", streamQuality.maxBitrateBps / 1_000_000f)

  Column(
    verticalArrangement = Arrangement.spacedBy(10.dp),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Text(
        text = stringResource(R.string.label_stream_settings_title),
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = mbpsText,
        fontSize = 13.sp,
        fontFamily = JetBrainsMonoFontFamily,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
      )
    }

    // 3 equal-width preset chips
    Row(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      FilterChip(
        selected = streamQuality.resolutionScalePercent <= 55 && streamQuality.qualityPercent <= 55,
        onClick = { onApplyPreset(50, 30, 50) },
        label = {
          Text(
            text = stringResource(R.string.preset_ultra_fast),
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        modifier = Modifier
          .weight(1f)
          .testTag("preset_ultra_fast_button"),
      )
      FilterChip(
        selected = streamQuality.resolutionScalePercent in 60..85 && streamQuality.qualityPercent in 60..85,
        onClick = { onApplyPreset(75, 30, 75) },
        label = {
          Text(
            text = stringResource(R.string.preset_balanced),
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        modifier = Modifier
          .weight(1f)
          .testTag("preset_balanced_button"),
      )
      FilterChip(
        selected = streamQuality.resolutionScalePercent >= 90 && streamQuality.qualityPercent >= 90,
        onClick = { onApplyPreset(100, 30, 95) },
        label = {
          Text(
            text = stringResource(R.string.preset_high_clarity),
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        modifier = Modifier
          .weight(1f)
          .testTag("preset_high_clarity_button"),
      )
    }

    // 2 Sliders side-by-side: Resolution Scale + JPEG Quality
    Row(
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = stringResource(R.string.label_resolution_scale, streamQuality.resolutionScalePercent),
          fontSize = 13.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
          value = streamQuality.resolutionScalePercent.toFloat(),
          onValueChange = { onResolutionScaleChange(((it / 5f).toInt() * 5).coerceIn(40, 100)) },
          valueRange = 40f..100f,
          modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .testTag("resolution_scale_slider"),
        )
      }

      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = stringResource(R.string.label_jpeg_quality, streamQuality.qualityPercent),
          fontSize = 13.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
          value = streamQuality.qualityPercent.toFloat(),
          onValueChange = { onQualityPercentChange(((it / 5f).toInt() * 5).coerceIn(30, 100)) },
          valueRange = 30f..100f,
          modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .testTag("jpeg_quality_slider"),
        )
      }
    }

    // FPS Selection Chips (15, 24, 30, 60 FPS) in a single row
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Text(
        text = stringResource(R.string.label_fps_setting, streamQuality.fps),
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(15, 24, 30, 60).forEach { fpsOption ->
          FilterChip(
            selected = streamQuality.fps == fpsOption,
            onClick = { onFpsChange(fpsOption) },
            label = { Text("$fpsOption", fontSize = 12.sp) },
            modifier = Modifier.testTag("fps_chip_$fpsOption"),
          )
        }
      }
    }
  }
}

@Composable
private fun rememberCloudBridgeStatusText(cloudBridgeState: CloudBridgeUiState): String {
  return when (cloudBridgeState.connectionStatus) {
    CloudBridgeConnectionStatus.CONNECTED -> stringResource(R.string.status_bridge_connected)
    CloudBridgeConnectionStatus.UNREACHABLE -> {
      val reason = cloudBridgeState.unreachableReasonLabel
      if (!reason.isNullOrBlank()) {
        stringResource(R.string.status_bridge_unreachable_with_reason, reason)
      } else {
        stringResource(R.string.status_bridge_unreachable)
      }
    }
    CloudBridgeConnectionStatus.IDLE -> stringResource(R.string.status_bridge_idle)
  }
}

@Composable
private fun rememberCloudBridgeStatusColor(cloudBridgeState: CloudBridgeUiState): Color {
  return when (cloudBridgeState.connectionStatus) {
    CloudBridgeConnectionStatus.CONNECTED -> MaterialTheme.colorScheme.secondary
    CloudBridgeConnectionStatus.UNREACHABLE -> MaterialTheme.colorScheme.tertiary
    CloudBridgeConnectionStatus.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
  }
}
