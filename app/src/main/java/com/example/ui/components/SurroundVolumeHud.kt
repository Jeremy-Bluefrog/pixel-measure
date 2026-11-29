package com.example.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddAPhoto
import androidx.compose.material.icons.rounded.Anchor
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.logic.ar.SurroundVolumeResult
import com.example.logic.ar.SurroundVolumeState
import com.example.ui.i18n.tr
import com.example.ui.theme.ExpressiveCookie8Shape
import com.example.ui.theme.ExpressiveMotion
import com.example.ui.theme.ExpressiveTypography
import com.example.ui.theme.GoogleSansRounded
import com.example.ui.viewmodel.MeasureViewModel
import kotlin.math.roundToInt

@Composable
fun SurroundVolumeHud(
    viewModel: MeasureViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.surroundVolumeState.collectAsStateWithLifecycle()
    val result by viewModel.surroundVolumeResult.collectAsStateWithLifecycle()
    val isReconstructing by viewModel.isReconstructingSurroundVolume.collectAsStateWithLifecycle()
    val inferenceState by viewModel.inferenceHostState.collectAsStateWithLifecycle()
    val selectedUnit by viewModel.selectedUnit.collectAsStateWithLifecycle()

    SurroundVolumeHud(
        state = state,
        result = result,
        isReconstructing = isReconstructing,
        allowAutoKeyframeCapture = inferenceState.allowAutoKeyframeCapture,
        formatLength = { viewModel.formatLength(it, selectedUnit) },
        formatArea = { viewModel.formatArea(it, selectedUnit) },
        formatVolume = { viewModel.formatVolume(it, selectedUnit) },
        onLockAnchor = { viewModel.lockSurroundVolumeCenterAnchor() },
        onCaptureKeyframe = { viewModel.captureSurroundVolumeKeyframe() },
        onReconstruct = { viewModel.reconstructSurroundVolumeMesh() },
        onReset = { viewModel.resetSurroundVolume() },
        modifier = modifier
    )
}

@Composable
fun SurroundVolumeHud(
    state: SurroundVolumeState,
    result: SurroundVolumeResult?,
    isReconstructing: Boolean,
    allowAutoKeyframeCapture: Boolean,
    formatLength: (Double) -> String,
    formatArea: (Double) -> String,
    formatVolume: (Double) -> String,
    onLockAnchor: () -> Unit,
    onCaptureKeyframe: () -> Unit,
    onReconstruct: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val coveredColor = MaterialTheme.colorScheme.primary
    val missingColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val errorColor = MaterialTheme.colorScheme.error

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = ExpressiveMotion.spatialDefault())
            .testTag("surround_volume_hud")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 8-sector 360 degree ring + keyframe & span telemetry
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(56.dp)
                        .testTag("surround_sector_ring")
                ) {
                    Canvas(modifier = Modifier.size(52.dp)) {
                        val strokePx = 5.dp.toPx()
                        val inset = strokePx / 2f
                        val arcSize = Size(size.width - strokePx, size.height - strokePx)
                        for (sector in 0 until 8) {
                            val isCovered = sector in state.coveredSectors
                            val arcColor = when {
                                state.isTrackingBlocked && !isCovered -> errorColor.copy(alpha = 0.65f)
                                isCovered -> coveredColor
                                else -> missingColor
                            }
                            drawArc(
                                color = arcColor,
                                startAngle = -90f + sector * 45f + 3f,
                                sweepAngle = 39f,
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = arcSize,
                                style = Stroke(width = strokePx, cap = StrokeCap.Round)
                            )
                        }
                    }
                    Text(
                        text = "${state.coveredSectors.size}/8",
                        style = ExpressiveTypography.labelNumeral,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = tr("vol_frames_progress_fmt", state.frameCount, state.maxFrames),
                            style = ExpressiveTypography.labelNumeral,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "·",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = tr("vol_span_progress_fmt", state.angularSpanDeg.roundToInt()),
                            style = ExpressiveTypography.labelNumeral,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.angularSpanDeg >= 150.0) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    if (state.guidanceMessage.isNotBlank()) {
                        Text(
                            text = state.guidanceMessage,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = GoogleSansRounded,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (!allowAutoKeyframeCapture) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.testTag("surround_thermal_hint")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.Thermostat, null, Modifier.size(15.dp))
                        Text(
                            text = tr("vol_thermal_paused_hint"),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            val showGuardrail = state.isTrackingBlocked || (result != null && !result.success)
            if (showGuardrail) {
                val msg = if (state.isTrackingBlocked) {
                    state.guidanceMessage
                } else {
                    result?.message.orEmpty()
                }
                if (msg.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("surround_guardrail_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.WarningAmber, null, Modifier.size(18.dp))
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = GoogleSansRounded,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            // Action Controls (>= 48.dp touch targets)
            if (state.centerAnchor == null) {
                Button(
                    onClick = onLockAnchor,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("surround_lock_anchor_btn")
                ) {
                    Icon(Icons.Rounded.Anchor, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = tr("vol_lock_anchor_btn"),
                        fontFamily = GoogleSansRounded,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onCaptureKeyframe,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("surround_capture_frame_btn")
                    ) {
                        Icon(Icons.Rounded.AddAPhoto, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = tr("vol_capture_frame_btn"),
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        onClick = onReconstruct,
                        enabled = state.readyToReconstruct && !isReconstructing,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("surround_reconstruct_btn")
                    ) {
                        if (isReconstructing) {
                            ExpressiveContainedLoadingIndicator(containerSize = 24.dp, indicatorSize = 14.dp)
                        } else {
                            Icon(Icons.Rounded.ViewInAr, null, Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = tr("vol_reconstruct_btn"),
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedIconButton(
                        onClick = onReset,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("surround_reset_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = tr("vol_reset_btn")
                        )
                    }
                }
            }

            if (result != null && result.success) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("surround_result_card")
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = formatVolume(result.volumeCubicMeters),
                                style = ExpressiveTypography.titleNumeral,
                                fontWeight = FontWeight.ExtraBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.testTag("surround_watertight_badge")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Surface(
                                        shape = ExpressiveCookie8Shape,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.size(11.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = tr(if (result.isWatertight) "vol_watertight_badge" else "vol_approx_badge"),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = GoogleSansRounded,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }

                        val dims = tr(
                            "vol_dims_fmt",
                            formatLength(result.lengthMeters),
                            formatLength(result.widthMeters),
                            formatLength(result.heightMeters)
                        )
                        val surf = tr("vol_surface_area_fmt", formatArea(result.surfaceAreaSqMeters))
                        Text(
                            text = "$dims · $surf",
                            style = ExpressiveTypography.labelNumeral,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.88f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
