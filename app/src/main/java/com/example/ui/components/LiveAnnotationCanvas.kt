package com.example.ui.components

import android.net.Uri
import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.AnnotationSyncEngine
import com.example.data.BroadcastSessionHub
import com.example.model.AnnotationStroke
import com.example.model.DrawingTool
import com.example.model.NormalizedPoint
import com.example.model.StageBackdropMode
import kotlin.math.abs

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun LiveAnnotationCanvas(
  strokes: List<AnnotationStroke>,
  backdropMode: StageBackdropMode,
  importedImageUri: Uri?,
  onPointerDown: (NormalizedPoint, Boolean) -> Unit,
  onPointerMove: (NormalizedPoint, Boolean) -> Unit,
  onPointerUp: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val currentDown by rememberUpdatedState(onPointerDown)
  val currentMove by rememberUpdatedState(onPointerMove)
  val currentUp by rememberUpdatedState(onPointerUp)

  var stageSize by remember { mutableStateOf(IntSize.Zero) }
  var renderClockMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

  val hasCompletedEphemeral = remember(strokes) {
    strokes.any { it.ephemeral && it.completedAtMillis != null }
  }

  LaunchedEffect(hasCompletedEphemeral) {
    while (hasCompletedEphemeral) {
      withFrameMillis {
        val now = System.currentTimeMillis()
        renderClockMs = now
        BroadcastSessionHub.syncEngine.pruneExpiredEphemeralStrokes(now)
      }
    }
  }

  val backgroundColor = when (backdropMode) {
    StageBackdropMode.STUDIO_GRID -> MaterialTheme.colorScheme.background
    StageBackdropMode.DARK_SLATE -> MaterialTheme.colorScheme.surface
    StageBackdropMode.WHITEBOARD -> MaterialTheme.colorScheme.onBackground
  }
  val gridLineColor = when (backdropMode) {
    StageBackdropMode.STUDIO_GRID -> MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
    StageBackdropMode.DARK_SLATE -> Color.Transparent
    StageBackdropMode.WHITEBOARD -> MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)
  }
  val hintTextColor = when (backdropMode) {
    StageBackdropMode.WHITEBOARD -> MaterialTheme.colorScheme.background.copy(alpha = 0.45f)
    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(backgroundColor)
      .onSizeChanged { stageSize = it }
      .testTag("live_annotation_canvas")
      .pointerInteropFilter { event ->
        val widthPx = stageSize.width.coerceAtLeast(1).toFloat()
        val heightPx = stageSize.height.coerceAtLeast(1).toFloat()
        val forceEraser = isStylusEraserEvent(event)

        when (event.actionMasked) {
          MotionEvent.ACTION_DOWN -> {
            val pressure = computeStylusPressureMultiplier(event, event.pressure)
            val pt = NormalizedPoint(
              x = (event.x / widthPx).coerceIn(0f, 1f),
              y = (event.y / heightPx).coerceIn(0f, 1f),
              pressure = pressure,
            ).clamped()
            currentDown(pt, forceEraser)
            true
          }

          MotionEvent.ACTION_MOVE -> {
            val historySize = event.historySize
            for (i in 0 until historySize) {
              val hPressure = computeStylusPressureMultiplier(event, event.getHistoricalPressure(i))
              val hPt = NormalizedPoint(
                x = (event.getHistoricalX(i) / widthPx).coerceIn(0f, 1f),
                y = (event.getHistoricalY(i) / heightPx).coerceIn(0f, 1f),
                pressure = hPressure,
              ).clamped()
              currentMove(hPt, forceEraser)
            }
            val pressure = computeStylusPressureMultiplier(event, event.pressure)
            val pt = NormalizedPoint(
              x = (event.x / widthPx).coerceIn(0f, 1f),
              y = (event.y / heightPx).coerceIn(0f, 1f),
              pressure = pressure,
            ).clamped()
            currentMove(pt, forceEraser)
            true
          }

          MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
            currentUp()
            true
          }

          else -> false
        }
      },
  ) {
    if (importedImageUri != null) {
      AsyncImage(
        model = importedImageUri,
        contentDescription = stringResource(R.string.cd_imported_slide),
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize(),
      )
    }

    if (strokes.isEmpty() && importedImageUri == null && stageSize.width > 0) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
          .align(Alignment.Center)
          .padding(horizontal = 32.dp),
      ) {
        Icon(
          imageVector = Icons.Outlined.Draw,
          contentDescription = null,
          tint = hintTextColor,
          modifier = Modifier.size(44.dp),
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
          text = stringResource(R.string.label_stage_title),
          style = MaterialTheme.typography.titleMedium,
          color = hintTextColor,
          textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = stringResource(R.string.label_stage_subtitle),
          style = MaterialTheme.typography.bodyMedium,
          color = hintTextColor,
          textAlign = TextAlign.Center,
        )
      }
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
      if (backdropMode != StageBackdropMode.DARK_SLATE && importedImageUri == null) {
        drawPrecisionGrid(gridLineColor)
      }

      val w = size.width
      val h = size.height
      val minDim = minOf(w, h)
      val now = if (hasCompletedEphemeral) renderClockMs else System.currentTimeMillis()

      for (stroke in strokes) {
        val pts = stroke.points
        if (pts.isEmpty()) continue

        val fadeFactor = AnnotationSyncEngine.computeEphemeralOpacity(stroke, now)
        if (fadeFactor <= 0.005f) continue

        val parsedColor = parseHexColorSafe(stroke.colorHex)
        val baseWidthPx = (stroke.normalizedWidth * minDim).coerceAtLeast(2.5f)
        val isHighlighter = stroke.tool == DrawingTool.HIGHLIGHTER
        val baseAlpha = if (isHighlighter) 0.36f else 1.0f
        val renderColor = parsedColor.copy(alpha = (baseAlpha * fadeFactor).coerceIn(0f, 1f))
        val renderWidth = if (isHighlighter) baseWidthPx * 2.4f else baseWidthPx

        if (pts.size == 1) {
          val pScale = if (isHighlighter) 1f else pts[0].pressure
          drawCircle(
            color = renderColor,
            radius = (renderWidth * pScale).coerceAtLeast(2f) / 2f,
            center = Offset(pts[0].x * w, pts[0].y * h),
          )
        } else {
          val hasPressureVariation = !isHighlighter && pts.any { abs(it.pressure - 1.0f) > 0.03f }
          if (hasPressureVariation) {
            drawPressureSensitiveStroke(pts, w, h, renderColor, renderWidth)
          } else {
            val path = Path().apply {
              moveTo(pts[0].x * w, pts[0].y * h)
              for (i in 1 until pts.size - 1) {
                val midX = ((pts[i].x + pts[i + 1].x) * 0.5f) * w
                val midY = ((pts[i].y + pts[i + 1].y) * 0.5f) * h
                quadraticTo(pts[i].x * w, pts[i].y * h, midX, midY)
              }
              val last = pts.last()
              lineTo(last.x * w, last.y * h)
            }
            drawPath(
              path = path,
              color = renderColor,
              style = Stroke(
                width = renderWidth,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
              ),
            )
          }
        }
      }
    }
  }
}

private fun DrawScope.drawPressureSensitiveStroke(
  pts: List<NormalizedPoint>,
  w: Float,
  h: Float,
  color: Color,
  baseWidth: Float,
) {
  var prevX = pts[0].x * w
  var prevY = pts[0].y * h
  var prevP = pts[0].pressure

  for (i in 1 until pts.size) {
    val curX = pts[i].x * w
    val curY = pts[i].y * h
    val curP = pts[i].pressure
    val midX = if (i < pts.size - 1) ((pts[i].x + pts[i + 1].x) * 0.5f) * w else curX
    val midY = if (i < pts.size - 1) ((pts[i].y + pts[i + 1].y) * 0.5f) * h else curY

    val segPressure = ((prevP + curP) * 0.5f).coerceIn(0.22f, 1.8f)
    val segWidth = (baseWidth * segPressure).coerceAtLeast(1.6f)

    val segPath = Path().apply {
      moveTo(prevX, prevY)
      quadraticTo(curX, curY, midX, midY)
    }
    drawPath(
      path = segPath,
      color = color,
      style = Stroke(
        width = segWidth,
        cap = StrokeCap.Round,
        join = StrokeJoin.Round,
      ),
    )
    prevX = midX
    prevY = midY
    prevP = curP
  }
}

/**
 * Detects if the S-Pen side button (BUTTON_STYLUS_PRIMARY / SECONDARY) is held down
 * or if the stylus eraser tip (TOOL_TYPE_ERASER) is touching the screen.
 */
fun isStylusEraserEvent(event: MotionEvent, pointerIndex: Int = 0): Boolean {
  val safeIndex = pointerIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0))
  val toolType = event.getToolType(safeIndex)
  if (toolType == MotionEvent.TOOL_TYPE_ERASER) return true

  val buttonMask = MotionEvent.BUTTON_STYLUS_PRIMARY or
    MotionEvent.BUTTON_STYLUS_SECONDARY or
    MotionEvent.BUTTON_SECONDARY
  return (event.buttonState and buttonMask) != 0
}

/**
 * Maps S-Pen / stylus hardware pressure (0..1+) into a natural stroke width multiplier
 * so light strokes are thin (~0.28x) and firm strokes are bold (~1.68x).
 */
fun computeStylusPressureMultiplier(event: MotionEvent, rawPressure: Float, pointerIndex: Int = 0): Float {
  val safeIndex = pointerIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0))
  val toolType = event.getToolType(safeIndex)
  val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
  if (!isStylus && abs(rawPressure - 1.0f) < 0.02f) {
    return 1.0f
  }
  val p = rawPressure.coerceIn(0.02f, 1.4f)
  return (0.28f + p * 1.22f).coerceIn(0.25f, 1.72f)
}

private fun DrawScope.drawPrecisionGrid(lineColor: Color) {
  val step = 40.dp.toPx()
  if (step <= 4f) return
  var x = step
  while (x < size.width) {
    drawLine(
      color = lineColor,
      start = Offset(x, 0f),
      end = Offset(x, size.height),
      strokeWidth = 1f,
    )
    x += step
  }
  var y = step
  while (y < size.height) {
    drawLine(
      color = lineColor,
      start = Offset(0f, y),
      end = Offset(size.width, y),
      strokeWidth = 1f,
    )
    y += step
  }
}

fun parseHexColorSafe(hex: String): Color {
  return runCatching {
    val clean = hex.trim().removePrefix("#")
    val rgb = clean.toLong(16)
    when (clean.length) {
      6 -> Color(0xFF000000L or rgb)
      8 -> Color(rgb)
      else -> Color(0xFFDC2626)
    }
  }.getOrDefault(Color(0xFFDC2626))
}
