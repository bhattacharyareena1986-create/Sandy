package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.example.database.MediaJobDao
import com.example.database.MediaJobEntity
import com.example.media.ImageAspectRatio
import com.example.media.ImageStylePreset
import com.example.media.LuminaImageWorker
import com.example.media.MediaExportHelper
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.image.LuminaApexXEngine
import com.example.multimodal.image.VisionQualityRefiner
import com.example.data.models.ThinkingLevelOption
import com.example.repositories.ThinkingLevelMode
import com.example.repositories.ThinkingLevelPreferences
import com.example.ui.components.CinematicGenerationLoaderCard
import com.example.ui.components.EnhancerMode
import com.example.ui.components.IMAGE_STARTERS
import com.example.ui.components.MagicEnhanceButton
import com.example.ui.components.StarterTemplateGrid
import com.example.ui.components.ThinkingLevelDropdown
import com.example.ui.components.VoiceInputButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

import androidx.compose.runtime.LaunchedEffect
import com.example.di.AppContainer
import com.example.multimodal.image.CarbonImageReferenceRole
import com.example.multimodal.image.CarbonImageRepository
import com.example.ui.components.CarbonImageCostApprovalDialog
import com.example.ui.components.CarbonImageDirectorOptionsCard
import com.example.ui.components.CarbonImageProjectsSheet
import com.example.ui.components.CarbonImageQaAndHandoffStrip
import com.example.ui.components.CarbonImageReferenceTray
import com.example.ui.components.CarbonImageRoutingBar
import com.example.ui.components.CarbonImageThinkingCard
import com.example.ui.components.CarbonImageVisualThinkingBar
import com.example.ui.components.CarbonInspectableTraceCard
import com.example.ui.components.CarbonThinkingTierSelectorStrip
import com.example.ui.state.CarbonImageController
import com.example.ui.state.CarbonImageUiState

/**
 * Mode 2: LUMINA APEX-X + Carbon Fusion Image Intelligence Studio.
 * Fuses 6 Visual Thinking Modes, Tier 0 Free FLUX & Lucid, optional Zero-Spend Paid APIs,
 * Vision QA verification, and 1-tap Chronos Video continuity handoff.
 */
@Composable
fun ImageStudioScreen(
    mediaJobDao: MediaJobDao,
    carbonImageRepository: CarbonImageRepository? = null,
    initialPrompt: String? = null,
    onConsumeInitialPrompt: () -> Unit = {},
    onAnimateInVideoStudio: (prompt: String, imagePath: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val jobs by mediaJobDao.observeJobsByType("IMAGE").collectAsStateWithLifecycle(initialValue = emptyList())

    val resolvedCarbonRepo = remember(carbonImageRepository, context) {
        carbonImageRepository ?: runCatching { AppContainer.getInstance(context).carbonImageRepository }.getOrNull()
    }
    val resolvedOmniVault = remember(context) {
        runCatching { AppContainer.getInstance(context).carbonOmniVaultStore }.getOrNull()
    }
    val carbonController = remember(resolvedCarbonRepo, mediaJobDao, resolvedOmniVault) {
        resolvedCarbonRepo?.let {
            CarbonImageController(
                context = context.applicationContext,
                scope = scope,
                repository = it,
                mediaJobDao = mediaJobDao,
                omniVaultStore = resolvedOmniVault
            )
        }
    }
    LaunchedEffect(carbonController) {
        carbonController?.refreshProviders()
    }
    val carbonState by (carbonController?.uiState ?: remember {
        kotlinx.coroutines.flow.MutableStateFlow(CarbonImageUiState())
    }).collectAsStateWithLifecycle()
    val carbonProjects by (carbonController?.projects ?: remember {
        kotlinx.coroutines.flow.MutableStateFlow(emptyList())
    }).collectAsStateWithLifecycle()
    val carbonSubjects by (carbonController?.subjects ?: remember {
        kotlinx.coroutines.flow.MutableStateFlow(emptyList())
    }).collectAsStateWithLifecycle()
    var showCarbonProjectsSheet by remember { mutableStateOf(false) }

    val studioPrefs = remember(context) {
        context.getSharedPreferences("lumina_studio_prefs", android.content.Context.MODE_PRIVATE)
    }
    var prompt by remember { mutableStateOf("") }
    LaunchedEffect(initialPrompt) {
        if (!initialPrompt.isNullOrBlank()) {
            prompt = initialPrompt
            onConsumeInitialPrompt()
        }
    }
    var aspectRatio by remember(studioPrefs) {
        val saved = studioPrefs.getString("last_aspect_ratio", null)
        mutableStateOf(ImageAspectRatio.entries.firstOrNull { it.label == saved } ?: ImageAspectRatio.SQUARE)
    }
    var stylePreset by remember(studioPrefs) {
        val saved = studioPrefs.getString("last_style_preset", null)
        mutableStateOf(ImageStylePreset.entries.firstOrNull { it.name == saved } ?: ImageStylePreset.AUTO)
    }
    var selectedModelId by remember(studioPrefs) {
        val saved = studioPrefs.getString("last_selected_model_id", null)
        val valid = ImageProviderRouter.SELECTABLE_OPTIONS.any { it.id == saved }
        mutableStateOf(if (valid && saved != null) saved else ImageProviderRouter.LUMINA_MODEL_AUTO)
    }
    var thinkingLevel by remember(context) {
        mutableStateOf(ThinkingLevelPreferences.load(context, ThinkingLevelMode.IMAGES))
    }
    var referencePath by remember { mutableStateOf<String?>(null) }
    var viewerJob by remember { mutableStateOf<MediaJobEntity?>(null) }
    var savedFilePaths by remember { mutableStateOf(setOf<String>()) }
    var lastSaveClickMs by remember { mutableStateOf(mapOf<String, Long>()) }
    var isSavingFile by remember { mutableStateOf(false) }

    val refPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            carbonController?.addReferenceFromUri(uri, CarbonImageReferenceRole.SUBJECT)
            scope.launch(Dispatchers.IO) {
                val copied = MediaExportHelper.copyUriToPrivateFile(
                    context,
                    uri,
                    MediaExportHelper.imagesDir(context),
                    "ref"
                )
                withContext(Dispatchers.Main) {
                    referencePath = copied?.absolutePath
                }
            }
        }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun submitImageJob(overridePrompt: String? = null, overrideRefPath: String? = null) {
        val clean = (overridePrompt ?: prompt).trim()
        if (clean.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!granted) notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val activeRefPath = overrideRefPath ?: referencePath
        val activeStyleLabel = if (stylePreset == ImageStylePreset.AUTO) "" else stylePreset.label
        val chosenLevel = thinkingLevel
        val chosenModel = selectedModelId

        val ctrl = carbonController
        if (overridePrompt == null && ctrl != null && selectedModelId == ImageProviderRouter.LUMINA_MODEL_AUTO) {
            ctrl.submitCarbonGenerate(
                prompt = clean,
                aspectRatio = aspectRatio.label,
                onSubmittedClearInput = {
                    prompt = ""
                    referencePath = null
                },
                onFallbackLocalWorker = { fbPrompt, fbRef ->
                    val fallbackEntity = MediaJobEntity(
                        id = UUID.randomUUID().toString(),
                        mediaType = "IMAGE",
                        engineMode = LuminaApexXEngine.ENGINE_ID,
                        prompt = fbPrompt,
                        stylePreset = activeStyleLabel,
                        aspectRatio = aspectRatio.label,
                        status = "DEEP_THINKING",
                        statusMessage = "Lumina Deep Thinking...",
                        progressPercent = 5,
                        referenceImagePath = fbRef ?: activeRefPath,
                        modelUsed = ImageProviderRouter.formatBackendModelBadge(chosenModel),
                        createdAtEpochMs = System.currentTimeMillis()
                    )
                    prompt = ""
                    referencePath = null
                    scope.launch(Dispatchers.IO) {
                        mediaJobDao.upsertJob(fallbackEntity)
                        LuminaImageWorker.enqueue(
                            context = context,
                            jobId = fallbackEntity.id,
                            thinkingLevel = chosenLevel,
                            selectedModelId = chosenModel,
                            carbonThinkingTier = carbonState.carbonThinkingTier
                        )
                    }
                }
            )
            return
        }

        val queuedTargets = if (overridePrompt == null && chosenModel == ImageProviderRouter.LUMINA_MODEL_PARALLEL_COMPARE) {
            ImageProviderRouter.DEFAULT_PARALLEL_MODELS
        } else {
            listOf(chosenModel)
        }

        val nowMs = System.currentTimeMillis()
        val entitiesAndModels = queuedTargets.mapIndexed { idx, targetModel ->
            val jobId = UUID.randomUUID().toString()
            val labelBadge = ImageProviderRouter.formatBackendModelBadge(targetModel)
            val entity = MediaJobEntity(
                id = jobId,
                mediaType = "IMAGE",
                engineMode = LuminaApexXEngine.ENGINE_ID,
                prompt = clean,
                stylePreset = activeStyleLabel,
                aspectRatio = aspectRatio.label,
                status = "DEEP_THINKING",
                statusMessage = if (queuedTargets.size > 1) {
                    "Compare (${idx + 1}/${queuedTargets.size}): $labelBadge..."
                } else {
                    "Lumina Deep Thinking ($labelBadge)..."
                },
                progressPercent = 5,
                referenceImagePath = activeRefPath,
                modelUsed = labelBadge,
                createdAtEpochMs = nowMs + idx
            )
            entity to targetModel
        }

        if (overridePrompt == null) {
            prompt = ""
            referencePath = null
        }
        scope.launch(Dispatchers.IO) {
            entitiesAndModels.forEach { (entity, targetModel) ->
                mediaJobDao.upsertJob(entity)
                LuminaImageWorker.enqueue(
                    context = context,
                    jobId = entity.id,
                    thinkingLevel = chosenLevel,
                    selectedModelId = targetModel,
                    carbonThinkingTier = carbonState.carbonThinkingTier
                )
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
            .navigationBarsPadding()
            .testTag("image_studio_screen")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ThinkingLevelDropdown(
                selected = thinkingLevel,
                onSelect = {
                    thinkingLevel = it
                    ThinkingLevelPreferences.save(context, ThinkingLevelMode.IMAGES, it)
                },
                testTag = "image_thinking_dropdown"
            )
            Text(
                text = LuminaApexXEngine.DISPLAY_NAME,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        carbonController?.let { ctrl ->
            CarbonImageVisualThinkingBar(
                selectedThinkingMode = carbonState.visualThinkingMode,
                providersSnapshot = carbonState.providersSnapshot,
                projectCount = carbonProjects.size,
                onSelectThinkingMode = ctrl::selectVisualThinkingMode,
                onOpenProjectsSheet = { showCarbonProjectsSheet = true }
            )
            CarbonThinkingTierSelectorStrip(
                selectedTier = carbonState.carbonThinkingTier,
                domain = "image",
                onSelectTier = ctrl::selectCarbonThinkingTier
            )
            carbonState.latestBlueprint?.let { bp ->
                CarbonImageThinkingCard(
                    blueprint = bp,
                    warnings = carbonState.latestWarnings
                )
            }
            CarbonInspectableTraceCard(trace = carbonState.latestThinkingTrace)
            if (!carbonState.statusBanner.isNullOrBlank()) {
                Text(
                    text = carbonState.statusBanner.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
                )
            }
            if (!carbonState.errorBanner.isNullOrBlank()) {
                Text(
                    text = carbonState.errorBanner.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
                )
            }
        }

        if (jobs.isEmpty()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(40.dp)
                    )
                    Text(
                        text = LuminaApexXEngine.DISPLAY_NAME,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Deep-Thinking Visual Director + Multi-Engine Free FLUX & optional BYOK Nano Banana 3.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    StarterTemplateGrid(
                        templates = IMAGE_STARTERS,
                        onSelect = { starter ->
                            prompt = starter
                        },
                        testTagPrefix = "image_starter"
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(jobs, key = { it.id }) { job ->
                    val ratioFloat = ImageAspectRatio.entries.find { it.label == job.aspectRatio }?.ratioFloat ?: 1f
                    if (job.isActive) {
                        val parts = job.statusMessage.split("||", limit = 2)
                        val stageLabel = parts.firstOrNull()?.takeIf { it.isNotBlank() } ?: "Synthesizing image..."
                        val brief = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
                        CinematicGenerationLoaderCard(
                            title = stageLabel,
                            prompt = job.prompt,
                            progressPercent = job.progressPercent,
                            aspectRatioFloat = ratioFloat,
                            subtitle = brief ?: "Generating in background • Safe to switch tabs",
                            testTag = "image_job_progress_card",
                            jobKey = job.id
                        )
                    } else if (job.status == "COMPLETED" && !job.outputFilePath.isNullOrBlank()) {
                        val file = File(job.outputFilePath)
                        AnimatedVisibility(visible = true, enter = fadeIn()) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
                                    .clickable { viewerJob = job }
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    val thumbRequest = remember(file.absolutePath) {
                                        ImageRequest.Builder(context)
                                            .data(file)
                                            .size(720)
                                            .crossfade(true)
                                            .build()
                                    }
                                    SubcomposeAsyncImage(
                                        model = thumbRequest,
                                        contentDescription = job.prompt,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(ratioFloat.coerceIn(0.6f, 1.85f))
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(Color(0xFFF1F3F4))
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = job.prompt,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (job.modelUsed.isNotBlank()) {
                                                val isFreeFallback = job.modelUsed.contains("Free Zero-Key Fallback", ignoreCase = true) ||
                                                    job.modelUsed.contains("Free Fallback", ignoreCase = true)
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        text = job.modelUsed
                                                            .replace(" • Free Zero-Key Fallback", "")
                                                            .replace(" • Free Fallback", ""),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Medium,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false)
                                                    )
                                                    if (isFreeFallback) {
                                                        Surface(
                                                            color = MaterialTheme.colorScheme.secondaryContainer,
                                                            shape = RoundedCornerShape(999.dp),
                                                            modifier = Modifier.testTag("image_free_fallback_badge")
                                                        ) {
                                                            Text(
                                                                text = com.example.multimodal.image.ImageProviderRouter.FREE_FALLBACK_TIER_LABEL,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                                if (isFreeFallback) {
                                                    Text(
                                                        text = com.example.multimodal.image.ImageProviderRouter.FREE_FALLBACK_WARNING,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier
                                                            .padding(top = 2.dp)
                                                            .testTag("image_free_fallback_warning")
                                                    )
                                                }
                                            }
                                            if (job.statusMessage.isNotBlank() && job.statusMessage != "COMPLETED") {
                                                var showVisualThinking by remember(job.id) { mutableStateOf(false) }
                                                TextButton(
                                                    onClick = { showVisualThinking = !showVisualThinking },
                                                    contentPadding = PaddingValues(0.dp),
                                                    modifier = Modifier.minimumInteractiveComponentSize()
                                                ) {
                                                    Text(
                                                        text = if (showVisualThinking) "Hide Visual Thinking" else "Visual Thinking",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                AnimatedVisibility(visible = showVisualThinking) {
                                                    Text(
                                                        text = job.statusMessage,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                        val alreadySaved = file.absolutePath in savedFilePaths
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            if (alreadySaved) {
                                                Text(
                                                    text = "Saved to Gallery",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            IconButton(
                                                enabled = !isSavingFile,
                                                onClick = {
                                                    val now = android.os.SystemClock.elapsedRealtime()
                                                    val key = file.absolutePath
                                                    val lastClick = lastSaveClickMs[key] ?: 0L
                                                    if (now - lastClick < 1_500L) return@IconButton
                                                    if (key in savedFilePaths) {
                                                        Toast.makeText(context, "Already saved to Pictures/SuperMixedAI", Toast.LENGTH_SHORT).show()
                                                        return@IconButton
                                                    }
                                                    lastSaveClickMs = lastSaveClickMs + (key to now)
                                                    isSavingFile = true
                                                    try {
                                                        val res = MediaExportHelper.saveImageFileToGallery(context, file)
                                                        if (res.isSuccess) {
                                                            savedFilePaths = savedFilePaths + key
                                                            Toast.makeText(context, "Saved HD to Pictures/SuperMixedAI", Toast.LENGTH_SHORT).show()
                                                        } else {
                                                            Toast.makeText(context, "Save failed", Toast.LENGTH_SHORT).show()
                                                        }
                                                    } finally {
                                                        isSavingFile = false
                                                    }
                                                },
                                                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_save_gallery_button")
                                            ) {
                                                Icon(
                                                    imageVector = if (alreadySaved) Icons.Outlined.CheckCircle else Icons.Outlined.Download,
                                                    contentDescription = if (alreadySaved) "Saved to Gallery" else "Download HD",
                                                    tint = if (alreadySaved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                        }
                                    }
                                    carbonController?.let { ctrl ->
                                        CarbonImageQaAndHandoffStrip(
                                            qa = carbonState.latestQaByJobId[job.id],
                                            exactText = carbonState.exactText,
                                            onApplyCanvasTextOverlay = { txt -> ctrl.applyCanvasTextOverlay(job, txt) },
                                            onSaveSubjectSheet = { ctrl.saveAsSubjectSheet(job) },
                                            onAnimateInVideoStudio = {
                                                val (handoffPrompt, handoffPath) = ctrl.buildL7VideoHandoff(job)
                                                onAnimateInVideoStudio(handoffPrompt, handoffPath.ifBlank { file.absolutePath })
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(job.prompt, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val imgErr = job.errorMessage ?: "Image generation failed."
                                Text(
                                    text = imgErr,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                com.example.ui.components.CopyErrorLogButton(
                                    screenTag = "ImageStudio",
                                    module = "LUMINA_APEX_X",
                                    summary = "$imgErr (prompt=${job.prompt.take(120)})",
                                    providerOrModel = job.modelUsed.ifBlank { null },
                                    testTag = "image_copy_error_log_button"
                                )
                            }
                        }
                    }
                }
            }
        }

        carbonController?.let { ctrl ->
            CarbonImageRoutingBar(
                selectedMode = carbonState.routingMode,
                providersSnapshot = carbonState.providersSnapshot,
                onSelectMode = ctrl::selectRoutingMode
            )
            CarbonImageDirectorOptionsCard(
                resolutionTier = carbonState.resolutionTier,
                outputFormat = carbonState.outputFormat,
                transparentBg = carbonState.transparentBg,
                numberOfImages = carbonState.numberOfImages,
                exactText = carbonState.exactText,
                onResolutionChange = ctrl::setResolutionTier,
                onFormatChange = ctrl::setOutputFormat,
                onTransparentChange = ctrl::setTransparentBg,
                onCountChange = ctrl::setNumberOfImages,
                onExactTextChange = ctrl::setExactText
            )
            CarbonImageReferenceTray(
                references = carbonState.references,
                onCycleRole = ctrl::cycleReferenceRole,
                onRemove = ctrl::removeReference
            )
        }

        // Image Model Selector (Distinct Real Backends + Parallel 4x Comparison)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ImageProviderRouter.SELECTABLE_OPTIONS.forEach { option ->
                FilterChip(
                    selected = selectedModelId == option.id,
                    onClick = {
                        selectedModelId = option.id
                        studioPrefs.edit().putString("last_selected_model_id", option.id).apply()
                    },
                    label = { Text(option.displayLabel, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("image_model_${option.tagSuffix}")
                )
            }
        }

        // Aspect Ratio & Style Preset chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ImageAspectRatio.entries.forEach { ratio ->
                FilterChip(
                    selected = aspectRatio == ratio,
                    onClick = {
                        aspectRatio = ratio
                        studioPrefs.edit().putString("last_aspect_ratio", ratio.label).apply()
                    },
                    label = { Text(ratio.label, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.minimumInteractiveComponentSize()
                )
            }
            ImageStylePreset.entries.forEach { preset ->
                FilterChip(
                    selected = stylePreset == preset,
                    onClick = {
                        val next = if (stylePreset == preset && preset != ImageStylePreset.AUTO) {
                            ImageStylePreset.AUTO
                        } else {
                            preset
                        }
                        stylePreset = next
                        studioPrefs.edit().putString("last_style_preset", next.name).apply()
                    },
                    label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.minimumInteractiveComponentSize()
                )
            }
        }

        if (referencePath != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(999.dp)) {
                    Text(
                        "Reference image attached",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                TextButton(onClick = { referencePath = null }) { Text("Remove") }
            }
        }

        // Pill Composer
        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(28.dp))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    IconButton(
                        onClick = { refPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = "Attach reference image")
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp, max = 140.dp)
                            .padding(vertical = 12.dp, horizontal = 4.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (prompt.isEmpty()) {
                            Text(
                                "Describe any image (EN / BN / HI)...",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        BasicTextField(
                            value = prompt,
                            onValueChange = { prompt = it },
                            textStyle = TextStyle(color = MaterialTheme.colorScheme.onBackground, fontSize = 16.sp),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth().testTag("image_prompt_input")
                        )
                    }
                    MagicEnhanceButton(
                        currentPrompt = prompt,
                        mode = EnhancerMode.IMAGE,
                        onEnhanced = { prompt = it },
                        testTag = "image_magic_enhance"
                    )
                    VoiceInputButton(
                        onTranscript = { spoken -> prompt = if (prompt.isBlank()) spoken else "$prompt $spoken" },
                        testTag = "image_mic_button"
                    )
                    IconButton(
                        onClick = { submitImageJob() },
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = if (prompt.isNotBlank()) MaterialTheme.colorScheme.primary else Color.Transparent,
                            contentColor = if (prompt.isNotBlank()) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("image_generate_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Generate image")
                    }
                }
            }
        }
    }

    viewerJob?.let { job ->
        FullScreenImageViewerDialog(
            job = job,
            onDismiss = { viewerJob = null },
            onEditRegenerate = { editPrompt, path ->
                prompt = editPrompt
                referencePath = path
                viewerJob = null
            },
            onSuperEnhanceRegenerate = { upgradedPrompt, refPath ->
                viewerJob = null
                submitImageJob(overridePrompt = upgradedPrompt, overrideRefPath = refPath)
            }
        )
    }

    carbonState.pendingPaidApproval?.let { pending ->
        CarbonImageCostApprovalDialog(
            pending = pending,
            onConfirm = { cap ->
                carbonController?.approvePaidAndExecute(aspectRatio.label, cap)
            },
            onCancel = { carbonController?.dismissPaidApproval() }
        )
    }

    if (showCarbonProjectsSheet) {
        CarbonImageProjectsSheet(
            projects = carbonProjects,
            subjects = carbonSubjects,
            onAttachSubject = { sheet -> carbonController?.attachSubjectSheetAsReference(sheet) },
            onDeleteProject = { id -> carbonController?.repository?.projectStore?.deleteProject(id) },
            onDismiss = { showCarbonProjectsSheet = false }
        )
    }
}

@Composable
private fun FullScreenImageViewerDialog(
    job: MediaJobEntity,
    onDismiss: () -> Unit,
    onEditRegenerate: (String, String?) -> Unit,
    onSuperEnhanceRegenerate: (String, String?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val file = remember(job.outputFilePath) { job.outputFilePath?.let { File(it) } }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var markupMode by remember { mutableStateOf(false) }
    var showCropBar by remember { mutableStateOf(false) }
    var isAuditing by remember { mutableStateOf(false) }
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var currentStroke by remember { mutableStateOf<List<Offset>>(emptyList()) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(modifier = Modifier.fillMaxSize().background(Color.White)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close viewer")
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (markupMode) "Markup Mode" else LuminaApexXEngine.DISPLAY_NAME,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (job.modelUsed.isNotBlank() && !markupMode) {
                        Text(
                            text = job.modelUsed,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (markupMode && strokes.isNotEmpty()) {
                    IconButton(
                        onClick = { strokes.removeAt(strokes.lastIndex) },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo stroke")
                    }
                } else {
                    Spacer(Modifier.size(48.dp))
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFFF8F9FA))
                    .pointerInput(markupMode) {
                        if (!markupMode) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 4f)
                                offset = if (scale > 1f) offset + pan else Offset.Zero
                            }
                        } else {
                            detectDragGestures(
                                onDragStart = { start -> currentStroke = listOf(start) },
                                onDrag = { change, _ ->
                                    change.consume()
                                    currentStroke = currentStroke + change.position
                                },
                                onDragEnd = {
                                    if (currentStroke.size > 1) strokes.add(currentStroke)
                                    currentStroke = emptyList()
                                }
                            )
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (file != null && file.exists()) {
                    SubcomposeAsyncImage(
                        model = file,
                        contentDescription = job.prompt,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            }
                    )
                }
                if (strokes.isNotEmpty() || currentStroke.isNotEmpty()) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val allStrokes = if (currentStroke.isNotEmpty()) strokes + listOf(currentStroke) else strokes
                        allStrokes.forEach { pts ->
                            if (pts.size < 2) return@forEach
                            val p = Path().apply {
                                moveTo(pts.first().x, pts.first().y)
                                pts.drop(1).forEach { lineTo(it.x, it.y) }
                            }
                            drawPath(
                                path = p,
                                color = Color(0xFFFF1744),
                                style = Stroke(width = 8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                        }
                    }
                }
            }

            // Stage 3: 1-Tap "Enhance with Deep Think" pill
            if (file != null && file.exists() && !markupMode) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = !isAuditing) {
                                isAuditing = true
                                scope.launch {
                                    val critique = VisionQualityRefiner(context).critiqueAndUpgrade(file, job.prompt)
                                    isAuditing = false
                                    Toast.makeText(
                                        context,
                                        "Audited via ${critique.auditorUsed}: enhancing...",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    onSuperEnhanceRegenerate(critique.upgradedPrompt, file.absolutePath)
                                }
                            }
                            .minimumInteractiveComponentSize()
                            .testTag("lumina_enhance_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isAuditing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Text(
                                text = if (isAuditing) "Auditing image quality..." else "Enhance with Deep Think",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            if (showCropBar && file != null && file.exists()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                ) {
                    listOf("1:1" to 1f, "16:9" to (16f / 9f), "9:16" to (9f / 16f), "4:5" to 0.8f).forEach { (label, ratio) ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                val cropped = cropBitmapToRatio(file, ratio)
                                if (cropped != null) {
                                    val res = MediaExportHelper.saveBitmapToGallery(context, cropped, "SuperMixed_Crop")
                                    cropped.recycle()
                                    Toast.makeText(
                                        context,
                                        if (res.isSuccess) "Saved $label crop to Pictures/SuperMixedAI" else "Crop save failed",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                showCropBar = false
                            },
                            label = { Text(label) }
                        )
                    }
                }
            }

            Surface(
                color = Color.White,
                modifier = Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    val viewerSavedPaths = remember { mutableStateOf(setOf<String>()) }
                    val viewerLastSaveMs = remember { mutableStateOf(0L) }
                    val viewerIsSaving = remember { mutableStateOf(false) }
                    ViewerActionItem(Icons.Outlined.Download, "Download") {
                        if (file != null && file.exists() && !viewerIsSaving.value) {
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - viewerLastSaveMs.value < 1_500L) return@ViewerActionItem
                            val key = file.absolutePath
                            val hasMarkup = strokes.isNotEmpty()
                            if (!hasMarkup && key in viewerSavedPaths.value) {
                                Toast.makeText(context, "Already saved to Pictures/SuperMixedAI", Toast.LENGTH_SHORT).show()
                                return@ViewerActionItem
                            }
                            viewerLastSaveMs.value = now
                            viewerIsSaving.value = true
                            try {
                                val res = if (hasMarkup) {
                                    val painted = flattenMarkupToBitmap(file, strokes)
                                    if (painted != null) {
                                        val r = MediaExportHelper.saveBitmapToGallery(context, painted, "SuperMixed_Markup")
                                        painted.recycle()
                                        r
                                    } else MediaExportHelper.saveImageFileToGallery(context, file)
                                } else {
                                    MediaExportHelper.saveImageFileToGallery(context, file)
                                }
                                if (res.isSuccess) {
                                    if (!hasMarkup) {
                                        viewerSavedPaths.value = viewerSavedPaths.value + key
                                    }
                                    Toast.makeText(context, "Saved HD to Pictures/SuperMixedAI", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "Save failed", Toast.LENGTH_SHORT).show()
                                }
                            } finally {
                                viewerIsSaving.value = false
                            }
                        }
                    }
                    ViewerActionItem(Icons.Outlined.Share, "Share") {
                        if (file != null && file.exists()) {
                            val (mime, _) = MediaExportHelper.detectImageMimeAndExtension(file)
                            MediaExportHelper.shareFile(context, file, mime, "Share AI Image")
                        }
                    }
                    ViewerActionItem(Icons.Outlined.Edit, "Edit") {
                        onEditRegenerate(job.prompt, file?.absolutePath)
                    }
                    ViewerActionItem(Icons.Outlined.Brush, if (markupMode) "Done" else "Markup") {
                        markupMode = !markupMode
                    }
                    ViewerActionItem(Icons.Outlined.Crop, "Resize") {
                        showCropBar = !showCropBar
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerActionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(20.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun cropBitmapToRatio(file: File, targetRatio: Float): Bitmap? = runCatching {
    val src = BitmapFactory.decodeFile(file.absolutePath) ?: return null
    val srcRatio = src.width.toFloat() / src.height.toFloat()
    val cropW: Int
    val cropH: Int
    if (srcRatio > targetRatio) {
        cropH = src.height
        cropW = (cropH * targetRatio).toInt().coerceIn(1, src.width)
    } else {
        cropW = src.width
        cropH = (cropW / targetRatio).toInt().coerceIn(1, src.height)
    }
    val x = (src.width - cropW) / 2
    val y = (src.height - cropH) / 2
    val out = Bitmap.createBitmap(src, x, y, cropW, cropH)
    if (out !== src) src.recycle()
    out
}.getOrNull()

private fun flattenMarkupToBitmap(file: File, strokes: List<List<Offset>>): Bitmap? = runCatching {
    val src = BitmapFactory.decodeFile(file.absolutePath)?.copy(Bitmap.Config.ARGB_8888, true) ?: return null
    val canvas = AndroidCanvas(src)
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.parseColor("#FF1744")
        style = AndroidPaint.Style.STROKE
        strokeWidth = (src.width.coerceAtLeast(src.height) / 140f).coerceAtLeast(5f)
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    val maxX = strokes.flatten().maxOfOrNull { it.x }?.coerceAtLeast(1f) ?: 1f
    val maxY = strokes.flatten().maxOfOrNull { it.y }?.coerceAtLeast(1f) ?: 1f
    val sx = src.width / maxOf(maxX, src.width.toFloat())
    val sy = src.height / maxOf(maxY, src.height.toFloat())
    strokes.forEach { pts ->
        if (pts.size < 2) return@forEach
        val path = AndroidPath().apply {
            moveTo(pts.first().x * sx, pts.first().y * sy)
            pts.drop(1).forEach { lineTo(it.x * sx, it.y * sy) }
        }
        canvas.drawPath(path, paint)
    }
    src
}.getOrNull()
