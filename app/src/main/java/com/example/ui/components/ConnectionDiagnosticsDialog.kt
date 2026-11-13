package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.ConnectionDiagnosticsState
import com.example.data.DiagnosticStepResult
import com.example.data.DiagnosticStepStatus
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun ConnectionDiagnosticsDialog(
  state: ConnectionDiagnosticsState,
  onRerun: () -> Unit,
  onCopyReport: () -> Unit,
  onDismiss: () -> Unit,
) {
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
        // Wide Screen (Tablet): Centered window with scrollable step list and pinned bottom summary/actions
        Card(
          shape = RoundedCornerShape(20.dp),
          colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
          ),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
          elevation = CardDefaults.cardElevation(defaultElevation = 18.dp),
          modifier = Modifier
            .padding(20.dp)
            .widthIn(max = 880.dp)
            .heightIn(max = (maxHeight - 40.dp).coerceAtLeast(360.dp))
            .fillMaxWidth()
            .testTag("connection_diagnostics_dialog"),
        ) {
          ConnectionDiagnosticsContent(
            state = state,
            onRerun = onRerun,
            onCopyReport = onCopyReport,
            onDismiss = onDismiss,
            modifier = Modifier
              .fillMaxWidth()
              .padding(20.dp),
          )
        }
      } else {
        // Narrow Screen (Phone): Full-screen layout with scrollable 10-step list and pinned bottom summary/actions
        Surface(
          color = MaterialTheme.colorScheme.surface,
          modifier = Modifier
            .fillMaxSize()
            .testTag("connection_diagnostics_dialog"),
        ) {
          ConnectionDiagnosticsContent(
            state = state,
            onRerun = onRerun,
            onCopyReport = onCopyReport,
            onDismiss = onDismiss,
            modifier = Modifier
              .fillMaxSize()
              .windowInsetsPadding(WindowInsets.safeDrawing)
              .padding(16.dp),
          )
        }
      }
    }
  }
}

@Composable
private fun ConnectionDiagnosticsContent(
  state: ConnectionDiagnosticsState,
  onRerun: () -> Unit,
  onCopyReport: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    verticalArrangement = Arrangement.spacedBy(10.dp),
    modifier = modifier,
  ) {
    // Header row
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
          imageVector = Icons.Outlined.NetworkCheck,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(24.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column {
          Text(
            text = stringResource(R.string.title_connection_diagnostics),
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Text(
            text = stringResource(R.string.subtitle_connection_diagnostics),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }

      IconButton(
        onClick = onDismiss,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("close_diagnostics_button"),
      ) {
        Icon(
          imageVector = Icons.Filled.Close,
          contentDescription = stringResource(R.string.action_close),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    // Scrollable 10-step list (takes remaining vertical space so summary & buttons stay pinned at bottom)
    Column(
      verticalArrangement = Arrangement.spacedBy(6.dp),
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        .verticalScroll(rememberScrollState()),
    ) {
      for (step in state.steps) {
        DiagnosticStepRow(step = step)
      }
    }

    // Pinned Verdict Summary Box
    if (state.summary.isNotBlank()) {
      val step6Passed = state.steps.getOrNull(5)?.status == DiagnosticStepStatus.PASS
      val step9Passed = state.steps.getOrNull(8)?.status == DiagnosticStepStatus.PASS
      val verdictBorder = when {
        step6Passed && step9Passed -> MaterialTheme.colorScheme.secondary
        step6Passed -> Color(0xFFFACC15)
        else -> MaterialTheme.colorScheme.error
      }
      Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, verdictBorder.copy(alpha = 0.75f)),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("diagnostics_summary_box"),
      ) {
        Column(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
          Text(
            text = "Özet: ${state.summary}",
            style = MaterialTheme.typography.bodySmall.copy(
              fontFamily = JetBrainsMonoFontFamily,
              fontSize = 12.sp,
              lineHeight = 16.sp,
              fontWeight = FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
      }
    }

    // Pinned Action Bar: Copy + Re-run
    Row(
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      OutlinedButton(
        onClick = onCopyReport,
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
        modifier = Modifier
          .weight(1f)
          .height(48.dp)
          .testTag("copy_diagnostics_button"),
      ) {
        Icon(
          imageVector = Icons.Outlined.ContentCopy,
          contentDescription = null,
          modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text = stringResource(R.string.action_copy_diagnostics),
          fontSize = 14.sp,
          fontWeight = FontWeight.Medium,
          maxLines = 1,
        )
      }

      Button(
        onClick = onRerun,
        enabled = !state.isRunning,
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
        modifier = Modifier
          .weight(1f)
          .height(48.dp)
          .testTag("rerun_diagnostics_button"),
      ) {
        Icon(
          imageVector = Icons.Outlined.Refresh,
          contentDescription = null,
          modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text = stringResource(R.string.action_rerun_diagnostics),
          fontSize = 14.sp,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
        )
      }
    }
  }
}

@Composable
private fun DiagnosticStepRow(step: DiagnosticStepResult) {
  val bg = when (step.status) {
    DiagnosticStepStatus.FAIL -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.28f)
    DiagnosticStepStatus.WARN -> Color(0xFFFACC15).copy(alpha = 0.12f)
    else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
  }

  Column(
    verticalArrangement = Arrangement.spacedBy(3.dp),
    modifier = Modifier
      .fillMaxWidth()
      .background(bg, shape = RoundedCornerShape(10.dp))
      .padding(horizontal = 10.dp, vertical = 7.dp),
  ) {
    // Top line: Status icon + Step title + Duration on right
    Row(
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.weight(1f),
      ) {
        when (step.status) {
          DiagnosticStepStatus.PASS -> Icon(
            imageVector = Icons.Filled.CheckCircle,
            contentDescription = "Başarılı",
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(16.dp),
          )
          DiagnosticStepStatus.FAIL -> Icon(
            imageVector = Icons.Outlined.Cancel,
            contentDescription = "Başarısız",
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(16.dp),
          )
          DiagnosticStepStatus.WARN -> Icon(
            imageVector = Icons.Outlined.WarningAmber,
            contentDescription = "Uyarı",
            tint = Color(0xFFFACC15),
            modifier = Modifier.size(16.dp),
          )
          DiagnosticStepStatus.RUNNING -> CircularProgressIndicator(
            strokeWidth = 2.dp,
            modifier = Modifier.size(15.dp),
          )
          DiagnosticStepStatus.PENDING -> Spacer(modifier = Modifier.size(16.dp))
        }

        Spacer(modifier = Modifier.width(8.dp))

        Text(
          text = "${step.number}. ${step.title}",
          style = MaterialTheme.typography.labelMedium.copy(
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
          ),
          color = MaterialTheme.colorScheme.onSurface,
        )
      }

      if (step.durationMs != null) {
        Text(
          text = "${step.durationMs} ms",
          style = MaterialTheme.typography.labelSmall.copy(
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 12.sp,
          ),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    // Bottom line: Full result detail (wraps without truncation, 12.sp monospace)
    Text(
      text = step.detail,
      style = MaterialTheme.typography.bodySmall.copy(
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 12.sp,
        lineHeight = 16.sp,
      ),
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(start = 24.dp),
    )
  }
}
