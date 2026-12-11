package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.TabletAndroid
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.BoardDirectory
import com.example.data.BoardRoute
import com.example.data.BoardTablet
import com.example.data.BroadcastSessionHub
import com.example.data.ForgetQueue
import com.example.data.ConnectedBoard
import com.example.data.KnownBoard
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Yayin kartindaki "9B tahtası bağlı" hapi: dokununca bagli tahtalar acilir. */
@Composable
internal fun BoardsChip(
  text: String,
  highlighted: Boolean,
  onClick: () -> Unit,
) {
  val accent = if (highlighted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
  Surface(
    shape = CircleShape,
    color = if (highlighted) {
      MaterialTheme.colorScheme.secondaryContainer
    } else {
      MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    },
    border = BorderStroke(1.dp, if (highlighted) accent.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outline),
    modifier = Modifier
      .clip(CircleShape)
      .clickable(onClick = onClick)
      .testTag("boards_chip"),
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
    ) {
      Icon(Icons.Outlined.TabletAndroid, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
      Spacer(modifier = Modifier.width(7.dp))
      Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = if (highlighted) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 420.dp),
      )
      Icon(
        Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = accent,
        modifier = Modifier.size(18.dp),
      )
    }
  }
}

/** Bagli tahtalar ve daha once baglananlar; her tahtaya sinif adi verilebilir. */
@Composable
internal fun ConnectedBoardsSheet(onDismiss: () -> Unit) {
  val connected by BoardDirectory.connected.collectAsState()
  val known by BoardDirectory.known.collectAsState()
  val boards = remember(connected) { BoardDirectory.distinctBoards(connected) }
  val connectedIds = boards.mapNotNull { it.boardId }.toSet()
  val others = known.values
    .filter { it.id !in connectedIds }
    .sortedByDescending { it.lastSeenMs }
    .take(30)

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      shape = RoundedCornerShape(28.dp),
      color = MaterialTheme.colorScheme.surface,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
      modifier = Modifier
        .padding(24.dp)
        .widthIn(max = 600.dp)
        .fillMaxWidth()
        .testTag("boards_sheet"),
    ) {
      Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
          .verticalScroll(rememberScrollState())
          .padding(22.dp),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
          Text(
            text = stringResource(R.string.boards_sheet_title),
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
          )
          IconButton(onClick = onDismiss, modifier = Modifier.testTag("boards_close_button")) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.boards_close))
          }
        }
        Text(
          text = stringResource(R.string.boards_hint),
          fontSize = 13.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (boards.isEmpty()) {
          Text(
            text = stringResource(R.string.boards_sheet_none),
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp),
          )
        }
        boards.forEachIndexed { index, board ->
          ConnectedBoardRow(board = board, known = known, index = index)
        }

        if (others.isNotEmpty()) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
          Text(
            text = stringResource(R.string.boards_known_title),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
          )
          others.forEach { record -> KnownBoardRow(record) }
        }
      }
    }
  }
}

@Composable
private fun ConnectedBoardRow(board: ConnectedBoard, known: Map<String, KnownBoard>, index: Int) {
  val name = BoardDirectory.displayName(board, known)
  val (icon, routeLabel) = routeInfo(board.route)
  val details = listOfNotNull(
    routeLabel,
    board.address,
    board.browser?.takeIf { it.isNotBlank() && board.route != BoardRoute.SITE },
    stringResource(R.string.boards_connected_at, formatTime(board.connectedAtMs)),
  ).joinToString(" · ")
  var confirmKick by remember(board.clientId) { mutableStateOf(false) }
  val shownName = name ?: stringResource(R.string.boards_unnamed)

  if (confirmKick) {
    AlertDialog(
      onDismissRequest = { confirmKick = false },
      title = { Text(stringResource(R.string.boards_kick_confirm_title, shownName)) },
      text = { Text(stringResource(R.string.boards_kick_confirm_body)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirmKick = false
            // Ayni tahtanin tum baglantilari (ornegin sayfa + ikinci sekme) birlikte cikarilir.
            val key = board.boardId ?: board.clientId
            val ids = BoardDirectory.connected.value
              .filter { (it.boardId ?: it.clientId) == key }
              .map { it.clientId }
              .ifEmpty { listOf(board.clientId) }
            BroadcastSessionHub.kickBoard(ids)
          },
          modifier = Modifier.testTag("board_kick_confirm"),
        ) {
          Text(stringResource(R.string.boards_kick_confirm_yes), color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmKick = false }) { Text(stringResource(R.string.boards_tablets_confirm_no)) }
      },
    )
  }

  Surface(
    shape = RoundedCornerShape(20.dp),
    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(12.dp),
      modifier = Modifier.padding(16.dp),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
          contentAlignment = Alignment.Center,
          modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.15f)),
        ) {
          Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(22.dp))
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = name ?: stringResource(R.string.boards_unnamed),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = if (name != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Text(
            text = details,
            fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Spacer(modifier = Modifier.width(8.dp))
        OutlinedButton(
          onClick = { confirmKick = true },
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
          modifier = Modifier
            .heightIn(min = 44.dp)
            .testTag("board_kick_$index"),
        ) {
          Text(
            stringResource(R.string.boards_kick),
            color = MaterialTheme.colorScheme.error,
            fontWeight = FontWeight.SemiBold,
          )
        }
      }
      val boardId = board.boardId
      if (boardId != null) {
        BoardNameEditor(boardId = boardId, currentName = name.orEmpty(), tagSuffix = "connected_$index")
        known[boardId]?.let { BoardTabletsSection(it) }
      } else {
        Text(
          text = stringResource(R.string.boards_no_id_hint),
          fontSize = 12.5.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun KnownBoardRow(record: KnownBoard) {
  var editing by remember(record.id) { mutableStateOf(false) }
  val (icon, routeLabel) = routeInfo(record.lastRoute)
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 44.dp),
    ) {
      Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
      Spacer(modifier = Modifier.width(12.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = record.name.ifEmpty { stringResource(R.string.boards_unnamed) },
          fontSize = 15.sp,
          fontWeight = FontWeight.SemiBold,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = routeLabel + " · " + stringResource(R.string.boards_last_seen, formatTime(record.lastSeenMs)),
          fontSize = 12.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      TextButton(onClick = { editing = !editing }) {
        Text(stringResource(R.string.boards_rename))
      }
      TextButton(onClick = { BoardDirectory.forget(record.id) }) {
        Text(stringResource(R.string.boards_forget), color = MaterialTheme.colorScheme.error)
      }
    }
    if (editing) {
      BoardNameEditor(
        boardId = record.id,
        currentName = record.name,
        tagSuffix = "known_" + record.id.take(6),
        onSaved = { editing = false },
      )
    }
    BoardTabletsSection(record)
  }
}

/**
 * Tahtanin hatirladigi tabletler (tahtanin son bildirdigi liste). Silme yalnizca buradan yapilir: tahtadaki
 * sayfada silme dugmesi yoktur (ogrenciler kurcalamasin).
 */
@Composable
private fun BoardTabletsSection(record: KnownBoard) {
  if (record.tablets.isEmpty()) return
  val pending by ForgetQueue.items.collectAsState()
  val myShort = remember { BroadcastSessionHub.getCloudBridgeClient()?.tabletKimlik()?.take(12) }
  var confirm by remember(record.id) { mutableStateOf<BoardTablet?>(null) }

  Column(
    verticalArrangement = Arrangement.spacedBy(6.dp),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("board_tablets_" + record.id.take(6)),
  ) {
    Text(
      text = stringResource(R.string.boards_tablets_title),
      fontSize = 13.sp,
      fontWeight = FontWeight.SemiBold,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    record.tablets.forEach { tablet ->
      val isPending = pending.any { it.boardId == record.id && it.shortId == tablet.shortId }
      val isMe = tablet.shortId == myShort
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = 40.dp)
          .padding(start = 8.dp),
      ) {
        Icon(
          Icons.Outlined.TabletAndroid,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = tablet.name + if (isMe) " (" + stringResource(R.string.boards_tablets_this) + ")" else "",
            fontSize = 14.sp,
            fontWeight = if (isMe) FontWeight.SemiBold else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (isPending) {
            Text(
              text = stringResource(R.string.boards_tablets_pending),
              fontSize = 12.sp,
              color = MaterialTheme.colorScheme.secondary,
            )
          }
        }
        if (!isPending) {
          TextButton(
            onClick = { confirm = tablet },
            modifier = Modifier.testTag("board_tablet_delete_" + tablet.shortId),
          ) {
            Text(stringResource(R.string.boards_tablets_delete), color = MaterialTheme.colorScheme.error)
          }
        }
      }
    }
  }

  val target = confirm
  if (target != null) {
    AlertDialog(
      onDismissRequest = { confirm = null },
      title = { Text(stringResource(R.string.boards_tablets_confirm_title, target.name)) },
      text = { Text(stringResource(R.string.boards_tablets_confirm_body)) },
      confirmButton = {
        TextButton(
          onClick = {
            ForgetQueue.add(record.id, target.shortId)
            confirm = null
          },
          modifier = Modifier.testTag("board_tablet_delete_confirm"),
        ) {
          Text(stringResource(R.string.boards_tablets_confirm_yes), color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.boards_tablets_confirm_no)) }
      },
    )
  }
}

@Composable
private fun BoardNameEditor(
  boardId: String,
  currentName: String,
  tagSuffix: String,
  onSaved: () -> Unit = {},
) {
  val focus = LocalFocusManager.current
  var text by remember(boardId, currentName) { mutableStateOf(currentName) }
  val trimmed = BoardDirectory.sanitizeName(text).orEmpty()
  val changed = trimmed != currentName
  val save = {
    BoardDirectory.rename(boardId, text)
    focus.clearFocus()
    onSaved()
  }
  Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
    OutlinedTextField(
      value = text,
      onValueChange = { text = it.take(BoardDirectory.MAX_NAME_LENGTH) },
      singleLine = true,
      label = { Text(stringResource(R.string.boards_name_label)) },
      keyboardOptions = KeyboardOptions(
        capitalization = KeyboardCapitalization.Characters,
        imeAction = ImeAction.Done,
      ),
      keyboardActions = KeyboardActions(onDone = { if (changed) save() }),
      shape = RoundedCornerShape(14.dp),
      modifier = Modifier
        .weight(1f)
        .testTag("board_name_field_$tagSuffix"),
    )
    Spacer(modifier = Modifier.width(10.dp))
    FilledTonalButton(
      onClick = { save() },
      enabled = changed,
      shape = RoundedCornerShape(14.dp),
      modifier = Modifier
        .heightIn(min = 52.dp)
        .testTag("board_save_$tagSuffix"),
    ) {
      Text(stringResource(R.string.boards_save), fontWeight = FontWeight.SemiBold)
    }
  }
}

@Composable
private fun routeInfo(route: BoardRoute): Pair<ImageVector, String> = when (route) {
  BoardRoute.WIFI -> Icons.Outlined.Wifi to stringResource(R.string.boards_route_wifi)
  BoardRoute.USB -> Icons.Outlined.Usb to stringResource(R.string.boards_route_usb)
  BoardRoute.SITE -> Icons.Outlined.Language to stringResource(R.string.boards_route_site)
}

/** Bugunse "14:05", degilse "8 Ara 14:05". */
private fun formatTime(ms: Long): String {
  val tr = Locale.forLanguageTag("tr")
  val then = Calendar.getInstance().apply { timeInMillis = ms }
  val now = Calendar.getInstance()
  val sameDay = then.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
    then.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
  val pattern = if (sameDay) "HH:mm" else "d MMM HH:mm"
  return SimpleDateFormat(pattern, tr).format(Date(ms))
}
