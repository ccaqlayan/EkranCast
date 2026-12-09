package com.example.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as ComposeSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.data.CloudBridgeClient
import com.example.data.QrCodeFrameDecoder
import com.example.ui.theme.JetBrainsMonoFontFamily
import java.util.concurrent.Executors

data class ConnectBoardModalState(
  val isOpen: Boolean = false,
  val isConnecting: Boolean = false,
  val isSuccess: Boolean = false,
  val farkliAgWarning: Boolean = false,
  val statusOrErrorMessage: String? = null,
  val technicalDetailLine: String? = null,
  val infoMessage: String? = null,
  val lastPairingInput: String? = null,
  val browserFallbackLaunched: Boolean = false,
  val returnedFromBrowserFallback: Boolean = false,
)

@Composable
fun ConnectBoardDialog(
  modalState: ConnectBoardModalState,
  onDismiss: () -> Unit,
  onSubmitCode: (String) -> Unit,
  onInvalidQrScanned: (String) -> Unit,
  onBrowserFallbackConnect: (String) -> Unit,
) {
  val context = LocalContext.current
  val hasCameraHardware = remember {
    context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) ||
      context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA)
  }

  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.CAMERA,
      ) == PackageManager.PERMISSION_GRANTED
    )
  }

  val cameraPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission(),
  ) { granted ->
    hasCameraPermission = granted
  }

  LaunchedEffect(Unit) {
    if (hasCameraHardware && !hasCameraPermission) {
      cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }
  }

  var manualCodeInput by remember { mutableStateOf("") }
  var lastSubmittedScanCode by remember { mutableStateOf<String?>(null) }
  var lastSubmittedAtMs by remember { mutableStateOf(0L) }

  val manualDigits = manualCodeInput.replace(" ", "")
  val effectiveFallbackCode = when {
    manualDigits.length == 6 -> manualDigits
    !modalState.lastPairingInput.isNullOrBlank() -> modalState.lastPairingInput
    !lastSubmittedScanCode.isNullOrBlank() && CloudBridgeClient.isValidPairingInput(lastSubmittedScanCode) -> lastSubmittedScanCode
    else -> null
  }
  val canBrowserFallback = !effectiveFallbackCode.isNullOrBlank() && !modalState.isConnecting

  val canScanNow = !modalState.isConnecting && !modalState.isSuccess

  val handleQrDetected: (String) -> Unit = { rawQr ->
    val now = System.currentTimeMillis()
    if (rawQr != lastSubmittedScanCode || (now - lastSubmittedAtMs) >= 3000L) {
      lastSubmittedScanCode = rawQr
      lastSubmittedAtMs = now
      if (CloudBridgeClient.isValidPairingInput(rawQr)) {
        onSubmitCode(rawQr)
      } else {
        onInvalidQrScanned(context.getString(R.string.error_invalid_qr_code))
      }
    }
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    BoxWithConstraints(
      contentAlignment = Alignment.Center,
      modifier = Modifier.fillMaxSize(),
    ) {
      val isWideDialog = maxWidth >= 620.dp

      if (isWideDialog) {
        // Wide Screen (Tablet): Centered modal card with side-by-side layout
        Card(
          shape = RoundedCornerShape(20.dp),
          colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
          ),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          elevation = CardDefaults.cardElevation(defaultElevation = 18.dp),
          modifier = Modifier
            .padding(20.dp)
            .widthIn(max = 840.dp)
            .fillMaxWidth()
            .imePadding()
            .testTag("connect_board_dialog"),
        ) {
          Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
              .verticalScroll(rememberScrollState())
              .padding(20.dp),
          ) {
            ConnectBoardDialogHeader(onDismiss = onDismiss)

            Row(
              horizontalArrangement = Arrangement.spacedBy(16.dp),
              verticalAlignment = Alignment.Top,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Box(modifier = Modifier.weight(1f)) {
                QrCameraSection(
                  hasCameraHardware = hasCameraHardware,
                  hasCameraPermission = hasCameraPermission,
                  canScan = canScanNow,
                  isSquare = false,
                  onRequestCameraPermission = {
                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                  },
                  onQrDetected = handleQrDetected,
                )
              }

              Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f),
              ) {
                ManualCodeEntrySection(
                  manualCodeInput = manualCodeInput,
                  enabled = !modalState.isConnecting && !modalState.isSuccess,
                  onCodeChange = { updated ->
                    val filtered = updated.filter { it.isDigit() || it == ' ' }.take(9)
                    manualCodeInput = filtered
                  },
                  onSubmit = {
                    if (manualDigits.length == 6 || manualDigits.length == 8) {
                      onSubmitCode(manualDigits)
                    }
                  },
                )

                PairingStatusBanner(modalState = modalState)
                DesktopApprovalPrompt()

                BrowserFallbackTextAction(
                  enabled = canBrowserFallback,
                  onClick = {
                    if (effectiveFallbackCode != null) {
                      onBrowserFallbackConnect(effectiveFallbackCode)
                    }
                  },
                )
              }
            }
          }
        }
      } else {
        // Narrow Screen (Phone): Full-screen layout with square camera, manual code entry, status box, and bottom text button
        Surface(
          color = MaterialTheme.colorScheme.surface,
          modifier = Modifier
            .fillMaxSize()
            .testTag("connect_board_dialog"),
        ) {
          Column(
            verticalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
              .fillMaxSize()
              .windowInsetsPadding(WindowInsets.safeDrawing)
              .imePadding()
              .verticalScroll(rememberScrollState())
              .padding(16.dp),
          ) {
            Column(
              verticalArrangement = Arrangement.spacedBy(14.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              ConnectBoardDialogHeader(onDismiss = onDismiss)

              QrCameraSection(
                hasCameraHardware = hasCameraHardware,
                hasCameraPermission = hasCameraPermission,
                canScan = canScanNow,
                isSquare = true,
                onRequestCameraPermission = {
                  cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                },
                onQrDetected = handleQrDetected,
              )

              ManualCodeEntrySection(
                manualCodeInput = manualCodeInput,
                enabled = !modalState.isConnecting && !modalState.isSuccess,
                onCodeChange = { updated ->
                  val filtered = updated.filter { it.isDigit() || it == ' ' }.take(9)
                  manualCodeInput = filtered
                },
                onSubmit = {
                  if (manualDigits.length == 6 || manualDigits.length == 8) {
                    onSubmitCode(manualDigits)
                  }
                },
              )

              PairingStatusBanner(modalState = modalState)
              DesktopApprovalPrompt()
            }

            Box(
              contentAlignment = Alignment.Center,
              modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            ) {
              BrowserFallbackTextAction(
                enabled = canBrowserFallback,
                onClick = {
                  if (effectiveFallbackCode != null) {
                    onBrowserFallbackConnect(effectiveFallbackCode)
                  }
                },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ConnectBoardDialogHeader(onDismiss: () -> Unit) {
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
        imageVector = Icons.Filled.QrCodeScanner,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(26.dp),
      )
      Spacer(modifier = Modifier.width(10.dp))
      Column {
        Text(
          text = stringResource(R.string.title_connect_board_sheet),
          fontSize = 18.sp,
          fontWeight = FontWeight.SemiBold,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = stringResource(R.string.subtitle_connect_board_sheet),
          fontSize = 13.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    IconButton(
      onClick = onDismiss,
      modifier = Modifier
        .minimumInteractiveComponentSize()
        .testTag("close_connect_board_button"),
    ) {
      Icon(
        imageVector = Icons.Filled.Close,
        contentDescription = stringResource(R.string.action_close),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun BrowserFallbackTextAction(
  enabled: Boolean,
  onClick: () -> Unit,
) {
  TextButton(
    onClick = onClick,
    enabled = enabled,
    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    modifier = Modifier
      .minimumInteractiveComponentSize()
      .testTag("browser_fallback_connect_button"),
  ) {
    Icon(
      imageVector = Icons.Outlined.OpenInBrowser,
      contentDescription = null,
      modifier = Modifier.size(18.dp),
    )
    Spacer(modifier = Modifier.width(8.dp))
    Text(
      text = "${stringResource(R.string.action_connect_via_browser)} (${stringResource(R.string.hint_connect_via_browser)})",
      fontSize = 13.sp,
      fontWeight = FontWeight.Medium,
    )
  }
}

@Composable
private fun QrCameraSection(
  hasCameraHardware: Boolean,
  hasCameraPermission: Boolean,
  canScan: Boolean,
  isSquare: Boolean,
  onRequestCameraPermission: () -> Unit,
  onQrDetected: (String) -> Unit,
) {
  if (!hasCameraHardware) {
    return
  }

  val sizeModifier = if (isSquare) {
    Modifier
      .fillMaxWidth()
      .aspectRatio(1f)
  } else {
    Modifier
      .fillMaxWidth()
      .height(240.dp)
  }

  Surface(
    shape = RoundedCornerShape(20.dp),
    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    modifier = sizeModifier,
  ) {
    if (!hasCameraPermission) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
          .fillMaxSize()
          .padding(16.dp),
      ) {
        Icon(
          imageVector = Icons.Outlined.CameraAlt,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(32.dp),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
          text = stringResource(R.string.hint_camera_permission_needed),
          fontSize = 13.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedButton(
          onClick = onRequestCameraPermission,
          shape = RoundedCornerShape(16.dp),
          modifier = Modifier
            .height(48.dp)
            .testTag("grant_camera_permission_button"),
        ) {
          Text(stringResource(R.string.action_grant_camera))
        }
      }
    } else {
      val lifecycleOwner = LocalLifecycleOwner.current
      val currentCanScan by rememberUpdatedState(canScan)
      val currentOnQrDetected by rememberUpdatedState(onQrDetected)
      val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

      DisposableEffect(Unit) {
        onDispose {
          runCatching { analysisExecutor.shutdownNow() }
        }
      }

      Box(
        modifier = Modifier
          .fillMaxSize()
          .clip(RoundedCornerShape(20.dp)),
      ) {
        AndroidView(
          factory = { ctx ->
            val previewView = PreviewView(ctx).apply {
              implementationMode = PreviewView.ImplementationMode.COMPATIBLE
              scaleType = PreviewView.ScaleType.FILL_CENTER
            }
            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            cameraProviderFuture.addListener(
              {
                runCatching {
                  val cameraProvider = cameraProviderFuture.get()
                  val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                  }
                  @Suppress("DEPRECATION")
                  val imageAnalysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(960, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                  imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                    try {
                      if (currentCanScan && imageProxy.planes.isNotEmpty()) {
                        val plane = imageProxy.planes[0]
                        val decoded = QrCodeFrameDecoder.decodeLuminanceFrame(
                          yBuffer = plane.buffer,
                          width = imageProxy.width,
                          height = imageProxy.height,
                          rowStride = plane.rowStride,
                        )
                        if (!decoded.isNullOrBlank()) {
                          previewView.post {
                            if (currentCanScan) {
                              currentOnQrDetected(decoded)
                            }
                          }
                        }
                      }
                    } catch (_: Throwable) {
                    } finally {
                      imageProxy.close()
                    }
                  }

                  val selector = when {
                    runCatching {
                      cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                    }.getOrDefault(false) -> CameraSelector.DEFAULT_BACK_CAMERA
                    else -> CameraSelector.DEFAULT_FRONT_CAMERA
                  }

                  cameraProvider.unbindAll()
                  cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    imageAnalysis,
                  )
                }
              },
              ContextCompat.getMainExecutor(ctx),
            )
            previewView
          },
          modifier = Modifier
            .fillMaxSize()
            .testTag("qr_camera_preview"),
        )

        // Square reticle target overlay in the center
        val primaryColor = MaterialTheme.colorScheme.primary
        Canvas(modifier = Modifier.fillMaxSize()) {
          val boxSide = minOf(size.width, size.height) * 0.68f
          val left = (size.width - boxSide) / 2f
          val top = (size.height - boxSide) / 2f
          drawRoundRect(
            color = primaryColor.copy(alpha = 0.85f),
            topLeft = Offset(left, top),
            size = ComposeSize(boxSide, boxSide),
            cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
            style = Stroke(width = 2.5.dp.toPx()),
          )
        }
      }
    }
  }
}

@Composable
private fun ManualCodeEntrySection(
  manualCodeInput: String,
  enabled: Boolean,
  onCodeChange: (String) -> Unit,
  onSubmit: () -> Unit,
) {
  val digitCount = manualCodeInput.count { it.isDigit() }
  Column(
    verticalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Text(
      text = stringResource(R.string.label_manual_code_entry),
      fontSize = 15.sp,
      fontWeight = FontWeight.SemiBold,
      color = MaterialTheme.colorScheme.onSurface,
    )

    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      OutlinedTextField(
        value = manualCodeInput,
        onValueChange = onCodeChange,
        enabled = enabled,
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        placeholder = {
          Text(
            text = stringResource(R.string.placeholder_six_digit_code),
            fontSize = 14.sp,
          )
        },
        textStyle = MaterialTheme.typography.titleMedium.copy(
          fontFamily = JetBrainsMonoFontFamily,
          fontWeight = FontWeight.Bold,
          fontSize = 18.sp,
          letterSpacing = 2.5.sp,
        ),
        keyboardOptions = KeyboardOptions(
          keyboardType = KeyboardType.Number,
          imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
          onDone = {
            if ((digitCount == 6 || digitCount == 8) && enabled) onSubmit()
          }
        ),
        modifier = Modifier
          .weight(1f)
          .testTag("manual_board_code_input"),
      )

      Button(
        onClick = onSubmit,
        enabled = enabled && (digitCount == 6 || digitCount == 8),
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
        modifier = Modifier
          .height(56.dp)
          .testTag("submit_board_code_button"),
      ) {
        Text(
          text = stringResource(R.string.action_submit_board_code),
          fontSize = 15.sp,
          fontWeight = FontWeight.Bold,
        )
      }
    }
  }
}

/** Elle yazilan 8 haneli kodda: tahtanin adresi sorulur (karekodda adres oldugu icin sorulmaz). */
@Composable
private fun DesktopApprovalPrompt() {
  val state by com.example.server.DesktopPairing.state.collectAsState()
  val waiting = state as? com.example.server.DesktopPairing.State.AwaitingApproval ?: return
  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.tertiaryContainer,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("desktop_approval_prompt"),
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(14.dp)) {
      Text(
        text = stringResource(R.string.desktop_pair_approval_title, waiting.ip),
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
      )
      Text(
        text = stringResource(R.string.desktop_pair_approval_body),
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
      )
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
          onClick = { com.example.server.DesktopPairing.answerApproval(true) },
          modifier = Modifier.testTag("desktop_approval_allow"),
        ) { Text(stringResource(R.string.desktop_pair_allow)) }
        OutlinedButton(
          onClick = { com.example.server.DesktopPairing.answerApproval(false) },
          modifier = Modifier.testTag("desktop_approval_deny"),
        ) { Text(stringResource(R.string.desktop_pair_deny)) }
      }
    }
  }
}

@Composable
private fun PairingStatusBanner(
  modalState: ConnectBoardModalState,
) {
  val hasError = !modalState.statusOrErrorMessage.isNullOrBlank()
  val hasInfo = !modalState.infoMessage.isNullOrBlank() || modalState.returnedFromBrowserFallback
  val visible = modalState.isConnecting || modalState.isSuccess || hasError || hasInfo

  AnimatedVisibility(visible = visible) {
    val containerColor = when {
      modalState.isSuccess -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f)
      modalState.isConnecting -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
      hasError -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f)
      else -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    }
    val borderColor = when {
      modalState.isSuccess -> MaterialTheme.colorScheme.secondary
      modalState.isConnecting -> MaterialTheme.colorScheme.primary
      hasError -> MaterialTheme.colorScheme.error
      else -> MaterialTheme.colorScheme.primary
    }

    Surface(
      shape = RoundedCornerShape(16.dp),
      color = containerColor,
      border = BorderStroke(1.dp, borderColor.copy(alpha = 0.7f)),
      modifier = Modifier
        .fillMaxWidth()
        .testTag("pairing_status_banner"),
    ) {
      Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(14.dp),
      ) {
        Row(
          verticalAlignment = Alignment.Top,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          when {
            modalState.isConnecting -> {
              CircularProgressIndicator(
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(20.dp),
              )
              Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                  text = stringResource(R.string.status_connecting_board),
                  fontSize = 15.sp,
                  fontWeight = FontWeight.SemiBold,
                  color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                if (!modalState.infoMessage.isNullOrBlank()) {
                  Text(
                    text = modalState.infoMessage,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.testTag("pairing_connecting_info"),
                  )
                }
              }
            }
            modalState.isSuccess -> {
              Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(22.dp),
              )
              Text(
                text = stringResource(R.string.status_board_connected),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
              )
            }
            hasError -> {
              Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier
                  .padding(top = 2.dp)
                  .size(20.dp),
              )
              Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // Full error message is never truncated
                Text(
                  text = modalState.statusOrErrorMessage!!,
                  fontSize = 14.sp,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                )
                if (!modalState.technicalDetailLine.isNullOrBlank()) {
                  Text(
                    text = modalState.technicalDetailLine,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall.copy(
                      fontFamily = JetBrainsMonoFontFamily,
                      fontSize = 12.sp,
                    ),
                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                    modifier = Modifier.testTag("pairing_error_technical_detail"),
                  )
                }
              }
            }
            hasInfo -> {
              Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                  .padding(top = 2.dp)
                  .size(20.dp),
              )
              Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val mainInfo = if (modalState.returnedFromBrowserFallback) {
                  stringResource(R.string.status_browser_fallback_note)
                } else {
                  modalState.infoMessage.orEmpty()
                }
                Text(
                  text = mainInfo,
                  fontSize = 14.sp,
                  color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                if (!modalState.technicalDetailLine.isNullOrBlank() && !modalState.returnedFromBrowserFallback) {
                  Text(
                    text = modalState.technicalDetailLine,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall.copy(
                      fontFamily = JetBrainsMonoFontFamily,
                      fontSize = 12.sp,
                    ),
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                    modifier = Modifier.testTag("pairing_error_technical_detail"),
                  )
                }
              }
            }
          }
        }

        if (modalState.returnedFromBrowserFallback && !modalState.infoMessage.isNullOrBlank() && hasError) {
          Text(
            text = stringResource(R.string.status_browser_fallback_note),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onErrorContainer,
          )
        }

        if (modalState.isSuccess && modalState.farkliAgWarning) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(12.dp))
              .background(Color(0xFFFACC15).copy(alpha = 0.16f))
              .padding(8.dp),
          ) {
            Icon(
              imageVector = Icons.Outlined.WarningAmber,
              contentDescription = null,
              tint = Color(0xFFFACC15),
              modifier = Modifier.size(18.dp),
            )
            Text(
              text = stringResource(R.string.warning_different_network),
              fontSize = 13.sp,
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
        }
      }
    }
  }
}
