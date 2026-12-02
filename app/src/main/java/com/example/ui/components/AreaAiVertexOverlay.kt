package com.example.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.SquareFoot
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.i18n.tr
import com.example.ui.theme.ExpressiveCookie8Shape
import com.example.ui.theme.ExpressiveMotion
import com.example.ui.theme.GoogleSansRounded
import com.example.ui.viewmodel.AiAreaVertexUiState
import com.example.ui.viewmodel.MeasureViewModel

private const val NUDGE_STEP_METERS = 0.015

@Composable
fun AreaAiVertexOverlay(
    viewModel: MeasureViewModel,
    viewportWidthPx: Int,
    viewportHeightPx: Int,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.aiAreaVertexState.collectAsStateWithLifecycle()
    AreaAiVertexOverlay(
        uiState = uiState,
        onCreateVertices = {
            viewModel.generateAiAreaVertices(
                maskWidth = viewportWidthPx.coerceAtLeast(320),
                maskHeight = viewportHeightPx.coerceAtLeast(240)
            )
        },
        onUndoVertices = { viewModel.undo() },
        onSelectVertex = { viewModel.selectAreaVertexForNudge(it) },
        onNudgeVertex = { du, dv -> viewModel.nudgeSelectedAreaVertex(du, dv) },
        modifier = modifier
    )
}

@Composable
fun AreaAiVertexOverlay(
    uiState: AiAreaVertexUiState,
    onCreateVertices: () -> Unit,
    onUndoVertices: () -> Unit,
    onSelectVertex: (Int) -> Unit,
    onNudgeVertex: (Double, Double) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = ExpressiveMotion.spatialDefault())
            .testTag("area_ai_vertex_overlay")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onCreateVertices,
                    enabled = !uiState.isProcessing,
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("area_ai_create_vertices_btn")
                ) {
                    if (uiState.isProcessing) {
                        ExpressiveContainedLoadingIndicator(
                            containerSize = 24.dp,
                            indicatorSize = 14.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = tr("area_ai_processing"),
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Icon(Icons.Rounded.AutoFixHigh, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = tr("area_ai_btn"),
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (uiState.vertexCount >= 3) {
                    OutlinedButton(
                        onClick = onUndoVertices,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("area_ai_undo_btn")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = tr("area_ai_undo"),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = tr("area_ai_undo"),
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }

            if (uiState.vertexCount >= 3) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.testTag("area_ai_coplanar_badge")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            shape = ExpressiveCookie8Shape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.SquareFoot,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                        Text(
                            text = tr("area_ai_coplanar_badge_fmt", uiState.vertexCount),
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Active vertex selector + 4-way planar nudge pad (all >= 48.dp targets)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val safeIndex = uiState.selectedVertexIndex.coerceAtLeast(0)
                    val activeChar = ('A'.code + (safeIndex % 26)).toChar()
                    OutlinedButton(
                        onClick = {
                            val next = (safeIndex + 1) % uiState.vertexCount
                            onSelectVertex(next)
                        },
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("area_ai_cycle_vertex_btn")
                    ) {
                        Text(
                            text = "${tr("area_ai_nudge_title")} #$activeChar",
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilledTonalIconButton(
                            onClick = { onNudgeVertex(-NUDGE_STEP_METERS, 0.0) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("area_ai_nudge_left")
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, tr("area_ai_nudge_left"))
                        }
                        FilledTonalIconButton(
                            onClick = { onNudgeVertex(0.0, NUDGE_STEP_METERS) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("area_ai_nudge_up")
                        ) {
                            Icon(Icons.Rounded.KeyboardArrowUp, tr("area_ai_nudge_up"))
                        }
                        FilledTonalIconButton(
                            onClick = { onNudgeVertex(0.0, -NUDGE_STEP_METERS) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("area_ai_nudge_down")
                        ) {
                            Icon(Icons.Rounded.KeyboardArrowDown, tr("area_ai_nudge_down"))
                        }
                        FilledTonalIconButton(
                            onClick = { onNudgeVertex(NUDGE_STEP_METERS, 0.0) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("area_ai_nudge_right")
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, tr("area_ai_nudge_right"))
                        }
                    }
                }
            }

            Text(
                text = tr("area_ai_geom_note"),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = GoogleSansRounded,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("area_ai_geom_notice")
            )

            if (!uiState.errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("area_ai_error_banner")
                ) {
                    Text(
                        text = tr("area_ai_error_prefix") + uiState.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = GoogleSansRounded,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}
