package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.outlined.AutoFixNormal
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.DrawingTool
import com.example.ui.theme.StudioInkPalette

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun FloatingDrawingToolbar(
  selectedTool: DrawingTool,
  selectedColorHex: String,
  strokeScale: Float,
  isEphemeralMode: Boolean,
  canUndo: Boolean,
  onSelectTool: (DrawingTool) -> Unit,
  onToggleEphemeralMode: () -> Unit,
  onSelectColorHex: (String) -> Unit,
  onOpenCustomColorPicker: () -> Unit,
  onStrokeScaleChange: (Float) -> Unit,
  onUndo: () -> Unit,
  onClearAll: () -> Unit,
  isCompactHeight: Boolean = false,
  modifier: Modifier = Modifier,
) {
  var showPhoneOptionsSheet by remember { mutableStateOf(false) }

  BoxWithConstraints(modifier = modifier) {
    val isPhoneToolbar = maxWidth < 560.dp

    if (isPhoneToolbar) {
      Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shadowElevation = 10.dp,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("floating_drawing_toolbar"),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
          PhoneVerticalToolButton(
            selected = selectedTool == DrawingTool.PEN,
            icon = Icons.Filled.Edit,
            label = stringResource(R.string.tool_pen),
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedContentColor = MaterialTheme.colorScheme.primary,
            onClick = { onSelectTool(DrawingTool.PEN) },
            onLongClick = { showPhoneOptionsSheet = true },
            modifier = Modifier
              .weight(1f)
              .testTag("tool_pen_button"),
          )

          PhoneVerticalToolButton(
            selected = selectedTool == DrawingTool.HIGHLIGHTER,
            icon = Icons.Filled.Brush,
            label = stringResource(R.string.tool_highlighter),
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedContentColor = MaterialTheme.colorScheme.primary,
            onClick = { onSelectTool(DrawingTool.HIGHLIGHTER) },
            onLongClick = { showPhoneOptionsSheet = true },
            modifier = Modifier
              .weight(1f)
              .testTag("tool_highlighter_button"),
          )

          PhoneVerticalToolButton(
            selected = selectedTool == DrawingTool.ERASER,
            icon = Icons.Outlined.AutoFixNormal,
            label = stringResource(R.string.tool_eraser),
            selectedContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
            selectedContentColor = MaterialTheme.colorScheme.tertiary,
            onClick = { onSelectTool(DrawingTool.ERASER) },
            onLongClick = { showPhoneOptionsSheet = true },
            modifier = Modifier
              .weight(1f)
              .testTag("tool_eraser_button"),
          )

          PhoneVerticalToolButton(
            selected = isEphemeralMode,
            icon = if (isEphemeralMode) Icons.Outlined.Timer else Icons.Outlined.PushPin,
            label = if (isEphemeralMode) {
              stringResource(R.string.tool_ephemeral)
            } else {
              stringResource(R.string.tool_permanent)
            },
            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            selectedContentColor = MaterialTheme.colorScheme.secondary,
            onClick = onToggleEphemeralMode,
            onLongClick = { showPhoneOptionsSheet = true },
            modifier = Modifier
              .weight(1f)
              .testTag("tool_ephemeral_button"),
          )

          // Small chevron + current color dot button to open color/stroke/undo/clear options
          Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
              .size(48.dp)
              .clip(RoundedCornerShape(14.dp))
              .clickable { showPhoneOptionsSheet = true }
              .testTag("open_brush_options_button"),
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.Center,
            ) {
              Box(
                modifier = Modifier
                  .size(16.dp)
                  .clip(CircleShape)
                  .background(parseHexColorSafe(selectedColorHex))
                  .border(1.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
              )
              Icon(
                imageVector = Icons.Filled.ExpandLess,
                contentDescription = stringResource(R.string.label_brush_options_sheet),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
              )
            }
          }
        }
      }
    } else {
      Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shadowElevation = 14.dp,
        modifier = Modifier.testTag("floating_drawing_toolbar"),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier
            .horizontalScroll(rememberScrollState())
            .padding(
              horizontal = 12.dp,
              vertical = if (isCompactHeight) 2.dp else 6.dp,
            ),
        ) {
          // Pen
          FilterChip(
            selected = selectedTool == DrawingTool.PEN,
            onClick = { onSelectTool(DrawingTool.PEN) },
            label = { Text(stringResource(R.string.tool_pen)) },
            leadingIcon = {
              Icon(
                imageVector = Icons.Filled.Edit,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
            },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
              selectedLabelColor = MaterialTheme.colorScheme.primary,
              selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
            ),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("tool_pen_button"),
          )

          // Highlighter
          FilterChip(
            selected = selectedTool == DrawingTool.HIGHLIGHTER,
            onClick = { onSelectTool(DrawingTool.HIGHLIGHTER) },
            label = { Text(stringResource(R.string.tool_highlighter)) },
            leadingIcon = {
              Icon(
                imageVector = Icons.Filled.Brush,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
            },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
              selectedLabelColor = MaterialTheme.colorScheme.primary,
              selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
            ),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("tool_highlighter_button"),
          )

          // Eraser
          FilterChip(
            selected = selectedTool == DrawingTool.ERASER,
            onClick = { onSelectTool(DrawingTool.ERASER) },
            label = { Text(stringResource(R.string.tool_eraser)) },
            leadingIcon = {
              Icon(
                imageVector = Icons.Outlined.AutoFixNormal,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
            },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
              selectedLabelColor = MaterialTheme.colorScheme.tertiary,
              selectedLeadingIconColor = MaterialTheme.colorScheme.tertiary,
            ),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("tool_eraser_button"),
          )

          // Permanent vs Ephemeral (Auto-Fading 3s) Toggle
          FilterChip(
            selected = isEphemeralMode,
            onClick = onToggleEphemeralMode,
            label = {
              Text(
                if (isEphemeralMode) {
                  stringResource(R.string.tool_ephemeral)
                } else {
                  stringResource(R.string.tool_permanent)
                }
              )
            },
            leadingIcon = {
              Icon(
                imageVector = if (isEphemeralMode) Icons.Outlined.Timer else Icons.Outlined.PushPin,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
            },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
              selectedLabelColor = MaterialTheme.colorScheme.secondary,
              selectedLeadingIconColor = MaterialTheme.colorScheme.secondary,
            ),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("tool_ephemeral_button"),
          )

          VerticalDivider(
            modifier = Modifier
              .height(28.dp)
              .padding(horizontal = 2.dp),
            color = MaterialTheme.colorScheme.outline,
          )

          // Color Swatches
          StudioInkPalette.forEachIndexed { index, swatch ->
            val isSelected = selectedColorHex.equals(swatch.hex, ignoreCase = true)
            val swatchDesc = stringResource(R.string.cd_color_swatch, swatch.name)
            Box(
              contentAlignment = Alignment.Center,
              modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable { onSelectColorHex(swatch.hex) }
                .semantics { contentDescription = swatchDesc }
                .testTag("color_swatch_$index"),
            ) {
              Box(
                modifier = Modifier
                  .size(if (isSelected) 30.dp else 24.dp)
                  .clip(CircleShape)
                  .background(swatch.color)
                  .border(
                    width = if (isSelected) 2.5.dp else 1.dp,
                    color = if (isSelected) {
                      MaterialTheme.colorScheme.primary
                    } else {
                      MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                    },
                    shape = CircleShape,
                  )
              )
            }
          }

          // Custom Color Picker Dialog Trigger
          IconButton(
            onClick = onOpenCustomColorPicker,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("custom_color_button"),
          ) {
            Icon(
              imageVector = Icons.Outlined.Palette,
              contentDescription = stringResource(R.string.cd_color_swatch, selectedColorHex),
              tint = parseHexColorSafe(selectedColorHex),
            )
          }

          VerticalDivider(
            modifier = Modifier
              .height(28.dp)
              .padding(horizontal = 2.dp),
            color = MaterialTheme.colorScheme.outline,
          )

          // Stroke Width Slider
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 4.dp),
          ) {
            Box(
              modifier = Modifier
                .size((strokeScale.coerceIn(4f, 18f) + 4f).dp)
                .clip(CircleShape)
                .background(parseHexColorSafe(selectedColorHex))
            )
            Spacer(modifier = Modifier.width(6.dp))
            Slider(
              value = strokeScale,
              onValueChange = onStrokeScaleChange,
              valueRange = 2f..18f,
              modifier = Modifier
                .width(96.dp)
                .testTag("stroke_width_slider"),
            )
          }

          VerticalDivider(
            modifier = Modifier
              .height(28.dp)
              .padding(horizontal = 2.dp),
            color = MaterialTheme.colorScheme.outline,
          )

          // Undo
          IconButton(
            onClick = onUndo,
            enabled = canUndo,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("tool_undo_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Outlined.Undo,
              contentDescription = stringResource(R.string.tool_undo),
              tint = if (canUndo) {
                MaterialTheme.colorScheme.onSurface
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
              },
            )
          }

          // Clear All
          IconButton(
            onClick = onClearAll,
            enabled = canUndo,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("tool_clear_button"),
          ) {
            Icon(
              imageVector = Icons.Outlined.DeleteSweep,
              contentDescription = stringResource(R.string.tool_clear_all),
              tint = if (canUndo) {
                MaterialTheme.colorScheme.tertiary
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
              },
            )
          }
        }
      }
    }

    if (showPhoneOptionsSheet) {
      ModalBottomSheet(
        onDismissRequest = { showPhoneOptionsSheet = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
      ) {
        Column(
          verticalArrangement = Arrangement.spacedBy(16.dp),
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .padding(bottom = 20.dp),
        ) {
          Text(
            text = stringResource(R.string.label_brush_options_sheet),
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
          )

          // Color Swatches + Custom Color Picker
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
          ) {
            StudioInkPalette.forEachIndexed { index, swatch ->
              val isSelected = selectedColorHex.equals(swatch.hex, ignoreCase = true)
              val swatchDesc = stringResource(R.string.cd_color_swatch, swatch.name)
              Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                  .size(48.dp)
                  .clip(CircleShape)
                  .clickable { onSelectColorHex(swatch.hex) }
                  .semantics { contentDescription = swatchDesc }
                  .testTag("color_swatch_$index"),
              ) {
                Box(
                  modifier = Modifier
                    .size(if (isSelected) 32.dp else 26.dp)
                    .clip(CircleShape)
                    .background(swatch.color)
                    .border(
                      width = if (isSelected) 2.5.dp else 1.dp,
                      color = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                      } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                      },
                      shape = CircleShape,
                    )
                )
              }
            }

            IconButton(
              onClick = {
                showPhoneOptionsSheet = false
                onOpenCustomColorPicker()
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("custom_color_button"),
            ) {
              Icon(
                imageVector = Icons.Outlined.Palette,
                contentDescription = stringResource(R.string.cd_color_swatch, selectedColorHex),
                tint = parseHexColorSafe(selectedColorHex),
              )
            }
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

          // Stroke Width Slider
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = stringResource(R.string.label_stroke_width),
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Box(
                modifier = Modifier
                  .size((strokeScale.coerceIn(4f, 18f) + 4f).dp)
                  .clip(CircleShape)
                  .background(parseHexColorSafe(selectedColorHex))
              )
            }
            Slider(
              value = strokeScale,
              onValueChange = onStrokeScaleChange,
              valueRange = 2f..18f,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("stroke_width_slider"),
            )
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))

          // Undo & Clear All Actions
          Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            OutlinedButton(
              onClick = onUndo,
              enabled = canUndo,
              shape = RoundedCornerShape(16.dp),
              modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("tool_undo_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Outlined.Undo,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = stringResource(R.string.tool_undo),
                maxLines = 1,
              )
            }

            OutlinedButton(
              onClick = {
                onClearAll()
                showPhoneOptionsSheet = false
              },
              enabled = canUndo,
              shape = RoundedCornerShape(16.dp),
              modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("tool_clear_button"),
            ) {
              Icon(
                imageVector = Icons.Outlined.DeleteSweep,
                contentDescription = null,
                tint = if (canUndo) {
                  MaterialTheme.colorScheme.tertiary
                } else {
                  MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                },
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = stringResource(R.string.tool_clear_all),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhoneVerticalToolButton(
  selected: Boolean,
  icon: ImageVector,
  label: String,
  selectedContainerColor: Color,
  selectedContentColor: Color,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = if (selected) selectedContainerColor else Color.Transparent,
    border = if (selected) {
      BorderStroke(1.dp, selectedContentColor.copy(alpha = 0.6f))
    } else {
      null
    },
    modifier = modifier
      .height(52.dp)
      .clip(RoundedCornerShape(14.dp))
      .combinedClickable(
        onClick = onClick,
        onLongClick = onLongClick,
      ),
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
      modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
      Icon(
        imageVector = icon,
        contentDescription = label,
        tint = if (selected) selectedContentColor else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(18.dp),
      )
      Spacer(modifier = Modifier.height(2.dp))
      Text(
        text = label,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) selectedContentColor else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
fun CustomColorPickerDialog(
  initialHex: String,
  onDismiss: () -> Unit,
  onConfirmHex: (String) -> Unit,
) {
  val initialColor = remember(initialHex) { parseHexColorSafe(initialHex) }
  var red by remember { mutableFloatStateOf(initialColor.red) }
  var green by remember { mutableFloatStateOf(initialColor.green) }
  var blue by remember { mutableFloatStateOf(initialColor.blue) }

  val previewColor = Color(red = red, green = green, blue = blue, alpha = 1f)
  val computedHex = remember(red, green, blue) {
    val argb = previewColor.toArgb()
    String.format("#%06X", 0xFFFFFF and argb)
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(text = computedHex) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(previewColor)
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
        )
        Text("Kırmızı (R)", style = MaterialTheme.typography.labelMedium)
        Slider(value = red, onValueChange = { red = it })
        Text("Yeşil (G)", style = MaterialTheme.typography.labelMedium)
        Slider(value = green, onValueChange = { green = it })
        Text("Mavi (B)", style = MaterialTheme.typography.labelMedium)
        Slider(value = blue, onValueChange = { blue = it })
      }
    },
    confirmButton = {
      TextButton(
        onClick = {
          onConfirmHex(computedHex)
          onDismiss()
        },
        modifier = Modifier.testTag("confirm_custom_color_button"),
      ) {
        Text("Uygula")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("İptal")
      }
    },
  )
}
