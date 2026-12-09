package com.example.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.widget.FrameLayout
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import com.example.ui.theme.AppIcons
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.data.model.MeasureRecord
import com.example.logic.ShareUtility
import com.example.logic.TranslationManager
import com.example.ui.adaptive.AdaptiveWindowState
import com.example.ui.adaptive.rememberLocalHingeTracker
import com.example.ui.components.EnableWindowBlur
import com.example.ui.i18n.LocalAppLanguage
import com.example.ui.i18n.tr
import com.example.ui.theme.ExpressiveCookie9Shape
import com.example.ui.theme.ExpressiveMotion
import com.example.ui.theme.ExpressiveTypography
import com.example.ui.theme.GoogleSansRounded
import com.example.ui.theme.getGroupedPosition
import com.example.ui.theme.groupedItemShape
import com.example.ui.theme.rememberExpressiveConnectedShape
import com.example.ui.viewmodel.MeasureViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs

private object VideoThumbnailCache {
    private const val MAX_CACHE_BYTES = 8 * 1024 * 1024 // 8 MB cap
    val cache = object : android.util.LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }
}

@Composable
private fun rememberVideoThumbnail(videoPath: String?): Bitmap? {
    val context = LocalContext.current
    var thumbBitmap by remember(videoPath) {
        mutableStateOf(videoPath?.let { VideoThumbnailCache.cache.get(it) })
    }
    LaunchedEffect(videoPath) {
        if (videoPath.isNullOrBlank()) {
            thumbBitmap = null
            return@LaunchedEffect
        }
        VideoThumbnailCache.cache.get(videoPath)?.let { cached ->
            thumbBitmap = cached
            return@LaunchedEffect
        }
        val bmp = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                if (videoPath.startsWith("content://") || videoPath.startsWith("file://")) {
                    retriever.setDataSource(context, Uri.parse(videoPath))
                } else {
                    val f = File(videoPath)
                    if (!f.exists()) return@withContext null
                    retriever.setDataSource(f.absolutePath)
                }
                val raw = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        200_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        160,
                        160
                    ) ?: retriever.frameAtTime
                } else {
                    retriever.getFrameAtTime(200_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.frameAtTime
                }
                if (raw != null && (raw.width > 160 || raw.height > 160)) {
                    val scale = 160f / maxOf(raw.width, raw.height)
                    val sw = (raw.width * scale).toInt().coerceAtLeast(1)
                    val sh = (raw.height * scale).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(raw, sw, sh, true).also { scaled ->
                        if (scaled !== raw) raw.recycle()
                    }
                } else {
                    raw
                }
            } catch (_: Throwable) {
                null
            } finally {
                try { retriever.release() } catch (_: Throwable) {}
            }
        }
        if (bmp != null) {
            VideoThumbnailCache.cache.put(videoPath, bmp)
        }
        thumbBitmap = bmp
    }
    return thumbBitmap
}

private fun resolvePlayableVideoUri(rawPath: String?): Uri? {
    if (rawPath.isNullOrBlank()) return null
    return if (rawPath.startsWith("content://") || rawPath.startsWith("file://")) {
        Uri.parse(rawPath)
    } else {
        val f = File(rawPath)
        if (f.exists()) Uri.fromFile(f) else null
    }
}

private fun resolveImageFileIfExists(rawPath: String?): File? {
    return rawPath
        ?.takeIf { !it.endsWith(".mp4", ignoreCase = true) }
        ?.let { File(it) }
        ?.takeIf { it.exists() }
}

private fun hasRecordMedia(record: MeasureRecord): Boolean {
    val hasVideo = !record.videoPath.isNullOrBlank() ||
        record.imagePath?.endsWith(".mp4", ignoreCase = true) == true
    val hasImage = !record.imagePath.isNullOrBlank() &&
        !record.imagePath.endsWith(".mp4", ignoreCase = true)
    return hasVideo || hasImage
}

private fun formatPlaybackDuration(ms: Int): String {
    val totalSec = (ms.coerceAtLeast(0) / 1000)
    val mins = totalSec / 60
    val secs = totalSec % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryFullScreenPage(
    records: List<MeasureRecord>,
    viewModel: MeasureViewModel,
    onSelectRecord: (MeasureRecord) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentLang by viewModel.currentLanguage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showClearConfirm by remember { mutableStateOf(false) }

    val arRecords = remember(records) {
        records.filter { it.type != "RULER" && it.type != "LEVEL" }
    }

    CompositionLocalProvider(LocalAppLanguage provides currentLang) {
        Scaffold(
            modifier = modifier
                .fillMaxSize()
                .testTag("history_fullscreen_page"),
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = tr("hist_header_fmt", arRecords.size),
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("history_page_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = tr("hist_close_desc")
                            )
                        }
                    },
                    actions = {
                        if (arRecords.isNotEmpty()) {
                            IconButton(
                                onClick = { ShareUtility.exportAllRecordsCsv(context, arRecords, currentLang) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("history_export_csv_button")
                            ) {
                                Icon(
                                    imageVector = AppIcons.FileUpload,
                                    contentDescription = tr("hist_export_csv"),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(
                                onClick = { showClearConfirm = true },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("history_clear_all_button")
                            ) {
                                Icon(
                                    imageVector = AppIcons.DeleteSweep,
                                    contentDescription = tr("clear_all"),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                HistorySheetContent(
                    records = records,
                    viewModel = viewModel,
                    onSelectRecord = onSelectRecord,
                    onClose = onClose,
                    isFullScreenPage = true,
                    showHeader = false
                )
            }
        }

        if (showClearConfirm) {
            AlertDialog(
                onDismissRequest = { showClearConfirm = false },
                title = { Text(tr("hist_clear_title"), fontWeight = FontWeight.Bold) },
                text = { Text(tr("hist_clear_msg")) },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.clearAllRecords()
                            showClearConfirm = false
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) {
                        Text(tr("hist_clear_confirm_btn"))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showClearConfirm = false }) {
                        Text(tr("cancel"))
                    }
                }
            )
        }
    }
}

/**
 * Large-screen & Foldable List-Detail workspace for Measurement History.
 * Left pane: Search, category chips, stats, and selectable record cards.
 * Right pane: Live detail view with inline video/photo preview, notes editor, and share/export tools.
 * Automatically respects physical vertical hinge bounds in Book posture.
 */
@Composable
fun HistoryTwoPaneWorkspace(
    records: List<MeasureRecord>,
    selectedRecordId: Int?,
    onSelectRecord: (MeasureRecord) -> Unit,
    onClearSelection: () -> Unit,
    onClose: () -> Unit,
    viewModel: MeasureViewModel,
    adaptiveState: AdaptiveWindowState,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val currentLang by viewModel.currentLanguage.collectAsStateWithLifecycle()
    val (hingeTrackerModifier, hingeMetrics) = rememberLocalHingeTracker(adaptiveState)

    val arRecords = remember(records) {
        records.filter { it.type != "RULER" && it.type != "LEVEL" }
    }

    val activeRecord = remember(selectedRecordId, arRecords) {
        arRecords.find { it.id == selectedRecordId } ?: arRecords.firstOrNull()
    }

    LaunchedEffect(activeRecord?.id, selectedRecordId) {
        if (activeRecord != null && selectedRecordId != activeRecord.id) {
            onSelectRecord(activeRecord)
        } else if (activeRecord == null && selectedRecordId != null) {
            onClearSelection()
        }
    }

    CompositionLocalProvider(LocalAppLanguage provides currentLang) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = modifier
            .fillMaxSize()
            .then(hingeTrackerModifier)
            .testTag("history_two_pane_workspace")
    ) {
        val hasHingeSplit = adaptiveState.isBook && hingeMetrics.containerWidthPx > 0
        Row(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(
                    WindowInsets.systemBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.Horizontal)
                )
        ) {
            // Left Pane: History List
            val listPaneModifier = if (hasHingeSplit) {
                Modifier
                    .width(hingeMetrics.leftPaneWidthDp(density, fallbackFraction = 0.44f))
                    .fillMaxHeight()
            } else {
                Modifier
                    .weight(0.43f)
                    .widthIn(min = 300.dp, max = 480.dp)
                    .fillMaxHeight()
            }

            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = listPaneModifier.testTag("history_list_pane")
            ) {
                HistorySheetContent(
                    records = records,
                    viewModel = viewModel,
                    onSelectRecord = onSelectRecord,
                    onClose = onClose,
                    selectedRecordId = activeRecord?.id,
                    isTwoPaneMode = true
                )
            }

            // Hinge Spacer or Subtle Flat Divider
            if (hasHingeSplit) {
                Spacer(
                    modifier = Modifier
                        .width(hingeMetrics.verticalHingeGapDp(density))
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                        .testTag("history_hinge_gap")
                )
            } else {
                VerticalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
            }

            // Right Pane: Measurement Detail
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                    .padding(horizontal = 24.dp, vertical = 16.dp)
                    .testTag("history_detail_pane"),
                contentAlignment = Alignment.TopCenter
            ) {
                if (activeRecord != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 640.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    shape = ExpressiveCookie9Shape,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = AppIcons.Analytics,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Column {
                                    Text(
                                        text = tr("hist_detail_title"),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontFamily = GoogleSansRounded,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = tr("hist_detail_subtitle"),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            FilledTonalIconButton(
                                onClick = onClose,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("history_two_pane_close_btn")
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = tr("hist_close_desc"))
                            }
                        }

                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            modifier = Modifier.padding(bottom = 14.dp)
                        )

                        RecordDetailPaneContent(
                            record = activeRecord,
                            allRecords = arRecords,
                            viewModel = viewModel,
                            onAfterDelete = {
                                val next = arRecords.firstOrNull { it.id != activeRecord.id }
                                if (next != null) {
                                    onSelectRecord(next)
                                } else {
                                    onClearSelection()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    // Inviting Empty Detail State
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = ExpressiveCookie9Shape,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier.size(84.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = AppIcons.SquareFoot,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(38.dp)
                                )
                            }
                        }
                        Text(
                            text = tr("hist_select_left_title"),
                            style = MaterialTheme.typography.titleMedium,
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = tr("hist_select_left_desc"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
    }
}

@Composable
fun HistorySheetContent(
    records: List<MeasureRecord>,
    viewModel: MeasureViewModel,
    onSelectRecord: (MeasureRecord) -> Unit,
    onClose: () -> Unit,
    selectedRecordId: Int? = null,
    isTwoPaneMode: Boolean = false,
    isFullScreenPage: Boolean = false,
    showHeader: Boolean = true
) {
    val currentLang by viewModel.currentLanguage.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalAppLanguage provides currentLang) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf("ALL") }
    var showClearConfirm by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val fillHeightLayout = isTwoPaneMode || isFullScreenPage

    // Exclude Screen Ruler and Spirit Level entries cleanly
    val arRecords = remember(records) {
        records.filter { it.type != "RULER" && it.type != "LEVEL" }
    }

    val categories = remember(currentLang) {
        listOf(
            "ALL" to TranslationManager.getString("hist_filter_all", currentLang),
            "LINEAR" to TranslationManager.getString("hist_filter_linear", currentLang),
            "GEOMETRY" to TranslationManager.getString("hist_filter_geometry", currentLang),
            "MEDIA" to TranslationManager.getString("hist_filter_media", currentLang)
        )
    }

    val filteredRecords = remember(arRecords, searchQuery, selectedCategory) {
        arRecords.filter { record ->
            val matchesCategory = when (selectedCategory) {
                "ALL" -> true
                "LINEAR" -> record.type == "DISTANCE" || record.type == "CAM" || record.type == "HEIGHT" || record.type.isEmpty()
                "GEOMETRY" -> record.type == "AREA" || record.type == "CIRCLE" || record.type == "ANGLE"
                "MEDIA" -> hasRecordMedia(record)
                else -> true
            }
            val matchesSearch = searchQuery.isBlank() ||
                record.title.contains(searchQuery, ignoreCase = true) ||
                (record.notes?.contains(searchQuery, ignoreCase = true) == true)
            matchesCategory && matchesSearch
        }
    }

    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (fillHeightLayout) Modifier.fillMaxHeight() else Modifier)
            .padding(horizontal = if (isFullScreenPage) 16.dp else 20.dp, vertical = if (fillHeightLayout) 10.dp else 8.dp)
            .testTag("history_sheet_content")
    ) {
        if (showHeader) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = tr("hist_header_fmt", arRecords.size),
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = GoogleSansRounded,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (arRecords.isNotEmpty()) {
                        IconButton(
                            onClick = { ShareUtility.exportAllRecordsCsv(context, arRecords, currentLang) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                AppIcons.FileUpload,
                                contentDescription = tr("hist_export_csv"),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        TextButton(
                            onClick = { showClearConfirm = true },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Icon(AppIcons.DeleteSweep, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr("clear_all"))
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
        }

        // Search Bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text(tr("hist_search_hint")) },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = tr("common_clear_search"))
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("history_search_field")
        )

        Spacer(modifier = Modifier.height(10.dp))

        if (arRecords.isNotEmpty()) {
            val totalCount = arRecords.size
            val sumDistance = remember(arRecords) {
                arRecords
                    .filter { it.type == "DISTANCE" || it.type == "CAM" || it.type == "HEIGHT" || it.type.isEmpty() }
                    .sumOf { it.value }
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(tr("hist_stats_title"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            tr("hist_stats_summary_fmt", totalCount, String.format(Locale.getDefault(), "%.2f", sumDistance)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = { ShareUtility.exportRecordsAsCsvText(context, arRecords, currentLang) },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Share, null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(tr("hist_export_report"), fontSize = 12.sp)
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        // Unified 4-Chip Non-Scrolling Connected Category Filter Bar
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("history_connected_filter_group")
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp)
            ) {
                categories.forEachIndexed { idx, (code, label) ->
                    val isSelected = selectedCategory == code
                    val pillInteraction = remember { MutableInteractionSource() }
                    val isPressed by pillInteraction.collectIsPressedAsState()
                    val pillShape = rememberExpressiveConnectedShape(
                        index = idx,
                        count = categories.size,
                        isActive = isSelected,
                        isPressed = isPressed,
                        outerCorner = 18.dp,
                        innerRestingCorner = 3.dp,
                        innerActiveCorner = 12.dp
                    )
                    val pillBg by animateColorAsState(
                        targetValue = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                        animationSpec = ExpressiveMotion.effectsDefault(),
                        label = "catPillBg_$code"
                    )
                    val pillFg by animateColorAsState(
                        targetValue = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        animationSpec = ExpressiveMotion.effectsDefault(),
                        label = "catPillFg_$code"
                    )

                    Surface(
                        color = pillBg,
                        contentColor = pillFg,
                        shape = pillShape,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(pillShape)
                            .clickable(
                                interactionSource = pillInteraction,
                                indication = ripple(bounded = true)
                            ) { selectedCategory = code }
                            .testTag("history_filter_${code.lowercase()}")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = pillFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (filteredRecords.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (fillHeightLayout) Modifier.weight(1f) else Modifier.height(210.dp)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Surface(
                        shape = ExpressiveCookie9Shape,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier.size(76.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                AppIcons.HistoryToggleOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = if (arRecords.isEmpty()) tr("hist_empty_title") else tr("hist_no_match_title"),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (arRecords.isEmpty()) tr("hist_empty_desc") else tr("hist_no_match_desc"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (arRecords.isNotEmpty() && (searchQuery.isNotBlank() || selectedCategory != "ALL")) {
                        Spacer(Modifier.height(12.dp))
                        FilledTonalButton(
                            onClick = {
                                searchQuery = ""
                                selectedCategory = "ALL"
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("history_reset_filters_button")
                        ) {
                            Icon(AppIcons.RestartAlt, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("hist_reset_filters"), fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (fillHeightLayout) Modifier.weight(1f) else Modifier.heightIn(max = 440.dp)),
                contentPadding = if (isFullScreenPage) PaddingValues(bottom = 24.dp) else PaddingValues(0.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                itemsIndexed(filteredRecords, key = { _, record -> record.id }) { index, record ->
                    val position = getGroupedPosition(index, filteredRecords.size)
                    val isSelectedInPane = isTwoPaneMode && selectedRecordId == record.id
                    val resolvedVideoPath = record.videoPath
                        ?: record.imagePath?.takeIf { it.endsWith(".mp4", ignoreCase = true) }
                    val isVideo = !resolvedVideoPath.isNullOrBlank()
                    val imageFile = remember(record.imagePath) {
                        record.imagePath
                            ?.takeIf { !it.endsWith(".mp4", ignoreCase = true) }
                            ?.let { File(it) }
                            ?.takeIf { it.exists() }
                    }
                    val videoFrameThumb = if (isVideo && imageFile == null) {
                        rememberVideoThumbnail(resolvedVideoPath)
                    } else null

                    val cardColor = if (isSelectedInPane) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    }
                    val cardBorder = if (isSelectedInPane) {
                        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                    } else {
                        null
                    }

                    Surface(
                        color = cardColor,
                        border = cardBorder,
                        shape = groupedItemShape(position, outerCorner = 20.dp, innerCorner = 4.dp),
                        onClick = { onSelectRecord(record) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("history_record_item_${record.id}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // Photo / Video Thumbnail Box
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                contentAlignment = Alignment.Center
                            ) {
                                when {
                                    imageFile != null -> {
                                        AsyncImage(
                                            model = imageFile,
                                            contentDescription = if (isVideo) tr("hist_thumb_video") else tr("hist_thumb_photo"),
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop
                                        )
                                    }
                                    videoFrameThumb != null -> {
                                        val thumbImageBitmap = remember(videoFrameThumb) { videoFrameThumb.asImageBitmap() }
                                        Image(
                                            bitmap = thumbImageBitmap,
                                            contentDescription = tr("hist_thumb_video"),
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop
                                        )
                                    }
                                    else -> {
                                        Icon(
                                            imageVector = when {
                                                isVideo -> AppIcons.Videocam
                                                record.type == "AREA" -> AppIcons.SquareFoot
                                                record.type == "HEIGHT" -> AppIcons.Height
                                                record.type == "VOLUME" -> AppIcons.ViewInAr
                                                record.type == "CIRCLE" -> AppIcons.Adjust
                                                record.type == "ANGLE" -> AppIcons.Architecture
                                                else -> AppIcons.LinearScale
                                            },
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(32.dp)
                                        )
                                    }
                                }

                                if (isVideo) {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.62f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayArrow,
                                            contentDescription = tr("hist_play_video"),
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Surface(
                                        color = Color.Black.copy(alpha = 0.7f),
                                        shape = RoundedCornerShape(6.dp),
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(4.dp)
                                    ) {
                                        Text(
                                            text = tr("hist_badge_video"),
                                            color = Color.White,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                } else if (imageFile != null) {
                                    Surface(
                                        color = Color.Black.copy(alpha = 0.55f),
                                        shape = CircleShape,
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(4.dp)
                                            .size(18.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = AppIcons.PhotoCamera,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(11.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            // Middle Info Column
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = when {
                                                isVideo -> tr("hist_badge_video")
                                                record.type == "AREA" -> tr("hist_badge_area")
                                                record.type == "HEIGHT" -> tr("hist_badge_height")
                                                record.type == "VOLUME" -> tr("hist_badge_volume")
                                                record.type == "CIRCLE" -> tr("hist_badge_circle")
                                                record.type == "ANGLE" -> tr("hist_badge_angle")
                                                record.value == 0.0 && imageFile != null -> tr("hist_badge_photo")
                                                else -> tr("hist_badge_distance")
                                            },
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    Text(
                                        text = record.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Spacer(modifier = Modifier.height(2.dp))

                                val formattedVal = when {
                                    record.value == 0.0 && isVideo -> tr("hist_title_video")
                                    record.value == 0.0 && imageFile != null -> tr("hist_title_photo")
                                    record.type == "AREA" -> viewModel.formatArea(record.value, record.unit)
                                    record.type == "VOLUME" -> viewModel.formatVolume(record.value, record.unit)
                                    record.type == "ANGLE" -> "${Math.round(record.value)}°"
                                    else -> viewModel.formatLength(record.value, record.unit)
                                }
                                Text(
                                    text = formattedVal,
                                    style = ExpressiveTypography.displayNumeralMedium,
                                    fontSize = 19.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )

                                if (!record.notes.isNullOrBlank()) {
                                    Text(
                                        text = "📝 ${record.notes}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Text(
                                    text = dateFormat.format(Date(record.timestamp)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                )
                            }

                            // Right Action: Copy, Share & Delete (48dp touch targets)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                IconButton(
                                    onClick = {
                                        ShareUtility.copyToClipboard(context, record, currentLang)
                                        viewModel.showToast(
                                            TranslationManager.formatString("hist_copied_title_fmt", currentLang, record.title)
                                        )
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        AppIcons.ContentCopy,
                                        contentDescription = tr("hist_copy_text"),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                IconButton(
                                    onClick = { ShareUtility.shareRecord(context, record, currentLang) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Share,
                                        contentDescription = tr("common_share"),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                IconButton(
                                    onClick = { viewModel.deleteRecord(record) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        AppIcons.DeleteOutline,
                                        contentDescription = tr("common_delete"),
                                        tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (!fillHeightLayout) {
            Spacer(modifier = Modifier.height(20.dp))
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(tr("hist_clear_title"), fontWeight = FontWeight.Bold) },
            text = { Text(tr("hist_clear_msg")) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearAllRecords()
                        showClearConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(tr("hist_clear_confirm_btn"))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(tr("cancel"))
                }
            }
        )
    }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordDetailPage(
    record: MeasureRecord,
    allRecords: List<MeasureRecord>,
    viewModel: MeasureViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentLang by viewModel.currentLanguage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val arRecords = remember(allRecords) {
        allRecords.filter { it.type != "RULER" && it.type != "LEVEL" }
    }

    CompositionLocalProvider(LocalAppLanguage provides currentLang) {
        Scaffold(
            modifier = modifier
                .fillMaxSize()
                .testTag("record_detail_page"),
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = tr("hist_detail_title"),
                            fontFamily = GoogleSansRounded,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("detail_page_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = tr("hist_back_desc")
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { ShareUtility.shareRecord(context, record, currentLang) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("detail_page_share_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = tr("common_share"),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            }
        ) { innerPadding ->
            RecordDetailPaneContent(
                record = record,
                allRecords = arRecords,
                viewModel = viewModel,
                onAfterDelete = onDismiss,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
fun RecordDetailDialog(
    record: MeasureRecord,
    viewModel: MeasureViewModel,
    onDismiss: () -> Unit
) {
    val currentLang by viewModel.currentLanguage.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalAppLanguage provides currentLang) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(max = 560.dp),
        title = {
            EnableWindowBlur(blurRadiusDp = 50)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        if (!record.videoPath.isNullOrBlank()) AppIcons.Videocam else AppIcons.Analytics,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = tr("hist_detail_title"),
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = tr("common_close"))
                }
            }
        },
        text = {
            RecordDetailPaneContent(
                record = record,
                viewModel = viewModel,
                onAfterDelete = onDismiss,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(tr("common_done"))
            }
        }
    )
    }
}

@Composable
fun RecordDetailPaneContent(
    record: MeasureRecord,
    viewModel: MeasureViewModel,
    onAfterDelete: () -> Unit,
    modifier: Modifier = Modifier,
    allRecords: List<MeasureRecord> = listOf(record)
) {
    val context = LocalContext.current
    val lang = LocalAppLanguage.current
    var titleText by remember(record.id, record.title) { mutableStateOf(record.title) }
    var notesText by remember(record.id, record.notes) { mutableStateOf(record.notes ?: "") }
    var isEditingDetails by remember(record.id) { mutableStateOf(false) }
    var showFullscreenPhoto by remember(record.id) { mutableStateOf(false) }
    var showFullscreenVideo by remember(record.id) { mutableStateOf(false) }

    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.getDefault()) }
    val resolvedVideoPath = record.videoPath
        ?: record.imagePath?.takeIf { it.endsWith(".mp4", ignoreCase = true) }
    val videoUri = remember(resolvedVideoPath) { resolvePlayableVideoUri(resolvedVideoPath) }
    val imageFile = remember(record.imagePath) { resolveImageFileIfExists(record.imagePath) }
    val photoRecords = remember(allRecords, record.id) {
        val list = allRecords.filter { rec ->
            val isVid = !rec.videoPath.isNullOrBlank() || rec.imagePath?.endsWith(".mp4", ignoreCase = true) == true
            !isVid && resolveImageFileIfExists(rec.imagePath) != null
        }
        if (imageFile != null && list.none { it.id == record.id }) listOf(record) + list else list
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Inline Video Player (with seek slider, time, mute & fullscreen modal) OR Clickable Photo Preview
        if (videoUri != null) {
            HistoryVideoPlayerCard(
                videoUri = videoUri,
                resolvedVideoPath = resolvedVideoPath,
                onOpenFullscreen = { showFullscreenVideo = true },
                onShowToast = { msg -> viewModel.showToast(msg) }
            )
        } else if (imageFile != null) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                shadowElevation = 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { showFullscreenPhoto = true }
                    .testTag("detail_photo_preview")
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    AsyncImage(
                        model = imageFile,
                        contentDescription = tr("hist_photo_desc"),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                    Surface(
                        color = Color.Black.copy(alpha = 0.62f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(AppIcons.ZoomIn, null, tint = Color.White, modifier = Modifier.size(14.dp))
                            Text(tr("hist_tap_enlarge"), color = Color.White, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // Measurement Title & Value Banner
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = titleText,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
                )

                val formattedVal = when {
                    record.value == 0.0 && videoUri != null -> tr("hist_title_video")
                    record.value == 0.0 && imageFile != null -> tr("hist_title_photo")
                    record.type == "AREA" -> viewModel.formatArea(record.value, record.unit)
                    record.type == "VOLUME" -> viewModel.formatVolume(record.value, record.unit)
                    record.type == "ANGLE" -> "${Math.round(record.value)}°"
                    else -> viewModel.formatLength(record.value, record.unit)
                }
                Text(
                    text = formattedVal,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Black,
                    color = MaterialTheme.colorScheme.primary
                )

                Text(
                    text = tr("hist_time_fmt", dateFormat.format(Date(record.timestamp))),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Inline Title & Notes Editor
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = tr("hist_notes_header"),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                if (!isEditingDetails) {
                    TextButton(
                        onClick = { isEditingDetails = true },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("detail_edit_button")
                    ) {
                        Text(tr("common_edit"))
                    }
                }
            }

            if (isEditingDetails) {
                OutlinedTextField(
                    value = titleText,
                    onValueChange = { titleText = it },
                    label = { Text(tr("hist_edit_title")) },
                    placeholder = { Text(tr("hist_title_placeholder")) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("detail_title_input")
                )
                OutlinedTextField(
                    value = notesText,
                    onValueChange = { notesText = it },
                    placeholder = { Text(tr("hist_notes_placeholder")) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("detail_notes_input"),
                    shape = RoundedCornerShape(12.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = {
                            titleText = record.title
                            notesText = record.notes ?: ""
                            isEditingDetails = false
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(tr("cancel"))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            viewModel.updateRecordTitleAndNotes(record, titleText, notesText)
                            isEditingDetails = false
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("detail_save_edit_button")
                    ) {
                        Text(tr("hist_save_changes"))
                    }
                }
            } else {
                Text(
                    text = if (notesText.isNotBlank()) notesText else tr("hist_no_notes"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (notesText.isNotBlank()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }
        }

        HorizontalDivider()

        // Share Buttons Section
        Text(
            text = tr("hist_share_header"),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold
        )

        Button(
            onClick = { ShareUtility.shareRecord(context, record, lang) },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Icon(Icons.Rounded.Share, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (videoUri != null) tr("hist_share_video_data") else tr("hist_share_photo_report"), fontWeight = FontWeight.Bold)
        }

        // Secondary Row: Email & PDF Report
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = { ShareUtility.shareViaEmail(context, record, lang) },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            ) {
                Icon(AppIcons.Mail, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr("hist_email"), fontSize = 13.sp)
            }

            FilledTonalButton(
                onClick = { ShareUtility.sharePdfReport(context, record, lang) },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            ) {
                Icon(AppIcons.PictureAsPdf, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr("hist_pdf_report"), fontSize = 13.sp)
            }
        }

        // Tertiary Row: Copy text & Delete
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    ShareUtility.copyToClipboard(context, record, lang)
                    viewModel.showToast(TranslationManager.getString("hist_copied_text_toast", lang))
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            ) {
                Icon(AppIcons.ContentCopy, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr("hist_copy_text"), fontSize = 13.sp)
            }

            OutlinedButton(
                onClick = {
                    viewModel.deleteRecord(record)
                    onAfterDelete()
                },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.Delete, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr("hist_delete_record"), fontSize = 13.sp)
            }
        }
    }

    if (showFullscreenPhoto && imageFile != null) {
        FullscreenPhotoViewer(
            photoRecords = photoRecords,
            initialRecordId = record.id,
            onDismiss = { showFullscreenPhoto = false }
        )
    }

    if (showFullscreenVideo && videoUri != null) {
        FullscreenVideoModal(
            videoUri = videoUri,
            resolvedVideoPath = resolvedVideoPath,
            onDismiss = { showFullscreenVideo = false },
            onShowToast = { msg -> viewModel.showToast(msg) }
        )
    }
}

@Composable
private fun HistoryVideoPlayerCard(
    videoUri: Uri,
    resolvedVideoPath: String?,
    onOpenFullscreen: () -> Unit,
    onShowToast: (String) -> Unit,
    isFullscreenModal: Boolean = false
) {
    val context = LocalContext.current
    val lang = LocalAppLanguage.current
    var isVideoPlaying by remember(videoUri) { mutableStateOf(true) }
    var isMuted by remember(videoUri) { mutableStateOf(false) }
    var videoPlaybackError by remember(videoUri) { mutableStateOf(false) }
    var videoViewRef by remember(videoUri) { mutableStateOf<VideoView?>(null) }
    var mediaPlayerRef by remember(videoUri) { mutableStateOf<MediaPlayer?>(null) }
    var durationMs by remember(videoUri) { mutableIntStateOf(0) }
    var positionMs by remember(videoUri) { mutableIntStateOf(0) }
    var isSeeking by remember(videoUri) { mutableStateOf(false) }

    DisposableEffect(videoUri) {
        onDispose {
            try {
                videoViewRef?.stopPlayback()
            } catch (_: Throwable) {}
            videoViewRef = null
            mediaPlayerRef = null
        }
    }

    LaunchedEffect(videoViewRef, isVideoPlaying, videoPlaybackError) {
        while (!videoPlaybackError) {
            val vv = videoViewRef
            if (vv != null && !isSeeking) {
                try {
                    val dur = vv.duration
                    if (dur > 0) durationMs = dur
                    val pos = vv.currentPosition
                    if (pos >= 0) positionMs = pos
                } catch (_: Throwable) {}
            }
            delay(200L)
        }
    }

    Surface(
        shape = RoundedCornerShape(if (isFullscreenModal) 0.dp else 18.dp),
        color = Color.Black,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isFullscreenModal) Modifier.fillMaxHeight() else Modifier.height(250.dp))
            .testTag(if (isFullscreenModal) "fullscreen_video_player" else "detail_video_player")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (videoPlaybackError) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        AppIcons.VideocamOff,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = tr("hist_video_preview_err"),
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            } else {
                key(videoUri) {
                    AndroidView(
                        factory = { ctx ->
                            FrameLayout(ctx).apply {
                                val vv = VideoView(ctx).apply {
                                    layoutParams = FrameLayout.LayoutParams(
                                        FrameLayout.LayoutParams.MATCH_PARENT,
                                        FrameLayout.LayoutParams.MATCH_PARENT,
                                        android.view.Gravity.CENTER
                                    )
                                    setVideoURI(videoUri)
                                    setOnPreparedListener { mp ->
                                        mediaPlayerRef = mp
                                        mp.isLooping = true
                                        val vol = if (isMuted) 0f else 1f
                                        try { mp.setVolume(vol, vol) } catch (_: Throwable) {}
                                        durationMs = mp.duration.coerceAtLeast(0)
                                        if (isVideoPlaying) start()
                                    }
                                    setOnErrorListener { _, _, _ ->
                                        videoPlaybackError = true
                                        isVideoPlaying = false
                                        true
                                    }
                                }
                                videoViewRef = vv
                                addView(vv)
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // Bottom Scrubbing & Playback Controls Scrim
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.64f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val safeDuration = durationMs.coerceAtLeast(1)
                Slider(
                    value = positionMs.coerceIn(0, safeDuration).toFloat(),
                    onValueChange = { newPos ->
                        isSeeking = true
                        positionMs = newPos.toInt()
                    },
                    onValueChangeFinished = {
                        videoViewRef?.seekTo(positionMs)
                        isSeeking = false
                    },
                    valueRange = 0f..safeDuration.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = Color.White.copy(alpha = 0.30f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(32.dp)
                        .testTag(if (isFullscreenModal) "fullscreen_video_seek_slider" else "detail_video_seek_slider")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledTonalIconButton(
                            onClick = {
                                val vv = videoViewRef
                                if (vv != null && !videoPlaybackError) {
                                    if (vv.isPlaying) {
                                        vv.pause()
                                        isVideoPlaying = false
                                    } else {
                                        vv.start()
                                        isVideoPlaying = true
                                    }
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag(if (isFullscreenModal) "fullscreen_video_play_pause_btn" else "detail_video_play_pause_btn")
                        ) {
                            Icon(
                                if (isVideoPlaying) AppIcons.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isVideoPlaying) tr("hist_pause_video") else tr("hist_play_video")
                            )
                        }

                        FilledTonalIconButton(
                            onClick = {
                                if (!videoPlaybackError) {
                                    videoViewRef?.let { vv ->
                                        vv.seekTo(0)
                                        positionMs = 0
                                        vv.start()
                                        isVideoPlaying = true
                                    }
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag(if (isFullscreenModal) "fullscreen_video_replay_btn" else "detail_video_replay_btn")
                        ) {
                            Icon(AppIcons.Replay, contentDescription = tr("hist_replay_video"))
                        }

                        FilledTonalIconButton(
                            onClick = {
                                val nextMuted = !isMuted
                                isMuted = nextMuted
                                val vol = if (nextMuted) 0f else 1f
                                try {
                                    mediaPlayerRef?.setVolume(vol, vol)
                                } catch (_: Throwable) {}
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag(if (isFullscreenModal) "fullscreen_video_mute_btn" else "detail_video_mute_btn")
                        ) {
                            Icon(
                                imageVector = if (isMuted) AppIcons.VolumeOff else AppIcons.VolumeUp,
                                contentDescription = if (isMuted) tr("hist_unmute") else tr("hist_mute")
                            )
                        }

                        Text(
                            text = "${formatPlaybackDuration(positionMs)} / ${formatPlaybackDuration(durationMs)}",
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            style = ExpressiveTypography.labelNumeral,
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .testTag(if (isFullscreenModal) "fullscreen_video_time_label" else "detail_video_time_label")
                        )
                    }

                    if (isFullscreenModal) {
                        FilledTonalIconButton(
                            onClick = {
                                try {
                                    val shareableUri = if (resolvedVideoPath != null && !resolvedVideoPath.startsWith("content://")) {
                                        androidx.core.content.FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            File(resolvedVideoPath)
                                        )
                                    } else videoUri
                                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(shareableUri, "video/mp4")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(viewIntent)
                                } catch (_: Throwable) {
                                    onShowToast(TranslationManager.getString("hist_no_video_player", lang))
                                }
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(AppIcons.OpenInNew, contentDescription = tr("hist_fullscreen_play"))
                        }
                    } else {
                        FilledTonalIconButton(
                            onClick = onOpenFullscreen,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("detail_video_fullscreen_btn")
                        ) {
                            Icon(AppIcons.OpenInNew, contentDescription = tr("hist_fullscreen_play"))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FullscreenVideoModal(
    videoUri: Uri,
    resolvedVideoPath: String?,
    onDismiss: () -> Unit,
    onShowToast: (String) -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BackHandler { onDismiss() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag("fullscreen_video_dialog")
        ) {
            HistoryVideoPlayerCard(
                videoUri = videoUri,
                resolvedVideoPath = resolvedVideoPath,
                onOpenFullscreen = {},
                onShowToast = onShowToast,
                isFullscreenModal = true
            )
            FilledTonalIconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(16.dp)
                    .size(48.dp)
                    .testTag("fullscreen_video_close_btn")
            ) {
                Icon(Icons.Rounded.Close, contentDescription = tr("hist_close_fullscreen_desc"))
            }
        }
    }
}

@Composable
fun FullscreenPhotoViewer(
    photoRecords: List<MeasureRecord>,
    initialRecordId: Int,
    onDismiss: () -> Unit
) {
    val startIdx = remember(photoRecords, initialRecordId) {
        photoRecords.indexOfFirst { it.id == initialRecordId }.coerceAtLeast(0)
    }
    var currentIndex by remember(photoRecords, startIdx) { mutableIntStateOf(startIdx) }
    val activeRecord = photoRecords.getOrNull(currentIndex)
    val activeFile = remember(activeRecord?.imagePath) { resolveImageFileIfExists(activeRecord?.imagePath) }

    var scale by remember(currentIndex) { mutableFloatStateOf(1f) }
    var offset by remember(currentIndex) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    fun clampOffset(raw: Offset, curScale: Float): Offset {
        if (curScale <= 1.01f || viewportSize.width <= 0 || viewportSize.height <= 0) {
            return Offset.Zero
        }
        val maxX = ((curScale - 1f) * viewportSize.width) / 2f
        val maxY = ((curScale - 1f) * viewportSize.height) / 2f
        return Offset(
            x = raw.x.coerceIn(-maxX, maxX),
            y = raw.y.coerceIn(-maxY, maxY)
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BackHandler { onDismiss() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.96f))
                .onSizeChanged { viewportSize = it }
                .testTag("fullscreen_photo_viewer")
        ) {
            if (activeFile != null) {
                AsyncImage(
                    model = activeFile,
                    contentDescription = tr("hist_fullscreen_photo_desc"),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(currentIndex) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1.25f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.5f
                                    }
                                }
                            )
                        }
                        .pointerInput(currentIndex) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 5f)
                                val nextOffset = if (nextScale <= 1.01f) {
                                    Offset.Zero
                                } else {
                                    clampOffset(offset + pan, nextScale)
                                }
                                scale = nextScale
                                offset = nextOffset
                            }
                        }
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                        .padding(16.dp)
                )
            }

            // Top Action Row: Title/Counter + Reset Zoom + Close
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Text(
                            text = activeRecord?.title.orEmpty(),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (photoRecords.size > 1) {
                            Text(
                                text = tr("hist_photo_index_fmt", currentIndex + 1, photoRecords.size),
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = 11.sp,
                                style = ExpressiveTypography.labelNumeral,
                                modifier = Modifier.testTag("fullscreen_photo_counter")
                            )
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (abs(scale - 1f) > 0.05f) {
                        FilledTonalIconButton(
                            onClick = {
                                scale = 1f
                                offset = Offset.Zero
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("fullscreen_photo_reset_zoom_btn")
                        ) {
                            Icon(AppIcons.RestartAlt, contentDescription = tr("hist_reset_zoom"))
                        }
                    }
                    FilledTonalIconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("fullscreen_photo_close_btn")
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = tr("hist_close_fullscreen_desc"))
                    }
                }
            }

            // Bottom Prev/Next photo switcher when multiple photos exist
            if (photoRecords.size > 1) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 20.dp, start = 20.dp, end = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalIconButton(
                        onClick = {
                            if (currentIndex > 0) currentIndex -= 1
                        },
                        enabled = currentIndex > 0,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("fullscreen_photo_prev_btn")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            contentDescription = tr("hist_prev_photo")
                        )
                    }
                    FilledTonalIconButton(
                        onClick = {
                            if (currentIndex < photoRecords.lastIndex) currentIndex += 1
                        },
                        enabled = currentIndex < photoRecords.lastIndex,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("fullscreen_photo_next_btn")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = tr("hist_next_photo")
                        )
                    }
                }
            }
        }
    }
}
