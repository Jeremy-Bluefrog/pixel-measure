package com.example.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.logic.TranslationManager
import com.example.logic.ai.AiEngineMode
import com.example.logic.ai.AiModelRepositoryState
import com.example.logic.ai.AiModelTier
import com.example.logic.ai.InferenceHostState
import com.example.logic.ai.ModelCatalogItemState
import com.example.logic.ai.ModelDownloadState
import com.example.ui.i18n.LocalAppLanguage
import com.example.ui.i18n.tr
import com.example.ui.theme.ExpressiveCookie8Shape
import com.example.ui.theme.ExpressiveMotion
import com.example.ui.theme.ExpressiveTypography
import com.example.ui.theme.GoogleSansRounded
import com.example.ui.theme.getGroupedPosition
import com.example.ui.theme.groupedItemShape
import com.example.ui.viewmodel.MeasureViewModel
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiModelManagerSheet(
    viewModel: MeasureViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = modifier.testTag("ai_model_manager_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = ExpressiveCookie8Shape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Memory,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Column {
                        Text(
                            text = tr("ai_engine_title"),
                            style = MaterialTheme.typography.titleMedium,
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = tr("ai_engine_desc"),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = GoogleSansRounded,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("ai_model_sheet_close_btn")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = tr("cancel")
                    )
                }
            }

            AiModelManagerContent(viewModel = viewModel)
        }
    }
}

@Composable
fun AiModelManagerContent(
    viewModel: MeasureViewModel,
    modifier: Modifier = Modifier
) {
    val repoState by viewModel.aiModelState.collectAsStateWithLifecycle()
    val inferenceState by viewModel.inferenceHostState.collectAsStateWithLifecycle()
    val installedTotalBytes = remember(repoState.models) {
        viewModel.getInstalledModelsTotalBytes()
    }

    AiModelManagerContent(
        repoState = repoState,
        inferenceState = inferenceState,
        installedTotalBytes = installedTotalBytes,
        onSelectEngineMode = { viewModel.selectAiEngineMode(it) },
        onRefreshManifest = { viewModel.refreshAiModelManifest() },
        onUpdateManifestUrl = { viewModel.updateAiManifestUrl(it) },
        onDownloadModel = { viewModel.downloadAiModel(it) },
        onCancelDownload = { viewModel.cancelAiModelDownload(it) },
        onDeleteModel = { viewModel.deleteAiModel(it) },
        modifier = modifier
    )
}

@Composable
fun AiModelManagerContent(
    repoState: AiModelRepositoryState,
    inferenceState: InferenceHostState,
    installedTotalBytes: Long,
    onSelectEngineMode: (AiEngineMode) -> Unit,
    onRefreshManifest: () -> Unit,
    onUpdateManifestUrl: (String) -> Unit,
    onDownloadModel: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onDeleteModel: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentLang = LocalAppLanguage.current
    var urlDraft by remember(repoState.manifestUrl) { mutableStateOf(repoState.manifestUrl) }

    val tierOptions = remember(currentLang) {
        listOf(
            ExpressiveButtonOption(
                value = AiEngineMode.LIGHT_FAST,
                label = TranslationManager.getString("ai_tier_light", currentLang),
                icon = Icons.Rounded.Bolt,
                testTag = "ai_tier_light_btn"
            ),
            ExpressiveButtonOption(
                value = AiEngineMode.PRECISION_HEAVY,
                label = TranslationManager.getString("ai_tier_precision", currentLang),
                icon = Icons.Rounded.AutoAwesome,
                testTag = "ai_tier_precision_btn"
            ),
            ExpressiveButtonOption(
                value = AiEngineMode.GEOMETRIC_FALLBACK,
                label = TranslationManager.getString("ai_tier_geometric", currentLang),
                icon = Icons.Rounded.Straighten,
                testTag = "ai_tier_geometric_btn"
            )
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = ExpressiveMotion.spatialDefault()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = tr("ai_engine_tier_label"),
            style = MaterialTheme.typography.labelLarge,
            fontFamily = GoogleSansRounded,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )

        ExpressiveConnectedButtonGroup(
            options = tierOptions,
            selectedValue = repoState.activeEngineMode,
            onValueSelected = onSelectEngineMode,
            itemHeight = 48.dp,
            modifier = Modifier.fillMaxWidth()
        )

        // ADPF Thermal & Delegate status banner
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ai_thermal_status_card")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Thermostat,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    val providerName = inferenceState.activeProvider?.name ?: "XNNPACK"
                    Text(
                        text = tr(
                            "ai_thermal_banner_fmt",
                            inferenceState.thermalTier.name,
                            providerName,
                            inferenceState.xnnpackThreads
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = GoogleSansRounded,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = tr("ai_installed_storage_fmt", formatByteCount(installedTotalBytes)),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = GoogleSansRounded,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Geometric fallback warning banner when verification/load/thermal guard triggers
        if (!repoState.fallbackBannerMessage.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_fallback_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = tr("ai_fallback_banner_prefix") + repoState.fallbackBannerMessage,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = GoogleSansRounded,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Remote manifest URL & Refresh controls
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = urlDraft,
                    onValueChange = { urlDraft = it },
                    label = {
                        Text(
                            text = tr("ai_manifest_url_label"),
                            fontFamily = GoogleSansRounded,
                            fontSize = 12.sp
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_manifest_url_field")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onUpdateManifestUrl(urlDraft.trim()) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("ai_manifest_save_url_btn")
                    ) {
                        Text(
                            text = tr("ai_manifest_save_url"),
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }

                    Button(
                        onClick = onRefreshManifest,
                        enabled = !repoState.isRefreshingManifest,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("ai_manifest_refresh_btn")
                    ) {
                        if (repoState.isRefreshingManifest) {
                            ExpressiveContainedLoadingIndicator(
                                containerSize = 24.dp,
                                indicatorSize = 14.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = tr("ai_manifest_refresh"),
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }

                if (!repoState.lastManifestError.isNullOrBlank()) {
                    Text(
                        text = repoState.lastManifestError,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = GoogleSansRounded,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("ai_manifest_error_text")
                    )
                }
            }
        }

        // Grouped Model Catalog Cards
        val items = remember(repoState.models) {
            repoState.models.values.sortedWith(
                compareBy<ModelCatalogItemState> {
                    val tier = it.remoteEntry?.tier ?: it.installedRecord?.tier ?: AiModelTier.PRECISION_HEAVY
                    if (tier == AiModelTier.LIGHT_FAST) 0 else 1
                }.thenBy { it.modelId }
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items.forEachIndexed { idx, item ->
                val shape = groupedItemShape(
                    position = getGroupedPosition(idx, items.size),
                    outerCorner = 22.dp,
                    innerCorner = 6.dp
                )
                AiModelCatalogCard(
                    item = item,
                    shape = shape,
                    onDownload = { onDownloadModel(item.modelId) },
                    onCancel = { onCancelDownload(item.modelId) },
                    onDelete = { onDeleteModel(item.modelId) }
                )
            }
        }
    }
}

@Composable
private fun AiModelCatalogCard(
    item: ModelCatalogItemState,
    shape: RoundedCornerShape,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val tier = item.remoteEntry?.tier ?: item.installedRecord?.tier ?: AiModelTier.LIGHT_FAST
    val displayName = item.remoteEntry?.displayName ?: item.modelId
    val sizeBytes = item.remoteEntry?.sizeBytes ?: item.installedRecord?.sizeBytes ?: 0L
    val quant = item.remoteEntry?.quantization
    val opset = item.remoteEntry?.opset
    val tierLabel = if (tier == AiModelTier.LIGHT_FAST) tr("ai_tier_light") else tr("ai_tier_precision")

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (item.hasUpdate) {
                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ai_model_card_${item.modelId}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontFamily = GoogleSansRounded,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val metaText = buildString {
                        append(tierLabel)
                        if (!quant.isNullOrBlank()) append(" · ").append(quant)
                        if (opset != null) append(" · Opset ").append(opset)
                        if (sizeBytes > 0L) append(" · ").append(formatByteCount(sizeBytes))
                    }
                    Text(
                        text = metaText,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = GoogleSansRounded,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (item.hasUpdate) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.testTag("ai_model_update_badge_${item.modelId}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(MaterialTheme.colorScheme.tertiary, ExpressiveCookie8Shape)
                            )
                            Text(
                                text = tr("ai_update_badge"),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = GoogleSansRounded,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            when (val dl = item.downloadState) {
                ModelDownloadState.NotDownloaded -> {
                    Text(
                        text = tr("ai_status_not_downloaded"),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = GoogleSansRounded,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onDownload,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("ai_model_action_${item.modelId}")
                    ) {
                        Icon(Icons.Rounded.CloudDownload, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("ai_btn_download"), fontFamily = GoogleSansRounded, fontWeight = FontWeight.Bold)
                    }
                }

                is ModelDownloadState.Downloading -> {
                    val pct = (dl.progressFraction.coerceIn(0f, 1f) * 100f).roundToInt()
                    Text(
                        text = tr("ai_status_downloading_fmt", pct, dl.attempt),
                        style = ExpressiveTypography.labelNumeral,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    LinearProgressIndicator(
                        progress = { dl.progressFraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = onCancel,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("ai_model_cancel_${item.modelId}")
                    ) {
                        Icon(Icons.Rounded.Close, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("ai_btn_cancel"), fontFamily = GoogleSansRounded, fontWeight = FontWeight.SemiBold)
                    }
                }

                ModelDownloadState.Verifying -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ExpressiveContainedLoadingIndicator(containerSize = 28.dp, indicatorSize = 16.dp)
                        Text(
                            text = tr("ai_status_verifying"),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = GoogleSansRounded,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                is ModelDownloadState.Ready -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Verified,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = tr("ai_status_ready_fmt", dl.installedVersion, formatByteCount(dl.sizeBytes)),
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = GoogleSansRounded,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (item.hasUpdate || dl.hasUpdate) {
                            Button(
                                onClick = onDownload,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.tertiary,
                                    contentColor = MaterialTheme.colorScheme.onTertiary
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("ai_model_action_${item.modelId}")
                            ) {
                                Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(tr("ai_btn_update"), fontFamily = GoogleSansRounded, fontWeight = FontWeight.Bold)
                            }
                        }
                        OutlinedButton(
                            onClick = onDelete,
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .then(if (!(item.hasUpdate || dl.hasUpdate)) Modifier.fillMaxWidth() else Modifier)
                                .testTag("ai_model_delete_${item.modelId}")
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("ai_btn_delete"), fontFamily = GoogleSansRounded, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                is ModelDownloadState.Error -> {
                    Text(
                        text = dl.message,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = GoogleSansRounded,
                        color = MaterialTheme.colorScheme.error
                    )
                    if (dl.canRetry) {
                        Button(
                            onClick = onDownload,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("ai_model_action_${item.modelId}")
                        ) {
                            Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("ai_btn_retry"), fontFamily = GoogleSansRounded, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

private fun formatByteCount(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val kb = bytes / 1024.0
    return if (kb < 1024.0) {
        String.format(Locale.US, "%.0f KB", kb)
    } else {
        String.format(Locale.US, "%.1f MB", kb / 1024.0)
    }
}
