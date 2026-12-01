package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Lightweight inline Material vector icons replacing `material-icons-extended`
 * (~25 MB DEX/APK savings and faster cold start on low-end devices).
 */
object LoomIcons {

  private inline fun icon(
    name: String,
    autoMirror: Boolean = false,
    crossinline block: ImageVector.Builder.() -> Unit,
  ): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
    autoMirror = autoMirror,
  ).apply(block).build()

  private fun solidPath(
    builder: ImageVector.Builder,
    fillAlpha: Float = 1f,
    commands: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit,
  ) {
    builder.path(
      fill = SolidColor(Color.Black),
      fillAlpha = fillAlpha,
      stroke = null,
      strokeAlpha = 1f,
      strokeLineWidth = 1f,
      strokeLineCap = StrokeCap.Butt,
      strokeLineJoin = StrokeJoin.Miter,
      strokeLineMiter = 1f,
      pathFillType = PathFillType.NonZero,
      pathBuilder = commands,
    )
  }

  val Toc: ImageVector by lazy {
    icon("Toc", autoMirror = true) {
      solidPath(this) {
        moveTo(3f, 9f); horizontalLineToRelative(14f); verticalLineTo(7f); horizontalLineTo(3f); verticalLineToRelative(2f); close()
        moveTo(3f, 13f); horizontalLineToRelative(14f); verticalLineToRelative(-2f); horizontalLineTo(3f); verticalLineToRelative(2f); close()
        moveTo(3f, 17f); horizontalLineToRelative(14f); verticalLineToRelative(-2f); horizontalLineTo(3f); verticalLineToRelative(2f); close()
        moveTo(19f, 17f); horizontalLineToRelative(2f); verticalLineToRelative(-2f); horizontalLineToRelative(-2f); verticalLineToRelative(2f); close()
        moveTo(19f, 7f); verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineTo(7f); horizontalLineToRelative(-2f); close()
        moveTo(19f, 13f); horizontalLineToRelative(2f); verticalLineToRelative(-2f); horizontalLineToRelative(-2f); verticalLineToRelative(2f); close()
      }
    }
  }

  val Fullscreen: ImageVector by lazy {
    icon("Fullscreen") {
      solidPath(this) {
        moveTo(7f, 14f); horizontalLineTo(5f); verticalLineToRelative(5f); horizontalLineToRelative(5f); verticalLineToRelative(-2f); horizontalLineTo(7f); verticalLineToRelative(-3f); close()
        moveTo(5f, 10f); horizontalLineToRelative(2f); verticalLineTo(7f); horizontalLineToRelative(3f); verticalLineTo(5f); horizontalLineTo(5f); verticalLineToRelative(5f); close()
        moveTo(17f, 17f); horizontalLineToRelative(-3f); verticalLineToRelative(2f); horizontalLineToRelative(5f); verticalLineToRelative(-5f); horizontalLineToRelative(-2f); verticalLineToRelative(3f); close()
        moveTo(14f, 5f); verticalLineToRelative(2f); horizontalLineToRelative(3f); verticalLineToRelative(3f); horizontalLineToRelative(2f); verticalLineTo(5f); horizontalLineToRelative(-5f); close()
      }
    }
  }

  val Tune: ImageVector by lazy {
    icon("Tune") {
      solidPath(this) {
        moveTo(3f, 17f); verticalLineToRelative(2f); horizontalLineToRelative(6f); verticalLineToRelative(-2f); horizontalLineTo(3f); close()
        moveTo(3f, 5f); verticalLineToRelative(2f); horizontalLineToRelative(10f); verticalLineTo(5f); horizontalLineTo(3f); close()
        moveTo(13f, 21f); verticalLineToRelative(-2f); horizontalLineToRelative(8f); verticalLineToRelative(-2f); horizontalLineToRelative(-8f); verticalLineToRelative(-2f); horizontalLineToRelative(-2f); verticalLineToRelative(6f); horizontalLineToRelative(2f); close()
        moveTo(7f, 9f); verticalLineToRelative(2f); horizontalLineTo(3f); verticalLineToRelative(2f); horizontalLineToRelative(4f); verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineTo(9f); horizontalLineTo(7f); close()
        moveTo(21f, 13f); verticalLineToRelative(-2f); horizontalLineTo(11f); verticalLineToRelative(2f); horizontalLineToRelative(10f); close()
        moveTo(15f, 9f); horizontalLineToRelative(2f); verticalLineTo(7f); horizontalLineToRelative(4f); verticalLineTo(5f); horizontalLineToRelative(-4f); verticalLineTo(3f); horizontalLineToRelative(-2f); verticalLineToRelative(6f); close()
      }
    }
  }

  val FolderOpen: ImageVector by lazy {
    icon("FolderOpen") {
      solidPath(this) {
        moveTo(20f, 6f); horizontalLineToRelative(-8f); lineToRelative(-2f, -2f); horizontalLineTo(4f)
        curveTo(2.9f, 4f, 2.01f, 4.9f, 2.01f, 6f)
        lineTo(2f, 18f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(16f)
        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(8f); curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
        moveTo(20f, 18f); horizontalLineTo(4f); verticalLineTo(8f); horizontalLineToRelative(16f); verticalLineToRelative(10f); close()
      }
    }
  }

  val Description: ImageVector by lazy {
    icon("Description") {
      solidPath(this) {
        moveTo(14f, 2f); horizontalLineTo(6f); curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f)
        lineTo(4f, 20f); curveToRelative(0f, 1.1f, 0.89f, 2f, 1.99f, 2f); horizontalLineTo(18f)
        curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(8f); lineToRelative(-6f, -6f); close()
        moveTo(16f, 18f); horizontalLineTo(8f); verticalLineToRelative(-2f); horizontalLineToRelative(8f); verticalLineToRelative(2f); close()
        moveTo(16f, 14f); horizontalLineTo(8f); verticalLineToRelative(-2f); horizontalLineToRelative(8f); verticalLineToRelative(2f); close()
        moveTo(13f, 9f); verticalLineTo(3.5f); lineTo(18.5f, 9f); horizontalLineTo(13f); close()
      }
    }
  }

  val MenuBook: ImageVector by lazy {
    icon("MenuBook", autoMirror = true) {
      solidPath(this) {
        moveTo(21f, 5f); curveToRelative(-1.11f, -0.35f, -2.33f, -0.5f, -3.5f, -0.5f)
        curveToRelative(-1.95f, 0f, -4.05f, 0.4f, -5.5f, 1.5f)
        curveToRelative(-1.45f, -1.1f, -3.55f, -1.5f, -5.5f, -1.5f)
        reflectiveCurveTo(2.45f, 4.9f, 1f, 6f); verticalLineToRelative(14.65f)
        curveToRelative(0f, 0.25f, 0.25f, 0.5f, 0.5f, 0.5f); curveToRelative(0.1f, 0f, 0.15f, -0.05f, 0.25f, -0.05f)
        curveTo(3.1f, 20.45f, 5.05f, 20f, 6.5f, 20f); curveToRelative(1.95f, 0f, 4.05f, 0.4f, 5.5f, 1.5f)
        curveToRelative(1.35f, -0.85f, 3.8f, -1.5f, 5.5f, -1.5f)
        curveToRelative(1.65f, 0f, 3.35f, 0.3f, 4.75f, 1.05f)
        curveToRelative(0.1f, 0.05f, 0.15f, 0.05f, 0.25f, 0.05f); curveToRelative(0.25f, 0f, 0.5f, -0.25f, 0.5f, -0.5f)
        verticalLineTo(6f); curveToRelative(-0.6f, -0.45f, -1.25f, -0.75f, -2f, -1f); close()
        moveTo(21f, 18.5f); curveToRelative(-1.1f, -0.35f, -2.3f, -0.5f, -3.5f, -0.5f)
        curveToRelative(-1.7f, 0f, -4.15f, 0.65f, -5.5f, 1.5f); verticalLineTo(8f)
        curveToRelative(1.35f, -0.85f, 3.8f, -1.5f, 5.5f, -1.5f)
        curveToRelative(1.2f, 0f, 2.4f, 0.15f, 3.5f, 0.5f); verticalLineToRelative(11.5f); close()
      }
    }
  }

  val SwapHoriz: ImageVector by lazy {
    icon("SwapHoriz") {
      solidPath(this) {
        moveTo(6.99f, 11f); lineTo(3f, 15f); lineToRelative(3.99f, 4f); verticalLineToRelative(-3f); horizontalLineTo(14f); verticalLineToRelative(-2f); horizontalLineTo(6.99f); verticalLineToRelative(-3f); close()
        moveTo(21f, 9f); lineToRelative(-3.99f, -4f); verticalLineToRelative(3f); horizontalLineTo(10f); verticalLineToRelative(2f); horizontalLineToRelative(7.01f); verticalLineToRelative(3f); lineTo(21f, 9f); close()
      }
    }
  }

  val SwapVert: ImageVector by lazy {
    icon("SwapVert") {
      solidPath(this) {
        moveTo(16f, 17.01f); verticalLineTo(10f); horizontalLineToRelative(-2f); verticalLineToRelative(7.01f); horizontalLineToRelative(-3f); lineTo(15f, 21f); lineToRelative(4f, -3.99f); horizontalLineToRelative(-3f); close()
        moveTo(9f, 3f); lineTo(5f, 6.99f); horizontalLineToRelative(3f); verticalLineTo(14f); horizontalLineToRelative(2f); verticalLineTo(6.99f); horizontalLineToRelative(3f); lineTo(9f, 3f); close()
      }
    }
  }

  val ViewColumn: ImageVector by lazy {
    icon("ViewColumn") {
      solidPath(this) {
        moveTo(14.67f, 5f); verticalLineToRelative(14f); horizontalLineTo(9.33f); verticalLineTo(5f); horizontalLineToRelative(5.34f); close()
        moveTo(15.67f, 19f); horizontalLineTo(21f); verticalLineTo(5f); horizontalLineToRelative(-5.33f); verticalLineToRelative(14f); close()
        moveTo(8.33f, 19f); verticalLineTo(5f); horizontalLineTo(3f); verticalLineToRelative(14f); horizontalLineToRelative(5.33f); close()
      }
    }
  }

  val Crop: ImageVector by lazy {
    icon("Crop") {
      solidPath(this) {
        moveTo(17f, 15f); horizontalLineToRelative(2f); verticalLineTo(7f); curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); horizontalLineTo(9f); verticalLineToRelative(2f); horizontalLineToRelative(8f); verticalLineToRelative(8f); close()
        moveTo(7f, 17f); verticalLineTo(1f); horizontalLineTo(5f); verticalLineToRelative(4f); horizontalLineTo(1f); verticalLineToRelative(2f); horizontalLineToRelative(4f); verticalLineToRelative(10f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(10f); verticalLineToRelative(4f); horizontalLineToRelative(2f); verticalLineToRelative(-4f); horizontalLineToRelative(4f); verticalLineToRelative(-2f); horizontalLineTo(7f); close()
      }
    }
  }

  val ZoomIn: ImageVector by lazy {
    icon("ZoomIn") {
      solidPath(this) {
        moveTo(15.5f, 14f); horizontalLineToRelative(-0.79f); lineToRelative(-0.28f, -0.27f)
        curveTo(15.41f, 12.59f, 16f, 11.11f, 16f, 9.5f)
        curveTo(16f, 5.91f, 13.09f, 3f, 9.5f, 3f); reflectiveCurveTo(3f, 5.91f, 3f, 9.5f); reflectiveCurveTo(5.91f, 16f, 9.5f, 16f)
        curveToRelative(1.61f, 0f, 3.09f, -0.59f, 4.23f, -1.57f); lineToRelative(0.27f, 0.28f); verticalLineToRelative(0.79f)
        lineToRelative(5f, 4.99f); lineTo(20.49f, 19f); lineToRelative(-4.99f, -5f); close()
        moveTo(9.5f, 14f); curveTo(7.01f, 14f, 5f, 11.99f, 5f, 9.5f); reflectiveCurveTo(7.01f, 5f, 9.5f, 5f); reflectiveCurveTo(14f, 7.01f, 14f, 9.5f); reflectiveCurveTo(11.99f, 14f, 9.5f, 14f); close()
        moveTo(12f, 10f); horizontalLineToRelative(-2f); verticalLineToRelative(2f); horizontalLineTo(9f); verticalLineToRelative(-2f); horizontalLineTo(7f); verticalLineTo(9f); horizontalLineToRelative(2f); verticalLineTo(7f); horizontalLineToRelative(1f); verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineToRelative(1f); close()
      }
    }
  }

  val ZoomOut: ImageVector by lazy {
    icon("ZoomOut") {
      solidPath(this) {
        moveTo(15.5f, 14f); horizontalLineToRelative(-0.79f); lineToRelative(-0.28f, -0.27f)
        curveTo(15.41f, 12.59f, 16f, 11.11f, 16f, 9.5f)
        curveTo(16f, 5.91f, 13.09f, 3f, 9.5f, 3f); reflectiveCurveTo(3f, 5.91f, 3f, 9.5f); reflectiveCurveTo(5.91f, 16f, 9.5f, 16f)
        curveToRelative(1.61f, 0f, 3.09f, -0.59f, 4.23f, -1.57f); lineToRelative(0.27f, 0.28f); verticalLineToRelative(0.79f)
        lineToRelative(5f, 4.99f); lineTo(20.49f, 19f); lineToRelative(-4.99f, -5f); close()
        moveTo(9.5f, 14f); curveTo(7.01f, 14f, 5f, 11.99f, 5f, 9.5f); reflectiveCurveTo(7.01f, 5f, 9.5f, 5f); reflectiveCurveTo(14f, 7.01f, 14f, 9.5f); reflectiveCurveTo(11.99f, 14f, 9.5f, 14f); close()
        moveTo(7f, 9f); horizontalLineToRelative(5f); verticalLineToRelative(1f); horizontalLineTo(7f); close()
      }
    }
  }

  val Remove: ImageVector by lazy {
    icon("Remove") {
      solidPath(this) {
        moveTo(19f, 13f); horizontalLineTo(5f); verticalLineToRelative(-2f); horizontalLineToRelative(14f); verticalLineToRelative(2f); close()
      }
    }
  }

  val LightMode: ImageVector by lazy {
    icon("LightMode") {
      solidPath(this) {
        moveTo(12f, 7f); curveToRelative(-2.76f, 0f, -5f, 2.24f, -5f, 5f); reflectiveCurveToRelative(2.24f, 5f, 5f, 5f); reflectiveCurveToRelative(5f, -2.24f, 5f, -5f); reflectiveCurveToRelative(-2.24f, -5f, -5f, -5f); close()
        moveTo(2f, 13f); horizontalLineToRelative(2f); curveToRelative(0.55f, 0f, 1f, -0.45f, 1f, -1f); reflectiveCurveToRelative(-0.45f, -1f, -1f, -1f); horizontalLineTo(2f); curveToRelative(-0.55f, 0f, -1f, 0.45f, -1f, 1f); reflectiveCurveToRelative(0.45f, 1f, 1f, 1f); close()
        moveTo(20f, 13f); horizontalLineToRelative(2f); curveToRelative(0.55f, 0f, 1f, -0.45f, 1f, -1f); reflectiveCurveToRelative(-0.45f, -1f, -1f, -1f); horizontalLineToRelative(-2f); curveToRelative(-0.55f, 0f, -1f, 0.45f, -1f, 1f); reflectiveCurveToRelative(0.45f, 1f, 1f, 1f); close()
        moveTo(11f, 2f); verticalLineToRelative(2f); curveToRelative(0f, 0.55f, 0.45f, 1f, 1f, 1f); reflectiveCurveToRelative(1f, -0.45f, 1f, -1f); verticalLineTo(2f); curveToRelative(0f, -0.55f, -0.45f, -1f, -1f, -1f); reflectiveCurveToRelative(-1f, 0.45f, -1f, 1f); close()
        moveTo(11f, 20f); verticalLineToRelative(2f); curveToRelative(0f, 0.55f, 0.45f, 1f, 1f, 1f); reflectiveCurveToRelative(1f, -0.45f, 1f, -1f); verticalLineToRelative(-2f); curveToRelative(0f, -0.55f, -0.45f, -1f, -1f, -1f); reflectiveCurveToRelative(-1f, 0.45f, -1f, 1f); close()
        moveTo(5.99f, 4.58f); curveToRelative(-0.39f, -0.39f, -1.03f, -0.39f, -1.41f, 0f); curveToRelative(-0.39f, 0.39f, -0.39f, 1.03f, 0f, 1.41f); lineToRelative(1.06f, 1.06f); curveToRelative(0.39f, 0.39f, 1.03f, 0.39f, 1.41f, 0f); curveToRelative(0.39f, -0.39f, 0.39f, -1.03f, 0f, -1.41f); lineTo(5.99f, 4.58f); close()
        moveTo(18.36f, 16.95f); curveToRelative(-0.39f, -0.39f, -1.03f, -0.39f, -1.41f, 0f); curveToRelative(-0.39f, 0.39f, -0.39f, 1.03f, 0f, 1.41f); lineToRelative(1.06f, 1.06f); curveToRelative(0.39f, 0.39f, 1.03f, 0.39f, 1.41f, 0f); curveToRelative(0.39f, -0.39f, 0.39f, -1.03f, 0f, -1.41f); lineTo(18.36f, 16.95f); close()
        moveTo(19.42f, 5.99f); curveToRelative(0.39f, -0.39f, 0.39f, -1.03f, 0f, -1.41f); curveToRelative(-0.39f, -0.39f, -1.03f, -0.39f, -1.41f, 0f); lineToRelative(-1.06f, 1.06f); curveToRelative(-0.39f, 0.39f, -0.39f, 1.03f, 0f, 1.41f); curveToRelative(0.39f, 0.39f, 1.03f, 0.39f, 1.41f, 0f); lineTo(19.42f, 5.99f); close()
        moveTo(7.05f, 18.36f); curveToRelative(0.39f, -0.39f, 0.39f, -1.03f, 0f, -1.41f); curveToRelative(-0.39f, -0.39f, -1.03f, -0.39f, -1.41f, 0f); lineToRelative(-1.06f, 1.06f); curveToRelative(-0.39f, 0.39f, -0.39f, 1.03f, 0f, 1.41f); curveToRelative(0.39f, 0.39f, 1.03f, 0.39f, 1.41f, 0f); lineTo(7.05f, 18.36f); close()
      }
    }
  }

  val DarkMode: ImageVector by lazy {
    icon("DarkMode") {
      solidPath(this) {
        moveTo(12f, 3f); curveToRelative(-4.97f, 0f, -9f, 4.03f, -9f, 9f); reflectiveCurveToRelative(4.03f, 9f, 9f, 9f); reflectiveCurveToRelative(9f, -4.03f, 9f, -9f); curveToRelative(0f, -0.46f, -0.04f, -0.92f, -0.1f, -1.36f)
        curveToRelative(-0.98f, 1.37f, -2.58f, 2.26f, -4.4f, 2.26f); curveToRelative(-2.98f, 0f, -5.4f, -2.42f, -5.4f, -5.4f); curveToRelative(0f, -1.81f, 0.89f, -3.42f, 2.26f, -4.4f)
        curveTo(12.92f, 3.04f, 12.46f, 3f, 12f, 3f); close()
      }
    }
  }

  val WarningAmber: ImageVector by lazy {
    icon("WarningAmber") {
      solidPath(this) {
        moveTo(12f, 5.99f); lineTo(19.53f, 19f); horizontalLineTo(4.47f); lineTo(12f, 5.99f); close()
        moveTo(12f, 2f); lineTo(1f, 21f); horizontalLineToRelative(22f); lineTo(12f, 2f); close()
        moveTo(13f, 16f); horizontalLineToRelative(-2f); verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineToRelative(-2f); close()
        moveTo(13f, 10f); horizontalLineToRelative(-2f); verticalLineToRelative(4f); horizontalLineToRelative(2f); verticalLineToRelative(-4f); close()
      }
    }
  }

  val ImageSearch: ImageVector by lazy {
    icon("ImageSearch") {
      solidPath(this) {
        moveTo(18f, 13f); verticalLineToRelative(7f); horizontalLineTo(4f); verticalLineTo(6f); horizontalLineToRelative(5.02f)
        curveToRelative(0.05f, -0.71f, 0.22f, -1.38f, 0.48f, -2f); horizontalLineTo(4f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(14f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(14f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineToRelative(-5f); horizontalLineToRelative(-2f); close()
        moveTo(16.5f, 18f); horizontalLineToRelative(-11f); lineToRelative(2.75f, -3.53f); lineToRelative(1.96f, 2.36f); lineToRelative(2.75f, -3.54f); lineTo(16.5f, 18f); close()
        moveTo(19.3f, 8.89f); curveToRelative(0.44f, -0.7f, 0.7f, -1.51f, 0.7f, -2.39f); curveTo(20f, 4.01f, 17.99f, 2f, 15.5f, 2f); reflectiveCurveTo(11f, 4.01f, 11f, 6.5f); reflectiveCurveToRelative(2.01f, 4.5f, 4.49f, 4.5f); curveToRelative(0.88f, 0f, 1.7f, -0.26f, 2.39f, -0.7f); lineTo(21f, 13.42f); lineTo(22.42f, 12f); lineTo(19.3f, 8.89f); close()
        moveTo(15.5f, 9f); curveTo(14.12f, 9f, 13f, 7.88f, 13f, 6.5f); reflectiveCurveTo(14.12f, 4f, 15.5f, 4f); reflectiveCurveTo(18f, 5.12f, 18f, 6.5f); reflectiveCurveTo(16.88f, 9f, 15.5f, 9f); close()
      }
    }
  }

  val Search: ImageVector by lazy {
    icon("Search") {
      solidPath(this) {
        moveTo(15.5f, 14f); horizontalLineToRelative(-0.79f); lineToRelative(-0.28f, -0.27f)
        curveTo(15.41f, 12.59f, 16f, 11.11f, 16f, 9.5f)
        curveTo(16f, 5.91f, 13.09f, 3f, 9.5f, 3f); reflectiveCurveTo(3f, 5.91f, 3f, 9.5f); reflectiveCurveTo(5.91f, 16f, 9.5f, 16f)
        curveToRelative(1.61f, 0f, 3.09f, -0.59f, 4.23f, -1.57f); lineToRelative(0.27f, 0.28f); verticalLineToRelative(0.79f)
        lineToRelative(5f, 4.99f); lineTo(20.49f, 19f); lineToRelative(-4.99f, -5f); close()
        moveTo(9.5f, 14f); curveTo(7.01f, 14f, 5f, 11.99f, 5f, 9.5f); reflectiveCurveTo(7.01f, 5f, 9.5f, 5f); reflectiveCurveTo(14f, 7.01f, 14f, 9.5f); reflectiveCurveTo(11.99f, 14f, 9.5f, 14f); close()
      }
    }
  }

  val KeyboardArrowUp: ImageVector by lazy {
    icon("KeyboardArrowUp") {
      solidPath(this) {
        moveTo(7.41f, 15.41f); lineTo(12f, 10.83f); lineToRelative(4.59f, 4.58f); lineTo(18f, 14f); lineToRelative(-6f, -6f); lineToRelative(-6f, 6f); close()
      }
    }
  }

  val KeyboardArrowDown: ImageVector by lazy {
    icon("KeyboardArrowDown") {
      solidPath(this) {
        moveTo(7.41f, 8.59f); lineTo(12f, 13.17f); lineToRelative(4.59f, -4.58f); lineTo(18f, 10f); lineToRelative(-6f, 6f); lineToRelative(-6f, -6f); close()
      }
    }
  }

  val Refresh: ImageVector by lazy {
    icon("Refresh") {
      solidPath(this) {
        moveTo(17.65f, 6.35f); curveTo(16.2f, 4.9f, 14.21f, 4f, 12f, 4f); curveToRelative(-4.42f, 0f, -7.99f, 3.58f, -7.99f, 8f)
        reflectiveCurveToRelative(3.57f, 8f, 7.99f, 8f); curveToRelative(3.73f, 0f, 6.84f, -2.55f, 7.73f, -6f); horizontalLineToRelative(-2.08f)
        curveToRelative(-0.82f, 2.33f, -3.04f, 4f, -5.65f, 4f); curveToRelative(-3.31f, 0f, -6f, -2.69f, -6f, -6f)
        reflectiveCurveToRelative(2.69f, -6f, 6f, -6f); curveToRelative(1.66f, 0f, 3.14f, 0.69f, 4.22f, 1.78f); lineTo(13f, 11f)
        horizontalLineToRelative(7f); verticalLineTo(4f); lineToRelative(-2.35f, 2.35f); close()
      }
    }
  }

  val OpenInNew: ImageVector by lazy {
    icon("OpenInNew", autoMirror = true) {
      solidPath(this) {
        moveTo(19f, 19f); horizontalLineTo(5f); verticalLineTo(5f); horizontalLineToRelative(7f); verticalLineTo(3f); horizontalLineTo(5f); curveToRelative(-1.11f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(14f); curveToRelative(0f, 1.1f, 0.89f, 2f, 2f, 2f); horizontalLineToRelative(14f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineToRelative(-7f); horizontalLineToRelative(-2f); verticalLineToRelative(7f); close()
        moveTo(14f, 3f); verticalLineToRelative(2f); horizontalLineToRelative(3.59f); lineToRelative(-9.83f, 9.83f); lineToRelative(1.41f, 1.41f); lineTo(19f, 6.41f); verticalLineTo(10f); horizontalLineToRelative(2f); verticalLineTo(3f); horizontalLineToRelative(-7f); close()
      }
    }
  }

  val TableChart: ImageVector by lazy {
    icon("TableChart") {
      solidPath(this) {
        moveTo(10f, 10.02f); horizontalLineToRelative(5f); verticalLineTo(21f); horizontalLineToRelative(-5f); close()
        moveTo(17f, 21f); horizontalLineToRelative(3f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineToRelative(-9f); horizontalLineToRelative(-5f); verticalLineToRelative(11f); close()
        moveTo(20f, 3f); horizontalLineTo(5f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(3f); horizontalLineToRelative(19f); verticalLineTo(5f); curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
        moveTo(3f, 19f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(3f); verticalLineTo(10f); horizontalLineTo(3f); verticalLineToRelative(9f); close()
      }
    }
  }

  val ViewAgenda: ImageVector by lazy {
    icon("ViewAgenda") {
      solidPath(this) {
        moveTo(19f, 13f); horizontalLineTo(5f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(4f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(14f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineToRelative(-4f); curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
        moveTo(19f, 3f); horizontalLineTo(5f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(4f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(14f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(5f); curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
      }
    }
  }

  val DeleteOutline: ImageVector by lazy {
    icon("DeleteOutline") {
      solidPath(this) {
        moveTo(6f, 19f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(8f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(7f); horizontalLineTo(6f); verticalLineToRelative(12f); close()
        moveTo(8f, 9f); horizontalLineToRelative(8f); verticalLineToRelative(10f); horizontalLineTo(8f); verticalLineTo(9f); close()
        moveTo(15.5f, 4f); lineToRelative(-1f, -1f); horizontalLineToRelative(-5f); lineToRelative(-1f, 1f); horizontalLineTo(5f); verticalLineToRelative(2f); horizontalLineToRelative(14f); verticalLineTo(4f); close()
      }
    }
  }
}
