package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.os.Build
import android.widget.Toast
import androidx.compose.ui.res.stringResource
import com.example.R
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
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
import com.example.di.AppContainer
import com.example.fusion.CarbonThinkingTier
import com.example.media.ImageAspectRatio
import com.example.media.ImageStylePreset
import com.example.media.LuminaImageWorker
import com.example.media.MediaExportHelper
import androidx.compose.foundation.horizontalScroll
import com.example.multimodal.image.CarbonImageQaReport
import com.example.multimodal.image.CarbonImageReferenceRole
import com.example.multimodal.image.CarbonImageRepository
import com.example.multimodal.image.CarbonImageRoutingMode
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.image.LuminaApexXEngine
import com.example.multimodal.image.VisionQualityRefiner
import com.example.multimodal.image.VisualThinkingMode
import com.example.ui.components.BeforeAfterWipeDialog
import com.example.ui.components.BokehRelightDialog
import com.example.ui.components.BrandHexColorPickerDialog
import com.example.ui.components.CarbonImageCostApprovalDialog
import com.example.ui.components.CarbonImageProjectsSheet
import com.example.ui.components.CarbonImageQaAndHandoffStrip
import com.example.ui.components.CarbonImageReferenceTray
import com.example.ui.components.CinematicGenerationLoaderCard
import com.example.ui.components.CustomImageExportDialog
import com.example.ui.components.EnhancerMode
import com.example.ui.components.IMAGE_STARTERS
import com.example.ui.components.MagicEnhanceButton
import com.example.ui.components.MaskPainterSheet
import com.example.ui.components.OutpaintDialog
import com.example.ui.components.PosterTypographyEditorDialog
import com.example.ui.components.ProTuningBottomSheet
import com.example.ui.components.SemanticVaultSearchDialog
import com.example.ui.components.SharedPresetPacksDialog
import com.example.ui.components.StarterTemplateGrid
import com.example.ui.components.StructuredPromptBuilderSheet
import com.example.ui.components.UnifiedSixSlotModelSelector
import com.example.ui.components.VisionQaInspectorDialog
import com.example.ui.components.VoiceInputButton
import com.example.ui.state.CarbonImageController
import com.example.ui.state.CarbonImageUiState
import com.sandyos.studio.core.AspectRatioPreset
import com.sandyos.studio.core.CharacterDNA
import com.sandyos.studio.core.ChronosEs3VfxRenderer
import com.sandyos.studio.core.CloudflareNeuronBudgetGuard
import com.sandyos.studio.core.DepthEstimator
import com.sandyos.studio.core.OfflineShadowCinemaEngine
import com.sandyos.studio.core.RenderMode
import com.sandyos.studio.core.StudioHandoffPayload
import com.sandyos.studio.core.UnifiedStudioSessionBus
import com.sandyos.studio.ui.CloudGpuClimaxGuideDialog
import com.sandyos.studio.ui.NeuronBudgetMeterBar
import com.sandyos.studio.ui.ThreePathModeSelector
import com.sandyos.studio.ui.UnifiedVfxAndDepthSheet
import com.sandyos.studio.ui.VideoFrameScrubberDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val ASPECT_AUTO = "AUTO"
private val IMAGE_RESOLUTION_TIERS = listOf("1K", "2K", "4K")
private val IMAGE_OUTPUT_FORMATS = listOf("png", "webp", "jpeg", "svg")
private val IMAGE_BATCH_COUNTS = listOf(1, 2, 4)

private fun resolveAutoImageAspectRatio(promptText: String): ImageAspectRatio {
    val lower = promptText.lowercase()
    return when {
        listOf("wallpaper landscape", "landscape", "panorama", "widescreen", "cinema", "banner", "youtube", "16:9")
            .any { it in lower } -> ImageAspectRatio.LANDSCAPE
        listOf("portrait", "vertical", "phone wallpaper", "reel", "story", "9:16", "tall")
            .any { it in lower } -> ImageAspectRatio.PORTRAIT
        listOf("instagram", "editorial", "magazine", "4:5", "poster")
            .any { it in lower } -> ImageAspectRatio.FOUR_FIVE
        listOf("4:3", "classic photo", "presentation").any { it in lower } -> ImageAspectRatio.FOUR_THREE
        else -> ImageAspectRatio.SQUARE
    }
}

/**
 * Mode 2: LUMINA APEX-X + Carbon Fusion Image Intelligence Studio.
 * Clean canvas with Zero-Friction Auto-Inbuilt Best Mode (L1-L7 auto-scaled internally),
 * $0.00 Cloudflare Workers AI FLUX default routing, and a single Image Settings bottom sheet.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ImageStudioScreen(
    mediaJobDao: MediaJobDao,
    carbonImageRepository: CarbonImageRepository? = null,
    initialPrompt: String? = null,
    onConsumeInitialPrompt: () -> Unit = {},
    initialHandoffPayload: StudioHandoffPayload? = null,
    onConsumeHandoffPayload: () -> Unit = {},
    resetTrigger: Int = 0,
    isSignedInWithGoogle: Boolean = false,
    hasGatewayCredential: Boolean? = null,
    hasByokImageKey: Boolean? = null,
    isFirebaseReady: Boolean = false,
    isAuthBusy: Boolean = false,
    onSignInWithGoogle: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onAnimateInVideoStudio: (prompt: String, imagePath: String) -> Unit = { _, _ -> },
    onAnimateInVideoStudioWithPayload: ((StudioHandoffPayload) -> Unit)? = null,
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
        carbonController?.syncLiveQuota()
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
    var showImageSettingsSheet by remember { mutableStateOf(false) }
    var showUnifiedVfxSheet by remember { mutableStateOf(false) }
    var showCloudGuideDialog by remember { mutableStateOf(false) }
    var showBrandHexDialog by remember { mutableStateOf(false) }
    var showStructuredPromptSheet by remember { mutableStateOf(false) }
    var showProTuningSheet by remember { mutableStateOf(false) }
    var showSemanticSearchDialog by remember { mutableStateOf(false) }
    var semanticQuery by remember { mutableStateOf("") }
    var showPresetPacksDialog by remember { mutableStateOf(false) }
    var maskPaintJob by remember { mutableStateOf<MediaJobEntity?>(null) }
    var outpaintJob by remember { mutableStateOf<MediaJobEntity?>(null) }
    var bokehRelightJob by remember { mutableStateOf<MediaJobEntity?>(null) }
    var posterTypographyJob by remember { mutableStateOf<MediaJobEntity?>(null) }
    var wipeComparePair by remember { mutableStateOf<Pair<File, File>?>(null) }
    var customExportFile by remember { mutableStateOf<File?>(null) }
    var qaInspectorPair by remember { mutableStateOf<Pair<MediaJobEntity, CarbonImageQaReport>?>(null) }
    var scrubberClipUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var compareCandidatesJobId by remember { mutableStateOf<String?>(null) }

    val sharedRenderMode by UnifiedStudioSessionBus.sharedRenderMode.collectAsStateWithLifecycle()
    val sharedVfxConfig by UnifiedStudioSessionBus.sharedVfxConfig.collectAsStateWithLifecycle()
    val pinnedCharacters by UnifiedStudioSessionBus.pinnedCharacters.collectAsStateWithLifecycle()

    val studioPrefs = remember(context) {
        context.getSharedPreferences("lumina_studio_prefs", android.content.Context.MODE_PRIVATE)
    }
    var prompt by remember { mutableStateOf("") }
    var referencePath by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(initialPrompt) {
        if (!initialPrompt.isNullOrBlank()) {
            prompt = initialPrompt
            onConsumeInitialPrompt()
        }
    }
    LaunchedEffect(initialHandoffPayload) {
        val payload = initialHandoffPayload ?: return@LaunchedEffect
        if (payload.prompt.isNotBlank()) prompt = payload.prompt
        if (!payload.imagePath.isNullOrBlank()) {
            referencePath = payload.imagePath
            val refFile = File(payload.imagePath)
            if (refFile.exists()) {
                carbonController?.addReferenceFromUri(android.net.Uri.fromFile(refFile), CarbonImageReferenceRole.SUBJECT)
            }
        }
        UnifiedStudioSessionBus.updateVfxConfig(payload.vfxConfig)
        UnifiedStudioSessionBus.updateRenderMode(payload.renderMode)
        payload.characterSheets.forEach { UnifiedStudioSessionBus.pinCharacter(it) }
        onConsumeHandoffPayload()
    }
    LaunchedEffect(resetTrigger) {
        if (resetTrigger > 0) {
            prompt = ""
            referencePath = null
            carbonController?.resetDraftSession()
        }
    }

    var aspectSelection by remember(studioPrefs) {
        val saved = studioPrefs.getString("last_aspect_ratio", null)
        val valid = saved == ASPECT_AUTO || ImageAspectRatio.entries.any { it.label == saved }
        mutableStateOf(if (valid && saved != null) saved else ASPECT_AUTO)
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
    var selectedPowerTierWire by remember(studioPrefs) {
        mutableStateOf(studioPrefs.getString("selected_power_tier", "AUTO") ?: "AUTO")
    }

    // SYS-02: Auto-save Image Studio draft on changes and every 15 seconds
    LaunchedEffect(
        prompt,
        aspectSelection,
        stylePreset,
        selectedModelId,
        carbonState.brandHexColors,
        carbonState.structuredPrompt,
        carbonState.proTuning
    ) {
        if (prompt.isNotBlank() || carbonState.brandHexColors.isNotEmpty() || !carbonState.structuredPrompt.isEmpty) {
            delay(1500L)
            carbonController?.saveDraftSnapshot(prompt, aspectSelection, stylePreset.name, selectedModelId)
        }
    }
    LaunchedEffect(carbonController) {
        while (isActive) {
            delay(15_000L)
            if (prompt.isNotBlank()) {
                carbonController?.saveDraftSnapshot(prompt, aspectSelection, stylePreset.name, selectedModelId)
            }
        }
    }

    val resolvedGatewayReady = hasGatewayCredential ?: (
        isSignedInWithGoogle || runCatching {
            AppContainer.getInstance(context).smartGatewayAdapter.hasAnyGatewayCredential()
        }.getOrDefault(false)
    )
    val resolvedByokReady = hasByokImageKey ?: runCatching {
        AppContainer.getInstance(context).credentialStore.let { store ->
            store.hasPaidGeminiBillingKey() ||
                (!store.getCloudflareAccountId().isNullOrBlank() && !store.getCloudflareAiToken().isNullOrBlank()) ||
                !store.getPollinationsApiKey().isNullOrBlank()
        }
    }.getOrDefault(false)
    val configuredGatewayPaidProviders = remember(carbonState.providersSnapshot) {
        carbonState.providersSnapshot?.providers.orEmpty().filter { !it.isTier0Free && it.configured }
    }
    val showSignInCta = !resolvedGatewayReady && !resolvedByokReady &&
        configuredGatewayPaidProviders.isEmpty() && carbonImageRepository == null

    // Prevent stale unconfigured BYOK selection from locking user into a failing path
    LaunchedEffect(resolvedByokReady, configuredGatewayPaidProviders) {
        if (selectedModelId == ImageProviderRouter.GEMINI_BYOK_MODEL_SELECTION && !resolvedByokReady) {
            selectedModelId = ImageProviderRouter.LUMINA_MODEL_AUTO
            studioPrefs.edit().putString("last_selected_model_id", selectedModelId).apply()
        }
    }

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

    val videoStillExtractorPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scrubberClipUri = uri
        }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun resolveActiveAspect(promptText: String): ImageAspectRatio =
        if (aspectSelection == ASPECT_AUTO) {
            resolveAutoImageAspectRatio(promptText)
        } else {
            ImageAspectRatio.entries.firstOrNull { it.label == aspectSelection } ?: ImageAspectRatio.SQUARE
        }

    fun submitImageJob(overridePrompt: String? = null, overrideRefPath: String? = null) {
        val clean = (overridePrompt ?: prompt).trim()
        if (clean.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!granted) notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val activeRefPath = overrideRefPath ?: referencePath
        val effectiveAspect = resolveActiveAspect(clean)
        val activeStyleLabel = if (stylePreset == ImageStylePreset.AUTO) "" else stylePreset.label
        val promptWithStyle = if (stylePreset.promptSuffix.isNotBlank() && overridePrompt == null) {
            "$clean, ${stylePreset.promptSuffix}"
        } else {
            clean
        }
        val autoTier = if (selectedPowerTierWire == "AUTO") {
            CarbonThinkingTier.resolveAutoTier(
                prompt = clean,
                hasReferences = !activeRefPath.isNullOrBlank() || carbonState.references.isNotEmpty(),
                exactText = carbonState.exactText.ifBlank { null }
            )
        } else {
            CarbonThinkingTier.fromWire(selectedPowerTierWire)
        }
        val chosenLevel = autoTier.toThinkingLevelOption()
        val chosenModel = selectedModelId

        // Path 2: Offline Vector Shadow-Puppet ($0.00 Unlimited, 0 Neurons)
        if (sharedRenderMode == RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR && overridePrompt == null) {
            val jobId = UUID.randomUUID().toString()
            val aspectPreset = when (effectiveAspect) {
                ImageAspectRatio.LANDSCAPE -> AspectRatioPreset.RATIO_16_9
                ImageAspectRatio.PORTRAIT -> AspectRatioPreset.RATIO_9_16
                else -> AspectRatioPreset.RATIO_1_1
            }
            prompt = ""
            referencePath = null
            scope.launch(Dispatchers.IO) {
                mediaJobDao.upsertJob(
                    MediaJobEntity(
                        id = jobId,
                        mediaType = "IMAGE",
                        engineMode = LuminaApexXEngine.ENGINE_ID,
                        prompt = clean,
                        stylePreset = activeStyleLabel,
                        aspectRatio = effectiveAspect.label,
                        status = "GENERATING_FRAMES",
                        statusMessage = "Offline Shadow Puppet ES3 synthesis ($0.00)...",
                        progressPercent = 45,
                        modelUsed = "Path 2 • Shadow Puppet ($0.00)",
                        createdAtEpochMs = System.currentTimeMillis()
                    )
                )
                val outImg = File(MediaExportHelper.imagesDir(context), "shadow_still_$jobId.png")
                val outDepth = File(File(context.filesDir, "depth_cache").apply { mkdirs() }, "shadow_depth_$jobId.png")
                val es3 = ChronosEs3VfxRenderer()
                val res = runCatching {
                    OfflineShadowCinemaEngine.renderStillToFiles(
                        prompt = promptWithStyle,
                        aspect = aspectPreset,
                        vfxConfig = sharedVfxConfig,
                        outputImageFile = outImg,
                        outputDepthFile = outDepth,
                        renderer = es3,
                        seed = System.currentTimeMillis(),
                        eyeColorHex = pinnedCharacters.firstOrNull()?.emissiveEyeColorHex
                    )
                }.also {
                    es3.release()
                }
                res.onSuccess { (imgFile, _) ->
                    mediaJobDao.markCompleted(
                        id = jobId,
                        outputPath = imgFile.absolutePath,
                        thumbnailPath = imgFile.absolutePath,
                        modelUsed = "Path 2 • Shadow Puppet + ES3 ($0.00)",
                        message = "Rendered 6-layer shadow scene + depth map locally (0 Neurons spent)"
                    )
                }.onFailure { err ->
                    mediaJobDao.markFailed(jobId, "Failed", err.localizedMessage ?: "Offline shadow synthesis failed.")
                }
            }
            return
        }

        // Path 3: Cloud GPU Climax Frame Scrubber -> Depth-Graded Master Still
        if (sharedRenderMode == RenderMode.CLOUD_GPU_CLIP_HYBRID && overridePrompt == null) {
            videoStillExtractorPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            return
        }

        // Record Neuron estimate locally on Path 1 Cloudflare requests
        val neuronModelId = when (chosenModel) {
            ImageProviderRouter.LUMINA_MODEL_AUTO,
            ImageProviderRouter.CF_FLUX_SCHNELL -> "@cf/black-forest-labs/flux-1-schnell"
            ImageProviderRouter.CF_FLUX_KLEIN -> "@cf/black-forest-labs/flux-2-klein-4b"
            ImageProviderRouter.CF_LUCID_ORIGIN -> "@cf/leonardo/lucid-origin"
            else -> chosenModel
        }
        val estimatedN = CloudflareNeuronBudgetGuard.evaluateRequest(
            context = context,
            modelId = neuronModelId,
            sceneCount = carbonState.numberOfImages.coerceIn(1, 4),
            width = effectiveAspect.width,
            height = effectiveAspect.height,
            hasReferenceImage = !activeRefPath.isNullOrBlank() || carbonState.references.isNotEmpty()
        )
        if (neuronModelId.startsWith("@cf/") || carbonState.routingMode.wireName.startsWith("cf_") || carbonState.routingMode == CarbonImageRoutingMode.AUTO) {
            CloudflareNeuronBudgetGuard.recordUsage(context, estimatedN.estimatedNeurons)
        }

        val ctrl = carbonController
        val useGatewayCarbonPath = overridePrompt == null &&
            ctrl != null &&
            chosenModel != ImageProviderRouter.LUMINA_MODEL_PARALLEL_COMPARE &&
            chosenModel != ImageProviderRouter.GEMINI_BYOK_MODEL_SELECTION &&
            !chosenModel.startsWith("@cf/")

        if (useGatewayCarbonPath) {
            ctrl.submitCarbonGenerate(
                prompt = promptWithStyle,
                aspectRatio = effectiveAspect.label,
                onSubmittedClearInput = {
                    prompt = ""
                    referencePath = null
                },
                onFallbackLocalWorker = { fbPrompt, fbRef ->
                    val batchCount = carbonState.numberOfImages.coerceIn(1, 4)
                    val nowMs = System.currentTimeMillis()
                    prompt = ""
                    referencePath = null
                    scope.launch(Dispatchers.IO) {
                        repeat(batchCount) { idx ->
                            val entity = MediaJobEntity(
                                id = UUID.randomUUID().toString(),
                                mediaType = "IMAGE",
                                engineMode = LuminaApexXEngine.ENGINE_ID,
                                prompt = fbPrompt,
                                stylePreset = activeStyleLabel,
                                aspectRatio = effectiveAspect.label,
                                status = "DEEP_THINKING",
                                statusMessage = "Lumina Deep Thinking...",
                                progressPercent = 5,
                                referenceImagePath = fbRef ?: activeRefPath,
                                modelUsed = ImageProviderRouter.formatBackendModelBadge(chosenModel),
                                createdAtEpochMs = nowMs + idx
                            )
                            mediaJobDao.upsertJob(entity)
                            LuminaImageWorker.enqueue(
                                context = context,
                                jobId = entity.id,
                                thinkingLevel = chosenLevel,
                                selectedModelId = chosenModel,
                                carbonThinkingTier = autoTier,
                                resolutionTier = carbonState.resolutionTier,
                                outputFormat = carbonState.outputFormat,
                                transparentBg = carbonState.transparentBg,
                                exactText = carbonState.exactText.ifBlank { null },
                                enableCompareTwoEngines = carbonState.enableCompareTwoEngines,
                                studioPolishEnabled = carbonState.studioPolishOverride
                            )
                        }
                    }
                }
            )
            return
        }

        val effectiveCompareMode = carbonState.enableCompareTwoEngines ||
            chosenModel == ImageProviderRouter.LUMINA_MODEL_PARALLEL_COMPARE
        val queuedTargets = if (overridePrompt == null && chosenModel == ImageProviderRouter.LUMINA_MODEL_PARALLEL_COMPARE) {
            ImageProviderRouter.DEFAULT_PARALLEL_MODELS
        } else {
            val repeatCount = if (overridePrompt == null) carbonState.numberOfImages.coerceIn(1, 4) else 1
            List(repeatCount) { chosenModel }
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
                aspectRatio = effectiveAspect.label,
                status = "DEEP_THINKING",
                statusMessage = if (effectiveCompareMode) {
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
                    carbonThinkingTier = autoTier,
                    resolutionTier = carbonState.resolutionTier,
                    outputFormat = carbonState.outputFormat,
                    transparentBg = carbonState.transparentBg,
                    exactText = carbonState.exactText.ifBlank { null },
                    enableCompareTwoEngines = effectiveCompareMode,
                    studioPolishEnabled = carbonState.studioPolishOverride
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
        // Single Slim Top Header: Title + compact active pill + Projects + Image Settings button
        val headerAspectLabel = if (aspectSelection == ASPECT_AUTO) "Auto" else aspectSelection
        val latestCompletedModel = remember(jobs) {
            jobs.firstOrNull { it.status == "COMPLETED" && it.modelUsed.isNotBlank() }?.modelUsed
        }
        val headerEngineShort = when {
            !latestCompletedModel.isNullOrBlank() -> latestCompletedModel
            carbonState.enableCompareTwoEngines -> "Compare 2x • $headerAspectLabel"
            selectedModelId == ImageProviderRouter.LUMINA_MODEL_AUTO -> "Single-Best • $headerAspectLabel"
            else -> "${ImageProviderRouter.displayOptionLabel(selectedModelId)} • $headerAspectLabel"
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = LuminaApexXEngine.DISPLAY_NAME,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.testTag("image_active_status_pill")
                ) {
                    Text(
                        text = headerEngineShort,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(999.dp),
                    onClick = { showCarbonProjectsSheet = true },
                    modifier = Modifier
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
                        .minimumInteractiveComponentSize()
                        .testTag("carbon_image_projects_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FolderCopy,
                            contentDescription = "Projects",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Projects (${carbonProjects.size})",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                IconButton(
                    onClick = { showImageSettingsSheet = true },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("image_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = "Image Settings",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        val neuronModelForBadge = when (selectedModelId) {
            ImageProviderRouter.CF_FLUX_KLEIN -> "@cf/black-forest-labs/flux-2-klein-4b"
            ImageProviderRouter.CF_LUCID_ORIGIN -> "@cf/leonardo/lucid-origin"
            else -> "@cf/black-forest-labs/flux-1-schnell"
        }
        val imageNeuronEstimate = remember(jobs.size, selectedModelId, carbonState.numberOfImages, carbonState.references.size) {
            CloudflareNeuronBudgetGuard.evaluateRequest(
                context = context,
                modelId = neuronModelForBadge,
                sceneCount = carbonState.numberOfImages.coerceIn(1, 4),
                hasReferenceImage = carbonState.references.isNotEmpty()
            )
        }
        ThreePathModeSelector(
            activeMode = sharedRenderMode,
            vfxConfig = sharedVfxConfig,
            onSelectMode = { mode -> UnifiedStudioSessionBus.updateRenderMode(mode) },
            onOpenVfxAndDepthSheet = { showUnifiedVfxSheet = true },
            onOpenCloudGuide = { showCloudGuideDialog = true },
            pinnedCharacters = pinnedCharacters,
            testTagPrefix = "image"
        )
        NeuronBudgetMeterBar(
            estimate = imageNeuronEstimate,
            activeRenderMode = sharedRenderMode,
            onSwitchToOfflinePath2 = { UnifiedStudioSessionBus.updateRenderMode(RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR) }
        )

        // Pro Tools Strip: Shared Preset Packs, Semantic Search, Brand Hex, Structured JSON, Pro Tuning
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("image_pro_tools_strip"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = false,
                onClick = { showPresetPacksDialog = true },
                label = { Text(stringResource(R.string.studio_preset_packs_title), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_preset_packs_chip")
            )
            FilterChip(
                selected = carbonState.semanticMatchingJobIds != null,
                onClick = { showSemanticSearchDialog = true },
                label = { Text(stringResource(R.string.image_semantic_search_title), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_semantic_search_chip")
            )
            if (carbonState.semanticMatchingJobIds != null) {
                FilterChip(
                    selected = true,
                    onClick = { carbonController?.applySemanticFilter(null) },
                    label = { Text("Clear Match", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.minimumInteractiveComponentSize().testTag("image_clear_semantic_filter")
                )
            }
            FilterChip(
                selected = carbonState.brandHexColors.isNotEmpty(),
                onClick = { showBrandHexDialog = true },
                label = {
                    val suffix = if (carbonState.brandHexColors.isNotEmpty()) " (${carbonState.brandHexColors.size})" else ""
                    Text("${stringResource(R.string.image_brand_hex_label)}$suffix", style = MaterialTheme.typography.labelSmall)
                },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_brand_hex_chip")
            )
            FilterChip(
                selected = !carbonState.structuredPrompt.isEmpty,
                onClick = { showStructuredPromptSheet = true },
                label = { Text(stringResource(R.string.image_structured_json_label), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_structured_json_chip")
            )
            FilterChip(
                selected = carbonState.proTuning.seedLocked || carbonState.proTuning.seed != null,
                onClick = { showProTuningSheet = true },
                label = { Text(stringResource(R.string.image_pro_tuning_label), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_pro_tuning_chip")
            )
        }

        // SYS-02: Resume saved studio draft banner
        carbonState.pendingDraftToResume?.let { draft ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("image_resume_draft_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.studio_resume_draft_banner),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = draft.prompt,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        onClick = {
                            carbonController?.consumePendingDraft()?.let { (restoredPrompt, cfg) ->
                                prompt = restoredPrompt
                                cfg?.optString("aspect_selection")?.takeIf { it.isNotBlank() }?.let { aspectSelection = it }
                                cfg?.optString("style_preset")?.takeIf { it.isNotBlank() }?.let { presetName ->
                                    stylePreset = ImageStylePreset.entries.firstOrNull { it.name == presetName } ?: stylePreset
                                }
                                cfg?.optString("selected_model_id")?.takeIf { it.isNotBlank() }?.let { selectedModelId = it }
                            }
                        },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("image_resume_draft_button")
                    ) {
                        Text(stringResource(R.string.studio_resume_draft_action))
                    }
                    TextButton(
                        onClick = { carbonController?.discardPendingDraft() },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("image_discard_draft_button")
                    ) {
                        Text(stringResource(R.string.studio_discard_draft_action))
                    }
                }
            }
        }

        // IMG-04: Translated Prompt Sent Banner for Bengali / Hindi / Indic inputs
        carbonState.latestTranslation?.takeIf { it.wasTranslated }?.let { tr ->
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("image_translated_prompt_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${stringResource(R.string.image_translated_prompt_prefix)} (${tr.sourceLanguage} -> EN) ${tr.translatedText}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { carbonController?.clearTranslationBanner() },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text(stringResource(R.string.image_neurons_exhausted_dismiss))
                    }
                }
            }
        }

        val workerQuotaBanner = remember(jobs) {
            jobs.firstOrNull {
                it.statusMessage.contains("00:00 UTC", ignoreCase = true) ||
                    it.statusMessage.contains("CLOUDFLARE_NEURONS_EXHAUSTED", ignoreCase = true)
            }?.statusMessage?.substringBefore(" • ")
        }
        val activeNeuronsBanner = carbonState.neuronsQuotaFallbackBanner ?: workerQuotaBanner
        var dismissedNeuronsBanner by remember(activeNeuronsBanner) { mutableStateOf(false) }
        if (!activeNeuronsBanner.isNullOrBlank() && !dismissedNeuronsBanner) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("image_neurons_exhausted_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = activeNeuronsBanner,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            dismissedNeuronsBanner = true
                            carbonController?.clearBanners()
                        },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text(stringResource(R.string.image_neurons_exhausted_dismiss))
                    }
                }
            }
        }

        if (!carbonState.statusBanner.isNullOrBlank()) {
            Text(
                text = carbonState.statusBanner.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            )
        }
        if (!carbonState.errorBanner.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("image_error_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = carbonState.errorBanner.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { carbonController?.clearBanners() },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text(stringResource(R.string.image_neurons_exhausted_dismiss))
                    }
                }
            }
        }

        val displayedJobs = remember(jobs, carbonState.semanticMatchingJobIds) {
            val filterIds = carbonState.semanticMatchingJobIds
            if (filterIds == null) jobs else jobs.filter { it.id in filterIds }
        }

        if (displayedJobs.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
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
                        modifier = Modifier.size(38.dp)
                    )
                    Text(
                        text = LuminaApexXEngine.DISPLAY_NAME,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Unified Parallel Multi-Engine Visual Fusion • $0.00 Auto",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    if (showSignInCta) {
                        ImageSignInCtaCard(
                            isFirebaseReady = isFirebaseReady,
                            isAuthBusy = isAuthBusy,
                            onSignInWithGoogle = {
                                if (isFirebaseReady && onSignInWithGoogle != null) {
                                    onSignInWithGoogle.invoke()
                                } else {
                                    onOpenSettings?.invoke()
                                }
                            },
                            onOpenSettings = onOpenSettings
                        )
                    }
                    StarterTemplateGrid(
                        templates = IMAGE_STARTERS,
                        onSelect = { starter -> prompt = starter },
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
                if (showSignInCta) {
                    item(key = "image_signin_cta_top") {
                        ImageSignInCtaCard(
                            isFirebaseReady = isFirebaseReady,
                            isAuthBusy = isAuthBusy,
                            onSignInWithGoogle = {
                                if (isFirebaseReady && onSignInWithGoogle != null) {
                                    onSignInWithGoogle.invoke()
                                } else {
                                    onOpenSettings?.invoke()
                                }
                            },
                            onOpenSettings = onOpenSettings
                        )
                    }
                }
                items(displayedJobs, key = { it.id }) { job ->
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
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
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
                                                                text = ImageProviderRouter.FREE_FALLBACK_TIER_LABEL,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                                if (isFreeFallback) {
                                                    Text(
                                                        text = ImageProviderRouter.FREE_FALLBACK_WARNING,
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
                                                        Toast.makeText(context, "Already saved to Pictures/Sandy", Toast.LENGTH_SHORT).show()
                                                        return@IconButton
                                                    }
                                                    lastSaveClickMs = lastSaveClickMs + (key to now)
                                                    isSavingFile = true
                                                    try {
                                                        val res = MediaExportHelper.saveImageFileToGallery(context, file)
                                                        if (res.isSuccess) {
                                                            savedFilePaths = savedFilePaths + key
                                                            Toast.makeText(context, "Saved HD to Pictures/Sandy", Toast.LENGTH_SHORT).show()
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
                                    val jobCandidates = carbonState.candidatesByJobId[job.id].orEmpty()
                                    if (jobCandidates.size > 1) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.Start
                                        ) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                shape = RoundedCornerShape(999.dp),
                                                onClick = { compareCandidatesJobId = job.id },
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("image_compare_candidates_pill")
                                            ) {
                                                Text(
                                                    text = "${jobCandidates.size} engines fused • Compare",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                                )
                                            }
                                        }
                                    }
                                    carbonController?.let { ctrl ->
                                        // IMG-02, 06, 07, 08, 09, 10, 15, 03 Pro Editing & Export Strip
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState())
                                                .testTag("image_card_pro_tools_${job.id}"),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            OutlinedButton(
                                                onClick = { maskPaintJob = job },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_mask_inpaint_btn")
                                            ) {
                                                Text(stringResource(R.string.image_tool_mask_inpaint), style = MaterialTheme.typography.labelSmall)
                                            }
                                            OutlinedButton(
                                                onClick = { outpaintJob = job },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_outpaint_btn")
                                            ) {
                                                Text(stringResource(R.string.image_tool_outpaint), style = MaterialTheme.typography.labelSmall)
                                            }
                                            OutlinedButton(
                                                onClick = { ctrl.runLocalCutout(job) },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_cutout_btn")
                                            ) {
                                                Text(stringResource(R.string.image_tool_cutout), style = MaterialTheme.typography.labelSmall)
                                            }
                                            OutlinedButton(
                                                onClick = { bokehRelightJob = job },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_bokeh_relight_btn")
                                            ) {
                                                Text(stringResource(R.string.image_tool_bokeh_relight), style = MaterialTheme.typography.labelSmall)
                                            }
                                            OutlinedButton(
                                                onClick = { ctrl.runLocalSuperResolution(job, 2) },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_upscale_2x_btn")
                                            ) {
                                                Text(stringResource(R.string.image_tool_upscale_2x), style = MaterialTheme.typography.labelSmall)
                                            }
                                            OutlinedButton(
                                                onClick = { ctrl.runLocalSuperResolution(job, 4) },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_upscale_4x_btn")
                                            ) {
                                                Text(stringResource(R.string.image_tool_upscale_4x), style = MaterialTheme.typography.labelSmall)
                                            }
                                            OutlinedButton(
                                                onClick = { posterTypographyJob = job },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_poster_text_btn")
                                            ) {
                                                Text(stringResource(R.string.image_tool_poster_text), style = MaterialTheme.typography.labelSmall)
                                            }
                                            val beforeCandidatePath = carbonState.beforeAfterSourceByJobId[job.id]
                                                ?: job.referenceImagePath
                                                ?: jobs.firstOrNull { it.id != job.id && it.status == "COMPLETED" && !it.outputFilePath.isNullOrBlank() }?.outputFilePath
                                            if (!beforeCandidatePath.isNullOrBlank() && File(beforeCandidatePath).exists()) {
                                                OutlinedButton(
                                                    onClick = { wipeComparePair = File(beforeCandidatePath) to file },
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("image_wipe_compare_btn")
                                                ) {
                                                    Text(stringResource(R.string.image_tool_wipe_compare), style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = { customExportFile = file },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                modifier = Modifier.minimumInteractiveComponentSize().testTag("image_custom_export_btn")
                                            ) {
                                                Text(stringResource(R.string.image_tool_custom_export), style = MaterialTheme.typography.labelSmall)
                                            }
                                            carbonState.latestQaByJobId[job.id]?.let { qaReport ->
                                                OutlinedButton(
                                                    onClick = { qaInspectorPair = job to qaReport },
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("image_qa_inspect_btn")
                                                ) {
                                                    Text(stringResource(R.string.image_tool_qa_inspect), style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                        }
                                        CarbonImageQaAndHandoffStrip(
                                            qa = carbonState.latestQaByJobId[job.id],
                                            exactText = carbonState.exactText,
                                            onApplyCanvasTextOverlay = { txt -> ctrl.applyCanvasTextOverlay(job, txt) },
                                            onSaveSubjectSheet = { ctrl.saveAsSubjectSheet(job) },
                                            onInspectQa = {
                                                carbonState.latestQaByJobId[job.id]?.let { qaReport ->
                                                    qaInspectorPair = job to qaReport
                                                }
                                            },
                                            onSurgicalRefine = { fixPrompt -> ctrl.applySurgicalRefine(job, fixPrompt) },
                                            onAnimateInVideoStudio = {
                                                val (handoffPrompt, handoffPath) = ctrl.buildL7VideoHandoff(job)
                                                val resolvedImgPath = handoffPath.ifBlank { file.absolutePath }
                                                val depthCached = File(File(context.filesDir, "depth_cache"), "shadow_depth_${job.id}.png")
                                                    .takeIf { it.exists() }?.absolutePath
                                                val charDna = CharacterDNA(
                                                    characterId = "char_${job.id.take(8)}",
                                                    name = job.prompt.take(24).ifBlank { "Master Subject" },
                                                    promptAnchor = handoffPrompt,
                                                    referenceImageUri = resolvedImgPath
                                                )
                                                val payload = StudioHandoffPayload(
                                                    prompt = handoffPrompt,
                                                    imagePath = resolvedImgPath,
                                                    depthMapPath = depthCached,
                                                    vfxConfig = sharedVfxConfig,
                                                    characterSheets = (pinnedCharacters + charDna).distinctBy { it.characterId },
                                                    renderMode = sharedRenderMode
                                                )
                                                if (onAnimateInVideoStudioWithPayload != null) {
                                                    onAnimateInVideoStudioWithPayload(payload)
                                                } else {
                                                    onAnimateInVideoStudio(handoffPrompt, resolvedImgPath)
                                                }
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
            CarbonImageReferenceTray(
                references = carbonState.references,
                onCycleRole = ctrl::cycleReferenceRole,
                onRemove = ctrl::removeReference
            )
        }

        if (referencePath != null && carbonState.references.isEmpty()) {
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
                TextButton(
                    onClick = { referencePath = null },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) { Text("Remove") }
            }
        }

        // Pill Prompt Composer (Image Settings live in the clean top header tune button)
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
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("image_attach_ref_button")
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
                carbonController?.approvePaidAndExecute(resolveActiveAspect(pending.prompt).label, cap)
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

    if (showImageSettingsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        @OptIn(ExperimentalComposeUiApi::class)
        ModalBottomSheet(
            onDismissRequest = { showImageSettingsSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.background,
            modifier = Modifier
                .semantics { testTagsAsResourceId = true }
                .testTag("image_settings_sheet")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Image Settings",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Parallel dual-depth Visual Brain (L1–L2 || L5–L7) + multi-engine $0.00 FLUX fusion run automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                Text("Aspect Ratio", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = aspectSelection == ASPECT_AUTO,
                        onClick = {
                            aspectSelection = ASPECT_AUTO
                            studioPrefs.edit().putString("last_aspect_ratio", ASPECT_AUTO).apply()
                        },
                        label = { Text("Auto") },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("image_aspect_auto")
                    )
                    ImageAspectRatio.entries.forEach { ratio ->
                        FilterChip(
                            selected = aspectSelection == ratio.label,
                            onClick = {
                                aspectSelection = ratio.label
                                studioPrefs.edit().putString("last_aspect_ratio", ratio.label).apply()
                            },
                            label = { Text(ratio.label) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("image_aspect_${ratio.label.replace(":", "_")}")
                        )
                    }
                }

                Text("Resolution Tier", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IMAGE_RESOLUTION_TIERS.forEach { res ->
                        FilterChip(
                            selected = carbonState.resolutionTier.equals(res, ignoreCase = true),
                            onClick = { carbonController?.setResolutionTier(res) },
                            label = { Text(res) },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("image_res_${res.lowercase()}")
                        )
                    }
                }

                Text("Output Format", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IMAGE_OUTPUT_FORMATS.forEach { fmt ->
                        FilterChip(
                            selected = carbonState.outputFormat.equals(fmt, ignoreCase = true),
                            onClick = { carbonController?.setOutputFormat(fmt) },
                            label = { Text(fmt.uppercase()) },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("image_fmt_$fmt")
                        )
                    }
                }

                Text("Visual Style", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ImageStylePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = stylePreset == preset,
                            onClick = {
                                stylePreset = preset
                                studioPrefs.edit().putString("last_style_preset", preset.name).apply()
                            },
                            label = { Text(preset.label) },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("image_style_${preset.name.lowercase()}")
                        )
                    }
                }

                Text("Visual Thinking Mode", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VisualThinkingMode.entries.forEach { mode ->
                        FilterChip(
                            selected = carbonState.visualThinkingMode == mode,
                            onClick = { carbonController?.selectVisualThinkingMode(mode) },
                            label = { Text(mode.shortBadge) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("image_visual_mode_${mode.wireName.lowercase()}")
                        )
                    }
                }

                Text("Power Tier (L1–L7)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedPowerTierWire == "AUTO",
                        onClick = {
                            selectedPowerTierWire = "AUTO"
                            studioPrefs.edit().putString("selected_power_tier", "AUTO").apply()
                        },
                        label = { Text("Auto") },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("image_tier_auto")
                    )
                    CarbonThinkingTier.entries.forEach { tier ->
                        FilterChip(
                            selected = selectedPowerTierWire == tier.wireId,
                            onClick = {
                                selectedPowerTierWire = tier.wireId
                                studioPrefs.edit().putString("selected_power_tier", tier.wireId).apply()
                                carbonController?.selectCarbonThinkingTier(tier)
                            },
                            label = { Text(tier.code) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("image_tier_${tier.code.lowercase()}")
                        )
                    }
                }

                UnifiedSixSlotModelSelector(
                    dropdown = carbonState.imageSixSlotDropdown,
                    selectedSlotId = carbonState.selectedSlotId,
                    freeOnlyMode = carbonState.freeOnlyMode,
                    rescueBanner = carbonState.rescueBanner ?: carbonState.neuronsQuotaFallbackBanner,
                    executionTrace = carbonState.latestExecutionTrace,
                    testTagPrefix = "image",
                    onSelectSlot = { slot ->
                        carbonController?.selectUnifiedSlot(slot)
                        val localRouterId = when (slot.slotId) {
                            "lumina_supermix", "auto" -> ImageProviderRouter.LUMINA_MODEL_AUTO
                            "cf_flux2_klein_9b" -> ImageProviderRouter.CF_FLUX_KLEIN_9B
                            "cf_flux2_dev" -> ImageProviderRouter.CF_FLUX_2_DEV
                            "cf_lucid_origin" -> ImageProviderRouter.CF_LUCID_ORIGIN
                            "cf_flux2_klein" -> ImageProviderRouter.CF_FLUX_KLEIN
                            "cf_flux_schnell" -> ImageProviderRouter.CF_FLUX_SCHNELL
                            "nano_banana_3" -> if (resolvedByokReady) ImageProviderRouter.GEMINI_BYOK_MODEL_SELECTION else ImageProviderRouter.LUMINA_MODEL_AUTO
                            else -> ImageProviderRouter.LUMINA_MODEL_AUTO
                        }
                        selectedModelId = localRouterId
                        studioPrefs.edit().putString("last_selected_model_id", localRouterId).apply()
                    },
                    onToggleFreeOnly = { enabled ->
                        carbonController?.setFreeOnlyMode(enabled)
                    }
                )

                FilterChip(
                    selected = carbonState.enableCompareTwoEngines,
                    onClick = { carbonController?.setCompareTwoEngines(!carbonState.enableCompareTwoEngines) },
                    label = { Text(stringResource(R.string.image_compare_two_engines_label)) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("image_compare_2_engines_chip")
                )

                Text("Images per Prompt", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IMAGE_BATCH_COUNTS.forEach { count ->
                        FilterChip(
                            selected = carbonState.numberOfImages == count,
                            onClick = { carbonController?.setNumberOfImages(count) },
                            label = { Text("x$count") },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("image_batch_$count")
                        )
                    }
                }

                OutlinedTextField(
                    value = carbonState.exactText,
                    onValueChange = { carbonController?.setExactText(it) },
                    label = { Text("Exact Text in Image (optional)") },
                    placeholder = { Text("e.g., GRAND OPENING 2026") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("image_exact_text_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = stringResource(R.string.image_studio_polish_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.image_studio_polish_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = carbonState.studioPolishOverride ?: false,
                        onCheckedChange = { checked -> carbonController?.setStudioPolishOverride(checked) },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("image_studio_polish_switch")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Transparent Background (RGBA)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Clean isolated cutout subject with alpha output when supported.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = carbonState.transparentBg,
                        onCheckedChange = { carbonController?.setTransparentBg(it) },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("image_transparent_switch")
                    )
                }

                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = { showImageSettingsSheet = false },
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("image_settings_done")
                ) {
                    Text("Done", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    compareCandidatesJobId?.let { cmpJobId ->
        val candidates = carbonState.candidatesByJobId[cmpJobId].orEmpty()
        if (candidates.isNotEmpty()) {
            val compareSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            @OptIn(ExperimentalComposeUiApi::class)
            ModalBottomSheet(
                onDismissRequest = { compareCandidatesJobId = null },
                sheetState = compareSheetState,
                containerColor = MaterialTheme.colorScheme.background,
                modifier = Modifier
                    .semantics { testTagsAsResourceId = true }
                    .testTag("image_compare_candidates_sheet")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Compare Fused Engines",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Generated in parallel — pick any render to promote it as the primary image.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    candidates.forEachIndexed { idx, candidate ->
                        val candFile = File(candidate.localFilePath)
                        Surface(
                            color = if (candidate.isWinner) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(
                                    width = if (candidate.isWinner) 2.dp else 1.dp,
                                    color = if (candidate.isWinner) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    shape = RoundedCornerShape(14.dp)
                                )
                                .testTag("image_candidate_card_$idx")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SubcomposeAsyncImage(
                                    model = candFile,
                                    contentDescription = candidate.backendLabel,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(72.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surface)
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = candidate.backendLabel.ifBlank { candidate.modelId },
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "Score ${candidate.qualityScore} • ${candidate.latencyMs}ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (candidate.isWinner) {
                                        Text(
                                            text = "Active Winner",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                if (!candidate.isWinner) {
                                    Button(
                                        onClick = {
                                            carbonController?.promoteCandidate(cmpJobId, candidate)
                                            compareCandidatesJobId = null
                                        },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("image_candidate_use_$idx")
                                    ) {
                                        Text("Use This", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showUnifiedVfxSheet) {
        UnifiedVfxAndDepthSheet(
            vfxConfig = sharedVfxConfig,
            onUpdateVfx = { UnifiedStudioSessionBus.updateVfxConfig(it) },
            onDismiss = { showUnifiedVfxSheet = false }
        )
    }

    if (showCloudGuideDialog) {
        CloudGpuClimaxGuideDialog(
            onPickVideoClip = {
                videoStillExtractorPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            },
            onDismiss = { showCloudGuideDialog = false }
        )
    }

    scrubberClipUri?.let { clipUri ->
        VideoFrameScrubberDialog(
            sourceUri = clipUri,
            initialVfxConfig = sharedVfxConfig,
            outputImagesDir = MediaExportHelper.imagesDir(context),
            outputDepthDir = File(context.filesDir, "depth_cache").apply { mkdirs() },
            onExtractedMasterStill = { extracted, pinChar ->
                val newId = UUID.randomUUID().toString()
                val titlePrompt = prompt.trim().ifBlank { "Cloud GPU Climax Still (${extracted.timestampUs / 1_000L}ms)" }
                scope.launch(Dispatchers.IO) {
                    mediaJobDao.upsertJob(
                        MediaJobEntity(
                            id = newId,
                            mediaType = "IMAGE",
                            engineMode = LuminaApexXEngine.ENGINE_ID,
                            prompt = titlePrompt,
                            stylePreset = sharedVfxConfig.lutPreset.label,
                            aspectRatio = "16:9",
                            status = "COMPLETED",
                            statusMessage = "Path 3 • Scrubbed & ES3 Graded Master Still (Depth Cached)",
                            progressPercent = 100,
                            outputFilePath = extracted.imageFile.absolutePath,
                            thumbnailPath = extracted.imageFile.absolutePath,
                            modelUsed = "Path 3 • Climax Still + Depth ($0.00)",
                            createdAtEpochMs = System.currentTimeMillis()
                        )
                    )
                }
                if (pinChar) {
                    UnifiedStudioSessionBus.pinCharacter(
                        CharacterDNA(
                            characterId = "clip_${newId.take(8)}",
                            name = titlePrompt.take(24),
                            promptAnchor = titlePrompt,
                            referenceImageUri = extracted.imageFile.absolutePath
                        )
                    )
                }
                referencePath = extracted.imageFile.absolutePath
                scrubberClipUri = null
            },
            onDismiss = { scrubberClipUri = null }
        )
    }

    if (showBrandHexDialog) {
        BrandHexColorPickerDialog(
            initialHexSlots = carbonState.brandHexColors,
            onDismiss = { showBrandHexDialog = false },
            onApply = { colors ->
                carbonController?.setBrandHexColors(colors)
                showBrandHexDialog = false
            }
        )
    }

    if (showStructuredPromptSheet) {
        StructuredPromptBuilderSheet(
            initialSpec = carbonState.structuredPrompt,
            onDismiss = { showStructuredPromptSheet = false },
            onApplySpec = { spec, syncToComposerText ->
                carbonController?.setStructuredPrompt(spec)
                if (syncToComposerText) {
                    val compiled = spec.toComposerPrompt()
                    if (compiled.isNotBlank()) prompt = compiled
                }
                showStructuredPromptSheet = false
            }
        )
    }

    if (showProTuningSheet) {
        val isFluxSelected = selectedModelId == ImageProviderRouter.LUMINA_MODEL_AUTO ||
            selectedModelId.contains("flux", ignoreCase = true) ||
            carbonState.routingMode.wireName.contains("flux") ||
            carbonState.routingMode == CarbonImageRoutingMode.AUTO
        ProTuningBottomSheet(
            initialConfig = carbonState.proTuning,
            isFluxModelSelected = isFluxSelected,
            onDismiss = { showProTuningSheet = false },
            onApply = { cfg ->
                carbonController?.setProTuning(cfg)
                showProTuningSheet = false
            }
        )
    }

    if (showSemanticSearchDialog) {
        SemanticVaultSearchDialog(
            query = semanticQuery,
            isSearching = carbonState.isSemanticSearching,
            results = carbonState.semanticSearchResults,
            onQueryChange = { semanticQuery = it },
            onRunSearch = { carbonController?.searchSemanticVault(semanticQuery) },
            onSelectMatch = { match ->
                carbonController?.applySemanticFilter(match.entity.jobId)
                showSemanticSearchDialog = false
            },
            onDismiss = { showSemanticSearchDialog = false }
        )
    }

    if (showPresetPacksDialog) {
        SharedPresetPacksDialog(
            packs = carbonState.presetPacks,
            currentPromptPrefix = prompt,
            currentNegativePrompt = carbonState.proTuning.negativePrompt,
            currentBrandHexCsv = carbonState.brandHexColors.joinToString(","),
            onApplyPack = { pack ->
                carbonController?.applyPresetPack(pack)
                if (pack.promptPrefix.isNotBlank()) {
                    prompt = if (prompt.isBlank()) pack.promptPrefix else "${pack.promptPrefix}, $prompt"
                }
                showPresetPacksDialog = false
            },
            onSaveNewPack = { name, category, desc ->
                carbonController?.saveCurrentAsPresetPack(name, category, desc, prompt)
            },
            onDeletePack = { id -> carbonController?.deletePresetPack(id) },
            onImportJson = { json -> carbonController?.importPresetPacksJson(json) },
            onRequestExportJson = { carbonController?.exportPresetPacksJson() ?: "{}" },
            onDismiss = { showPresetPacksDialog = false }
        )
    }

    maskPaintJob?.let { job ->
        val srcFile = job.outputFilePath?.let { File(it) }
        if (srcFile != null && srcFile.exists()) {
            MaskPainterSheet(
                sourceImageFile = srcFile,
                outputDir = MediaExportHelper.imagesDir(context),
                initialPrompt = job.prompt,
                onDismiss = { maskPaintJob = null },
                onApplyMaskInpaint = { editPrompt, maskFile, maskGrayscale ->
                    maskPaintJob = null
                    carbonController?.submitMaskOrOutpaintEdit(
                        job = job,
                        operation = "inpaint",
                        editPrompt = editPrompt,
                        maskFile = maskFile,
                        maskGrayscale = maskGrayscale
                    )
                }
            )
        } else {
            maskPaintJob = null
        }
    }

    outpaintJob?.let { job ->
        val srcFile = job.outputFilePath?.let { File(it) }
        if (srcFile != null && srcFile.exists()) {
            OutpaintDialog(
                sourceImageFile = srcFile,
                outputDir = MediaExportHelper.imagesDir(context),
                initialPrompt = job.prompt,
                onDismiss = { outpaintJob = null },
                onDispatchOutpaint = { editPrompt, expandedBaseFile, outpaintMaskFile, maskGrayscale ->
                    outpaintJob = null
                    carbonController?.submitMaskOrOutpaintEdit(
                        job = job,
                        operation = "outpaint",
                        editPrompt = editPrompt,
                        baseFileOverride = expandedBaseFile,
                        maskFile = outpaintMaskFile,
                        maskGrayscale = maskGrayscale
                    )
                }
            )
        } else {
            outpaintJob = null
        }
    }

    bokehRelightJob?.let { job ->
        val srcFile = job.outputFilePath?.let { File(it) }
        if (srcFile != null && srcFile.exists()) {
            BokehRelightDialog(
                sourceImageFile = srcFile,
                onDismiss = { bokehRelightJob = null },
                onApply = { params ->
                    bokehRelightJob = null
                    carbonController?.runLocalBokehAndRelight(job, params)
                }
            )
        } else {
            bokehRelightJob = null
        }
    }

    posterTypographyJob?.let { job ->
        val srcFile = job.outputFilePath?.let { File(it) }
        if (srcFile != null && srcFile.exists()) {
            PosterTypographyEditorDialog(
                sourceImageFile = srcFile,
                outputDir = MediaExportHelper.imagesDir(context),
                initialText = carbonState.exactText.ifBlank { job.prompt.take(36) },
                onDismiss = { posterTypographyJob = null },
                onSavedOverlay = { overlaidFile ->
                    posterTypographyJob = null
                    carbonController?.recordPosterTypographyJob(job, overlaidFile)
                }
            )
        } else {
            posterTypographyJob = null
        }
    }

    wipeComparePair?.let { (beforeFile, afterFile) ->
        BeforeAfterWipeDialog(
            beforeFile = beforeFile,
            afterFile = afterFile,
            onDismiss = { wipeComparePair = null }
        )
    }

    customExportFile?.let { fileToExport ->
        CustomImageExportDialog(
            sourceFile = fileToExport,
            onDismiss = { customExportFile = null },
            onExportedMessage = { msg ->
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        )
    }

    qaInspectorPair?.let { (job, qaReport) ->
        val file = job.outputFilePath?.let { File(it) }
        if (file != null && file.exists()) {
            VisionQaInspectorDialog(
                imageFile = file,
                report = qaReport,
                onDismiss = { qaInspectorPair = null },
                onSurgicalRefine = { fixPrompt ->
                    qaInspectorPair = null
                    carbonController?.applySurgicalRefine(job, fixPrompt)
                }
            )
        } else {
            qaInspectorPair = null
        }
    }
}

@Composable
private fun ImageSignInCtaCard(
    isFirebaseReady: Boolean,
    isAuthBusy: Boolean,
    onSignInWithGoogle: () -> Unit,
    onOpenSettings: (() -> Unit)?
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
            .testTag("image_signin_cta_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = "Unlock $0.00 Cloudflare FLUX HD",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    text = if (isFirebaseReady) {
                        "Sign in with Google for fast watermark-free HD images."
                    } else {
                        "Sign in or add a Gateway Token in Settings."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            OutlinedButton(
                enabled = !isAuthBusy,
                onClick = onSignInWithGoogle,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("image_signin_cta_button")
            ) {
                Text(
                    text = when {
                        isAuthBusy -> "Signing in..."
                        isFirebaseReady -> "Sign in with Google"
                        onOpenSettings != null -> "Connect"
                        else -> "Sign in with Google"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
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

    @OptIn(ExperimentalComposeUiApi::class)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .semantics { testTagsAsResourceId = true }
                .background(Color.White)
        ) {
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
                                    val critique = VisionQualityRefiner(context).critiqueAndUpgrade(
                                        imageFile = file,
                                        originalPrompt = job.prompt,
                                        qualityRubric = VisionQualityRefiner.FIVE_POINT_CRITIQUE_RUBRIC
                                    )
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
                                        if (res.isSuccess) "Saved $label crop to Pictures/Sandy" else "Crop save failed",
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
                                Toast.makeText(context, "Already saved to Pictures/Sandy", Toast.LENGTH_SHORT).show()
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
                                    Toast.makeText(context, "Saved HD to Pictures/Sandy", Toast.LENGTH_SHORT).show()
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
    val src = com.example.multimodal.image.BoundedBitmapDecoder.decodeBoundedFile(file, maxEdgePx = 2048) ?: return null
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
    val decoded = com.example.multimodal.image.BoundedBitmapDecoder.decodeBoundedFile(file, maxEdgePx = 2048) ?: return null
    val src = decoded.copy(Bitmap.Config.ARGB_8888, true)
    if (src !== decoded) decoded.recycle()
    src ?: return null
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
