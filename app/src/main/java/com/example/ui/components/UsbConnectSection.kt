package com.example.ui.components

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.service.UsbVideoHub
import kotlinx.coroutines.delay

/** Tabletin USB hata ayiklama ayari acik mi (tahtadaki program adb ile baglanir). */
internal fun isUsbDebuggingEnabled(context: Context): Boolean =
  runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1 }
    .getOrDefault(false)

private fun openDeveloperOptions(context: Context) {
  val intents = listOf(
    Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
    Intent(Settings.ACTION_DEVICE_INFO_SETTINGS),
    Intent(Settings.ACTION_SETTINGS),
  )
  for (intent in intents) {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(intent) }.isSuccess) return
  }
}

/** Ayarlar panelindeki "Tahtaya USB kabloyla bagla" bolumu: aciklama, adimlar, USB hata ayiklama durumu. */
@Composable
internal fun UsbConnectSection() {
  val context = LocalContext.current
  var adbOn by remember { mutableStateOf(isUsbDebuggingEnabled(context)) }
  // Ogretmen ayarlardan donunce durum guncellensin.
  LaunchedEffect(Unit) {
    while (true) {
      delay(2000L)
      adbOn = isUsbDebuggingEnabled(context)
    }
  }
  val usbBoards by UsbVideoHub.clientCount.collectAsState()
  val okColor = MaterialTheme.colorScheme.secondary
  val warnColor = MaterialTheme.colorScheme.tertiary

  Column(
    verticalArrangement = Arrangement.spacedBy(10.dp),
    modifier = Modifier.fillMaxWidth().testTag("usb_connect_section"),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
        imageVector = Icons.Outlined.Usb,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(20.dp),
      )
      Spacer(modifier = Modifier.width(8.dp))
      Text(
        text = stringResource(R.string.settings_section_usb),
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
      )
    }
    Text(
      text = stringResource(R.string.usb_hint),
      fontSize = 13.sp,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(
        modifier = Modifier
          .size(8.dp)
          .clip(CircleShape)
          .background(if (adbOn) okColor else warnColor)
      )
      Spacer(modifier = Modifier.width(8.dp))
      Text(
        text = stringResource(if (adbOn) R.string.usb_debug_on else R.string.usb_debug_off),
        fontSize = 13.sp,
        color = if (adbOn) okColor else warnColor,
        modifier = Modifier.testTag("usb_debug_status"),
      )
    }
    if (usbBoards > 0) {
      Text(
        text = stringResource(R.string.usb_connected_boards, usbBoards),
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = okColor,
      )
    }
    Text(
      text = stringResource(R.string.usb_steps),
      fontSize = 13.sp,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(
      onClick = { openDeveloperOptions(context) },
      shape = RoundedCornerShape(16.dp),
      modifier = Modifier
        .fillMaxWidth()
        .height(48.dp)
        .testTag("open_developer_options_button"),
    ) {
      Text(
        text = stringResource(R.string.action_open_developer_options),
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
      )
    }
  }
}
