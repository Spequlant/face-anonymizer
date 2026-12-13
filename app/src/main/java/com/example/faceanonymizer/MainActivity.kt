package com.example.faceanonymizer

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.animation.ObjectAnimator
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.View
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.TooltipCompat
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.example.faceanonymizer.databinding.ActivityMainBinding
import com.example.faceanonymizer.databinding.SheetSettingsBinding
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity :
    AppCompatActivity(),
    FaceAnonymizerHelper.Listener,
    VideoRecorder.Callback,
    OfflineJob.Listener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var sheet: SheetSettingsBinding
    private lateinit var settingsDialog: BottomSheetDialog
    private lateinit var carousel: ModeCarousel
    private lateinit var swatches: ColorSwatches
    private lateinit var shutter: ShutterController
    private var captureMode = CaptureMode.PHOTO
    private var photoSaving = false
    private var offlineThumbBitmap: Bitmap? = null
    private var recDotAnimator: ObjectAnimator? = null
    private var lastStatusText = ""
    private var helper: FaceAnonymizerHelper? = null
    private var recorder: VideoRecorder? = null
    private var cameraExecutor: ExecutorService? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraProviderFuture: ListenableFuture<ProcessCameraProvider>? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var lensFacing: Int = CameraSelector.LENS_FACING_FRONT
    private var lastTimestampMs: Long = 0L
    private var fpsEma: Float = 0f

    private lateinit var store: SettingsStore
    private var settings = AnonymizationSettings()
    private var colorIndex = 0
    private var quality = RecordingQuality.HD720
    private var bitratePreset = BitratePreset.MEDIUM
    private var savedAudio = false

    /** Vlastní nastavení uložené při přepnutí na předvolbu (od 1.9). */
    private var customSnapshot: PersistedSettings? = null
    private var syncingPresetUi = false

    private var frameWidth = 0
    private var frameHeight = 0
    private var recording = false
    private var finalizing = false
    private var recordStartElapsed = 0L

    private val timerHandler = Handler(Looper.getMainLooper())
    private val timerTick = object : Runnable {
        override fun run() {
            updateTimer()
            timerHandler.postDelayed(this, TIMER_INTERVAL_MS)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            val display = binding.root.display ?: return
            if (display.displayId == displayId) {
                imageAnalysis?.targetRotation = display.rotation
            }
        }
    }

    private val requestCamera = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            showPermissionUi(false)
            startCamera()
        } else {
            showPermissionUi(true)
        }
    }

    private var pendingVideo: Uri? = null
    private var ioExecutor: ExecutorService? = null
    private var exclusionHintShown = false
    private var audioOffHintShown = false
    private var textModelRequested = false
    private var offlineActive = false

    /** Výběr z galerie (od 2.0): fotky i videa, víc najednou = dávka. */
    private val pickMedia = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(BatchMath.MAX_ITEMS),
    ) { uris -> if (uris.isNotEmpty()) onMediaPicked(uris) }

    /** Záložní výběr (od 2.0.1): jedna položka, kdyby systém nezvládl výběr více souborů. */
    private val pickSingleMedia = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri -> if (uri != null) onMediaPicked(listOf(uri)) }

    private var pendingBatch: List<Pair<Uri, Boolean>> = emptyList()

    private val requestBatchPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { beginBatchAfterPermissions() }

    /** Editor ručních úprav videa (od 1.9); výsledek = video + úpravy, null = zrušeno. */
    private val editVideo = registerForActivityResult(VideoEditActivity.Contract()) { result ->
        if (result != null) startOffline(result.first, result.second)
    }

    /** Kontrola podle reportu (od 2.1): stejný editor, otevřený na prvním pochybném místě. */
    private val reviewVideo = registerForActivityResult(VideoEditActivity.ReviewContract()) { result ->
        if (result != null) startOffline(result.first, result.second)
    }

    private val requestOfflinePermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { beginOfflineAfterPermissions() }

    private val requestPhotoPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            takePhoto()
        } else {
            Toast.makeText(this, R.string.storage_permission_denied, Toast.LENGTH_LONG).show()
        }
    }

    private val pickMaskImage = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri -> onMaskImagePicked(uri) }

    private val requestRecordPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { beginRecordingAfterPermissions() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets()
        sheet = SheetSettingsBinding.inflate(layoutInflater)
        sheet.versionText.text = getString(R.string.settings_version, BuildConfig.VERSION_NAME)
        settingsDialog = BottomSheetDialog(this).apply {
            setContentView(sheet.root)
            behavior.skipCollapsed = true
            setOnShowListener { behavior.state = BottomSheetBehavior.STATE_EXPANDED }
        }
        store = SettingsStore(this)
        restoreSettings(store.load())
        setupControls()
        updateStatusIdle()
        applyModeUi(animate = false)
        updateRecordingUi(animate = false)

        val displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        displayManager.registerDisplayListener(displayListener, null)
        OfflineJob.addListener(this)
        if (savedInstanceState == null) binding.root.post { maybeShowCrashPrompt() }

        if (hasCameraPermission()) {
            showPermissionUi(false)
            startCamera()
        } else {
            showPermissionUi(true)
            requestCamera.launch(Manifest.permission.CAMERA)
        }
    }

    // ------------------------------------------------------------------ ovládání

    private fun setupControls() {
        carousel = ModeCarousel(this, binding.modeList, binding.modeScroll, ::onModeSelected)
        swatches = ColorSwatches(
            this,
            binding.colorSwatches,
            ColorPalette.COLORS,
            ColorPalette.NAME_IDS.map { getString(it) },
        ) { index ->
            colorIndex = index
            settings = settings.copy(color = ColorPalette.COLORS[colorIndex])
            pushSettings()
        }
        shutter = ShutterController(binding.shutterButton, binding.shutterInner)
        applySettingsToViews()
        settings = settings.copy(color = ColorPalette.COLORS[colorIndex])

        binding.targetGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            settings = settings.copy(target = targetFromId(checkedId))
            pushSettings()
        }
        binding.intensitySlider.addOnChangeListener { _, value, _ ->
            settings = settings.copy(intensity = value.toInt())
            pushSettings()
        }
        sheet.smoothingSwitch.setOnCheckedChangeListener { _, checked ->
            settings = settings.copy(smoothing = checked)
            pushSettings()
        }
        sheet.wholeBodySwitch.setOnCheckedChangeListener { _, checked ->
            settings = settings.copy(wholeBody = checked)
            pushSettings()
        }
        sheet.verifyPhotoSwitch.setOnCheckedChangeListener { _, checked ->
            settings = settings.copy(verifyPhoto = checked)
            pushSettings()
        }
        sheet.verifyVideoSwitch.setOnCheckedChangeListener { _, checked ->
            settings = settings.copy(verifyVideo = checked)
            pushSettings()
        }
        sheet.sensitivityGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val chosen = if (checkedId == R.id.sensitivityNormal) DetectionSensitivity.NORMAL else DetectionSensitivity.HIGH
            if (chosen == settings.sensitivity) return@addOnButtonCheckedListener
            settings = settings.copy(sensitivity = chosen)
            pushSettings()
            // Prahy landmarkeru a detektoru se přenastaví mimo hlavní vlákno (vytvoření modelů chvíli trvá).
            cameraExecutor?.execute { helper?.applySensitivity() }
        }
        binding.settingsButton.setOnClickListener { settingsDialog.show() }
        binding.pickVideoButton.setOnClickListener { launchMediaPicker() }
        sheet.lastErrorButton.setOnClickListener {
            settingsDialog.dismiss()
            CrashReportDialog.show(this)
        }
        sheet.historyButton.setOnClickListener {
            settingsDialog.dismiss()
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        sheet.stripMetadataSwitch.setOnCheckedChangeListener { _, checked ->
            settings = settings.copy(stripMetadata = checked)
            pushSettings()
        }
        sheet.followExcludedSwitch.setOnCheckedChangeListener { _, checked ->
            settings = settings.copy(followExcluded = checked)
            pushSettings()
        }
        sheet.comparePhotoSwitch.setOnCheckedChangeListener { _, checked ->
            settings = settings.copy(comparePhoto = checked)
            pushSettings()
        }
        sheet.voiceGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val voice = when (checkedId) {
                R.id.voiceLower -> VoiceEffect.LOWER
                R.id.voiceDeep -> VoiceEffect.DEEP
                R.id.voiceHigher -> VoiceEffect.HIGHER
                else -> VoiceEffect.OFF
            }
            if (voice == settings.voice) return@addOnButtonCheckedListener
            settings = settings.copy(voice = voice)
            pushSettings()
        }
        binding.offlineCancelButton.setOnClickListener {
            binding.offlineCancelButton.isEnabled = false
            // Zrušení jde přes službu (sdílený příznak); okamžitě i přímo, kdyby služba neodpovídala.
            OfflineJob.requestCancel()
            startService(
                Intent(this, VideoAnonymizeService::class.java).setAction(VideoAnonymizeService.ACTION_CANCEL),
            )
        }
        binding.overlayView.onFaceTap = OverlayView.OnFaceTapListener { id -> helper?.toggleExclusion(id) }
        binding.excludeMeButton.setOnClickListener {
            if (helper?.excludeLargest() != true) {
                Toast.makeText(this, R.string.exclusion_no_face, Toast.LENGTH_SHORT).show()
            }
        }
        binding.resetExclusionsButton.setOnClickListener {
            helper?.clearExclusions()
            Toast.makeText(this, R.string.exclusions_reset, Toast.LENGTH_SHORT).show()
        }
        // Popisky při dlouhém stisku (ikony bez textu).
        for (button in listOf(
            binding.switchCameraButton, binding.settingsButton, binding.pickVideoButton,
            binding.excludeMeButton, binding.resetExclusionsButton,
        )) {
            TooltipCompat.setTooltipText(button, button.contentDescription)
        }
        binding.presetChip.setOnClickListener { showPresetMenu() }
        sheet.presetGroup.setOnCheckedStateChangeListener { _, ids ->
            if (syncingPresetUi) return@setOnCheckedStateChangeListener
            val preset = when (ids.firstOrNull()) {
                R.id.presetSocial -> Preset.SOCIAL
                R.id.presetFast -> Preset.FAST
                R.id.presetMax -> Preset.MAX_PRIVACY
                R.id.presetCustom -> Preset.CUSTOM
                else -> return@setOnCheckedStateChangeListener
            }
            applyPreset(preset)
        }
        binding.textChip.setOnClickListener {
            setTextMode(
                when (settings.textMode) {
                    TextMode.OFF -> TextMode.PLATES
                    TextMode.PLATES -> if (TextRecognizerClient.AVAILABLE) TextMode.ALL else TextMode.OFF
                    TextMode.ALL -> TextMode.OFF
                },
            )
        }
        // Sestavení „strict“ nemá OCR veškerého textu: volba se nenabízí.
        if (!TextRecognizerClient.AVAILABLE) sheet.textAll.visibility = android.view.View.GONE
        sheet.textGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            setTextMode(
                when (checkedId) {
                    R.id.textPlates -> TextMode.PLATES
                    R.id.textAll -> TextMode.ALL
                    else -> TextMode.OFF
                },
            )
        }
        sheet.audioSwitch.setOnCheckedChangeListener { _, _ -> persist() }
        sheet.qualityGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val chosen = if (checkedId == R.id.quality1080) RecordingQuality.FHD1080 else RecordingQuality.HD720
            if (chosen == quality) return@addOnButtonCheckedListener
            quality = chosen
            persist()
            // Rozlišení analýzy (a tím záznamu) se řídí kvalitou; kamera se znovu naváže.
            if (!recording && !finalizing) rebindCamera()
        }
        sheet.bitrateGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            bitratePreset = when (checkedId) {
                R.id.bitrateLow -> BitratePreset.LOW
                R.id.bitrateHigh -> BitratePreset.HIGH
                else -> BitratePreset.MEDIUM
            }
            persist()
        }
        binding.maskGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val index = MASK_BUTTON_IDS.indexOf(checkedId)
            settings = if (index >= 0) {
                settings.copy(maskKind = MaskKind.EMOJI, maskEmoji = MaskSet.EMOJIS[index])
            } else if (MaskStore.exists(settings.maskImagePath)) {
                settings.copy(maskKind = MaskKind.IMAGE)
            } else {
                settings
            }
            pushSettings()
        }
        // Tlačítko galerie vždy nabídne výběr (i když už obrázek máme, aby šel změnit).
        binding.maskGallery.setOnClickListener {
            pickMaskImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        binding.captureGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val chosen = if (checkedId == R.id.captureVideo) CaptureMode.VIDEO else CaptureMode.PHOTO
            if (chosen == captureMode) return@addOnButtonCheckedListener
            captureMode = chosen
            persist()
            updateRecordingUi()
        }
        binding.shutterButton.setOnClickListener { onShutterClicked() }
        binding.switchCameraButton.setOnClickListener { switchCamera() }
        binding.permissionButton.setOnClickListener {
            if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                requestCamera.launch(Manifest.permission.CAMERA)
            } else if (!hasCameraPermission()) {
                // Uživatel zvolil „už se neptat“ — pošleme ho do nastavení aplikace.
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", packageName, null)
                    },
                )
            } else {
                requestCamera.launch(Manifest.permission.CAMERA)
            }
        }
    }

    // ------------------------------------------------------------------ celá obrazovka (edge-to-edge)

    /** Náhled jde až pod stavovou a navigační lištu i výřez; ikony lišt zůstávají světlé (tmavý překryv). */
    private fun setupEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    /** Horní lišta a spodní panel se odsadí o systémové lišty a výřez displeje. */
    private fun applyWindowInsets() {
        val top = binding.topBar
        val bottom = binding.bottomPanel
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val side = if (landscape) binding.shutterArea else null
        val topBase = intArrayOf(top.paddingLeft, top.paddingTop, top.paddingRight)
        val bottomBase = intArrayOf(bottom.paddingLeft, bottom.paddingRight, bottom.paddingBottom)
        val sideBase = side?.let { intArrayOf(it.paddingRight, it.paddingBottom) }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            top.updatePadding(left = topBase[0] + bars.left, top = topBase[1] + bars.top, right = topBase[2] + bars.right)
            bottom.updatePadding(left = bottomBase[0] + bars.left, right = bottomBase[1], bottom = bottomBase[2] + bars.bottom)
            if (side != null && sideBase != null) {
                side.updatePadding(right = sideBase[0] + bars.right, bottom = sideBase[1] + bars.bottom)
            } else {
                bottom.updatePadding(right = bottomBase[1] + bars.right)
            }
            insets
        }
    }

    private fun onModeSelected(mode: AnonymizationMode) {
        settings = settings.copy(mode = mode)
        if (mode == AnonymizationMode.NONE) binding.overlayView.clear()
        binding.modeScroll.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        pushSettings()
        applyModeUi()
    }

    /** Společné nastavení režimu textu z horního čipu i z nastavení; obě místa se drží shodně. */
    private fun setTextMode(mode: TextMode) {
        if (mode != settings.textMode) {
            settings = settings.copy(textMode = mode)
            pushSettings()
            if (mode != TextMode.OFF) requestTextModel()
        }
        applyTextModeUi()
    }

    private fun applyTextModeUi() {
        val mode = settings.textMode
        val shortLabel = getString(
            when (mode) {
                TextMode.OFF -> R.string.text_chip_off
                TextMode.PLATES -> R.string.text_chip_plates
                TextMode.ALL -> R.string.text_chip_all
            },
        )
        binding.textChip.text = shortLabel
        binding.textChip.contentDescription = getString(R.string.text_chip_description, shortLabel)
        val wanted = when (mode) {
            TextMode.PLATES -> R.id.textPlates
            TextMode.ALL -> R.id.textAll
            TextMode.OFF -> R.id.textOff
        }
        if (sheet.textGroup.checkedButtonId != wanted) sheet.textGroup.check(wanted)
    }

    private fun pushSettings() {
        helper?.settings = settings
        if (frameWidth <= 0) updateStatusIdle()
        persist()
    }

    /** Uloží všechna nastavení (SharedPreferences), aby se po spuštění obnovila. */
    private fun persist() {
        if (!::store.isInitialized) return
        store.save(currentPersisted())
        applyPresetUi()
    }

    private fun currentPersisted(): PersistedSettings = PersistedSettings(
        anonymization = settings,
        audio = sheet.audioSwitch.isChecked,
        quality = quality,
        bitrate = bitratePreset,
        frontCamera = lensFacing == CameraSelector.LENS_FACING_FRONT,
        capture = captureMode,
        custom = customSnapshot,
    )

    // ------------------------------------------------------------------ předvolby (od 1.9)

    private fun presetLabel(preset: Preset): Int = when (preset) {
        Preset.SOCIAL -> R.string.preset_social
        Preset.FAST -> R.string.preset_fast
        Preset.MAX_PRIVACY -> R.string.preset_max
        Preset.CUSTOM -> R.string.preset_custom
    }

    /** Čip v horní liště a volba v nastavení podle toho, které předvolbě nastavení odpovídá. */
    private fun applyPresetUi() {
        if (!::sheet.isInitialized) return
        val preset = Presets.detect(currentPersisted())
        val label = getString(presetLabel(preset))
        binding.presetChip.text = label
        binding.presetChip.contentDescription = getString(R.string.preset_chip_description, label)
        sheet.presetDesc.setText(
            when (preset) {
                Preset.SOCIAL -> R.string.preset_desc_social
                Preset.FAST -> R.string.preset_desc_fast
                Preset.MAX_PRIVACY -> R.string.preset_desc_max
                Preset.CUSTOM -> R.string.preset_desc_custom
            },
        )
        val id = when (preset) {
            Preset.SOCIAL -> R.id.presetSocial
            Preset.FAST -> R.id.presetFast
            Preset.MAX_PRIVACY -> R.id.presetMax
            Preset.CUSTOM -> R.id.presetCustom
        }
        if (sheet.presetGroup.checkedChipId != id) {
            syncingPresetUi = true
            sheet.presetGroup.check(id)
            syncingPresetUi = false
        }
    }

    private fun showPresetMenu() {
        val popup = PopupMenu(this, binding.presetChip)
        val current = Presets.detect(currentPersisted())
        for ((index, preset) in Preset.entries.withIndex()) {
            popup.menu.add(0, index, index, presetLabel(preset)).apply {
                isCheckable = true
                isChecked = preset == current
            }
        }
        popup.menu.setGroupCheckable(0, true, true)
        popup.setOnMenuItemClickListener { item ->
            applyPreset(Preset.entries[item.itemId])
            true
        }
        popup.show()
    }

    /** Použije předvolbu na všechna nastavení (stejná cesta jako obnovení po spuštění) a přenastaví detektory. */
    private fun applyPreset(preset: Preset) {
        val before = currentPersisted()
        if (preset == Presets.detect(before)) {
            applyPresetUi()
            return
        }
        if (recording || finalizing) {
            Toast.makeText(this, R.string.preset_busy, Toast.LENGTH_SHORT).show()
            applyPresetUi()
            return
        }
        if (preset == Preset.CUSTOM && before.custom == null) {
            Toast.makeText(this, R.string.preset_no_custom, Toast.LENGTH_LONG).show()
            applyPresetUi()
            return
        }
        val next = Presets.apply(preset, before)
        restoreSettings(next)
        customSnapshot = next.custom
        applySettingsToViews()
        applyModeUi(animate = false)
        pushSettings()
        if (next.anonymization.sensitivity != before.anonymization.sensitivity) {
            cameraExecutor?.execute { helper?.applySensitivity() }
        }
        if (next.quality != before.quality && !recording && !finalizing) rebindCamera()
        if (next.anonymization.textMode != TextMode.OFF && before.anonymization.textMode == TextMode.OFF) requestTextModel()
        Toast.makeText(this, getString(R.string.preset_applied, getString(presetLabel(preset))), Toast.LENGTH_SHORT).show()
    }

    /** Převezme načtená nastavení do stavu aktivity (před sestavením ovládacích prvků). */
    private fun restoreSettings(saved: PersistedSettings) {
        var loaded = saved.anonymization
        // Obrázek masky mohl zmizet (vymazání dat, ruční smazání): vrátíme se k emoji.
        if (loaded.maskKind == MaskKind.IMAGE && !MaskStore.exists(loaded.maskImagePath)) {
            loaded = loaded.copy(maskKind = MaskKind.EMOJI, maskImagePath = null)
        }
        colorIndex = ColorPalette.indexOf(loaded.color)
        settings = loaded.copy(color = ColorPalette.COLORS[colorIndex])
        quality = saved.quality
        bitratePreset = saved.bitrate
        savedAudio = saved.audio
        captureMode = saved.capture
        customSnapshot = saved.custom
        lensFacing = if (saved.frontCamera) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
    }

    /** Nastaví ovládací prvky podle obnovených nastavení (volat před přidáním posluchačů). */
    private fun applySettingsToViews() {
        carousel.select(settings.mode, animate = false)
        binding.targetGroup.check(
            when (settings.target) {
                AnonymizationTarget.EYES -> R.id.targetEyes
                AnonymizationTarget.BOTH -> R.id.targetBoth
                AnonymizationTarget.FACE -> R.id.targetFace
            },
        )
        binding.intensitySlider.value = settings.intensity.coerceIn(0, 100).toFloat()
        swatches.select(colorIndex)
        sheet.smoothingSwitch.isChecked = settings.smoothing
        sheet.wholeBodySwitch.isChecked = settings.wholeBody
        sheet.verifyPhotoSwitch.isChecked = settings.verifyPhoto
        sheet.verifyVideoSwitch.isChecked = settings.verifyVideo
        sheet.sensitivityGroup.check(
            if (settings.sensitivity == DetectionSensitivity.NORMAL) R.id.sensitivityNormal else R.id.sensitivityHigh,
        )
        sheet.audioSwitch.isChecked = savedAudio
        sheet.stripMetadataSwitch.isChecked = settings.stripMetadata
        sheet.comparePhotoSwitch.isChecked = settings.comparePhoto
        sheet.followExcludedSwitch.isChecked = settings.followExcluded
        sheet.voiceGroup.check(
            when (settings.voice) {
                VoiceEffect.OFF -> R.id.voiceOff
                VoiceEffect.LOWER -> R.id.voiceLower
                VoiceEffect.DEEP -> R.id.voiceDeep
                VoiceEffect.HIGHER -> R.id.voiceHigher
            },
        )
        applyTextModeUi()
        binding.captureGroup.check(if (captureMode == CaptureMode.VIDEO) R.id.captureVideo else R.id.capturePhoto)
        sheet.qualityGroup.check(if (quality == RecordingQuality.FHD1080) R.id.quality1080 else R.id.quality720)
        sheet.bitrateGroup.check(
            when (bitratePreset) {
                BitratePreset.LOW -> R.id.bitrateLow
                BitratePreset.HIGH -> R.id.bitrateHigh
                BitratePreset.MEDIUM -> R.id.bitrateMedium
            },
        )
        binding.maskGroup.check(
            if (settings.maskKind == MaskKind.IMAGE) {
                R.id.maskGallery
            } else {
                MASK_BUTTON_IDS[MaskSet.EMOJIS.indexOf(settings.maskEmoji).coerceAtLeast(0)]
            },
        )
    }

    private fun onMaskImagePicked(uri: Uri?) {
        if (uri == null) {
            // Zrušený výběr bez dřívějšího obrázku: zpátky na zvolené emoji.
            if (!MaskStore.exists(settings.maskImagePath)) {
                binding.maskGroup.check(MASK_BUTTON_IDS[MaskSet.EMOJIS.indexOf(settings.maskEmoji).coerceAtLeast(0)])
            }
            return
        }
        val executor = ioExecutor ?: Executors.newSingleThreadExecutor().also { ioExecutor = it }
        val appContext = applicationContext
        executor.execute {
            val result = MaskStore.importImage(appContext, uri)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                when (result) {
                    is MaskImportResult.Ok -> {
                        settings = settings.copy(maskKind = MaskKind.IMAGE, maskImagePath = result.path)
                        binding.maskGroup.check(R.id.maskGallery)
                        pushSettings()
                    }
                    is MaskImportResult.Failed -> {
                        Toast.makeText(this, MaskStore.messageRes(result.error), Toast.LENGTH_LONG).show()
                        if (!MaskStore.exists(settings.maskImagePath)) {
                            binding.maskGroup.check(
                                MASK_BUTTON_IDS[MaskSet.EMOJIS.indexOf(settings.maskEmoji).coerceAtLeast(0)],
                            )
                        }
                    }
                }
            }
        }
    }

    /** Ukáže jen rychlé volby, které vybraný režim používá (viz [QuickControls]); změna je animovaná. */
    private fun applyModeUi(animate: Boolean = true) {
        val v = QuickControls.forMode(settings.mode)
        if (animate) {
            TransitionManager.beginDelayedTransition(binding.liveControls, AutoTransition().setDuration(MODE_ANIM_MS))
        }
        binding.targetRow.visibility = if (v.target) View.VISIBLE else View.GONE
        binding.intensityRow.visibility = if (v.intensity) View.VISIBLE else View.GONE
        binding.colorRow.visibility = if (v.color) View.VISIBLE else View.GONE
        binding.maskRow.visibility = if (v.mask) View.VISIBLE else View.GONE
        binding.quickCard.visibility = if (v.any) View.VISIBLE else View.GONE
    }

    private fun setGroupEnabled(group: android.view.ViewGroup, enabled: Boolean) {
        group.isEnabled = enabled
        for (i in 0 until group.childCount) {
            group.getChildAt(i).isEnabled = enabled
        }
    }

    // ------------------------------------------------------------------ kamera

    private fun startCamera() {
        // Během offline zpracování videa kameru nespouštíme (šetří CPU i paměť).
        if (offlineActive) return
        showPermissionUi(false)
        if (cameraExecutor == null) {
            cameraExecutor = Executors.newSingleThreadExecutor()
        }
        val anonymizer = helper ?: FaceAnonymizerHelper(applicationContext, this).also { helper = it }
        // Nastavení (včetně citlivosti) musí být nastavené před setup(): určuje prahy detektorů.
        anonymizer.settings = settings
        when (val setup = anonymizer.setup()) {
            FaceAnonymizerHelper.SetupResult.MissingModel -> {
                showMissingModelDialog()
                return
            }
            is FaceAnonymizerHelper.SetupResult.Failed -> {
                Toast.makeText(
                    this,
                    getString(R.string.landmarker_init_failed, setup.exception.message ?: ""),
                    Toast.LENGTH_LONG,
                ).show()
                return
            }
            FaceAnonymizerHelper.SetupResult.Ok -> Unit
        }
        anonymizer.settings = settings
        if (settings.textMode != TextMode.OFF) requestTextModel()

        val future = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture = future
        future.addListener(
            {
                try {
                    val provider = future.get()
                    cameraProvider = provider
                    bindUseCases(provider)
                } catch (error: Exception) {
                    Log.e(TAG, "Kamera se nespustila.", error)
                    Toast.makeText(
                        this,
                        getString(R.string.camera_start_failed, error.message ?: error.toString()),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            },
            ContextCompat.getMainExecutor(this),
        )
    }

    private fun currentRotation(): Int = binding.root.display?.rotation ?: Surface.ROTATION_0

    private fun bindUseCases(provider: ProcessCameraProvider) {
        val executor = cameraExecutor ?: return
        val anonymizer = helper ?: return
        provider.unbindAll()

        // Preview i analýza mají stejný poměr stran 16:9, aby oba záběry pokrývaly totéž
        // zorné pole a overlay (FILL_CENTER) seděl na náhled.
        val aspect = AspectRatioStrategy(AspectRatio.RATIO_16_9, AspectRatioStrategy.FALLBACK_RULE_AUTO)
        val previewSelector = ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build()
        val analysisSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(aspect)
            .setResolutionStrategy(
                // Rozlišení analýzy = rozlišení záznamu. U 1080p raději nižší (když ho kamera nemá),
                // u 720p nejbližší vyšší (jako dřív). Skutečnou velikost nahlásí záznam.
                ResolutionStrategy(
                    Size(quality.longSide, quality.shortSide),
                    if (quality == RecordingQuality.FHD1080) {
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                    } else {
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    },
                ),
            )
            .build()

        val preview = Preview.Builder()
            .setResolutionSelector(previewSelector)
            .build()
            .also { useCase -> useCase.setSurfaceProvider(binding.previewView.surfaceProvider) }

        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(analysisSelector)
            .setTargetRotation(currentRotation())
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        imageAnalysis = analysis

        var isFront = lensFacing == CameraSelector.LENS_FACING_FRONT
        analysis.setAnalyzer(executor) { imageProxy ->
            anonymizer.detectLiveStream(imageProxy, isFront)
        }

        try {
            provider.bindToLifecycle(
                this,
                CameraSelector.Builder().requireLensFacing(lensFacing).build(),
                preview,
                analysis,
            )
        } catch (error: Exception) {
            Log.e(TAG, "bindToLifecycle selhal, zkouším druhou kameru.", error)
            lensFacing = if (isFront) CameraSelector.LENS_FACING_BACK else CameraSelector.LENS_FACING_FRONT
            isFront = lensFacing == CameraSelector.LENS_FACING_FRONT
            persist()
            try {
                provider.bindToLifecycle(
                    this,
                    CameraSelector.Builder().requireLensFacing(lensFacing).build(),
                    preview,
                    analysis,
                )
            } catch (fallbackError: Exception) {
                Toast.makeText(
                    this,
                    getString(R.string.camera_start_failed, fallbackError.message ?: ""),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun switchCamera() {
        if (recording || finalizing) return
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
            CameraSelector.LENS_FACING_BACK
        } else {
            CameraSelector.LENS_FACING_FRONT
        }
        persist()
        rebindCamera()
    }

    /** Znovu naváže kameru (nové rozlišení analýzy / jiný objektiv) a zahodí staré sledování. */
    private fun rebindCamera() {
        binding.overlayView.clear()
        helper?.resetTracking()
        frameWidth = 0
        updateRecordingUi()
        cameraProvider?.let { bindUseCases(it) }
    }

    // ------------------------------------------------------------------ nahrávání

    /** Velká spoušť: podle zvoleného typu a stavu pořídí fotku, spustí nebo zastaví nahrávání. */
    private fun onShutterClicked() {
        when (Shutter.action(captureMode, recording, finalizing, offlineActive)) {
            ShutterAction.TAKE_PHOTO -> {
                binding.shutterButton.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onPhotoClicked()
            }
            ShutterAction.START_RECORDING -> {
                binding.shutterButton.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onRecordClicked()
            }
            ShutterAction.STOP_RECORDING -> {
                binding.shutterButton.performHapticFeedback(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        HapticFeedbackConstants.CONFIRM
                    } else {
                        HapticFeedbackConstants.VIRTUAL_KEY
                    },
                )
                stopRecording()
            }
            ShutterAction.NONE -> Unit
        }
    }

    private fun onRecordClicked() {
        if (recording) {
            stopRecording()
            return
        }
        if (finalizing) return
        val needed = ArrayList<String>()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            needed += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        if (sheet.audioSwitch.isChecked && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (needed.isEmpty()) {
            beginRecordingAfterPermissions()
        } else {
            requestRecordPermissions.launch(needed.toTypedArray())
        }
    }

    private fun beginRecordingAfterPermissions() {
        val storageOk = Build.VERSION.SDK_INT > Build.VERSION_CODES.P ||
            hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (!storageOk) {
            Toast.makeText(this, R.string.storage_permission_denied, Toast.LENGTH_LONG).show()
            return
        }
        var withAudio = sheet.audioSwitch.isChecked
        if (withAudio && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
            sheet.audioSwitch.isChecked = false
            withAudio = false
            Toast.makeText(this, R.string.audio_permission_denied, Toast.LENGTH_LONG).show()
        } else if (!withAudio && !audioOffHintShown) {
            // Nejčastější důvod „videa bez zvuku“: zvuk je ve výchozím stavu vypnutý. Připomeneme jednou.
            audioOffHintShown = true
            Snackbar.make(binding.root, R.string.audio_off_hint, Snackbar.LENGTH_LONG)
                .setAnchorView(binding.bottomPanel)
                .setAction(R.string.settings_title) { settingsDialog.show() }
                .show()
        }
        startRecording(withAudio)
    }

    private fun startRecording(withAudio: Boolean) {
        val anonymizer = helper
        if (anonymizer == null || !anonymizer.isReady() || frameWidth <= 0 || frameHeight <= 0) {
            Toast.makeText(this, R.string.recording_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        val rec = recorder ?: VideoRecorder(applicationContext, this).also { recorder = it }
        if (rec.start(frameWidth, frameHeight, withAudio, quality, bitratePreset, settings.stripMetadata, settings.voice)) {
            anonymizer.excludedWhileRecording = false
            anonymizer.recorder = rec
            recording = true
            // Během záznamu se orientace zamkne, aby se nezměnil rozměr snímků.
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
            recordStartElapsed = SystemClock.elapsedRealtime()
            updateTimer()
            timerHandler.removeCallbacks(timerTick)
            timerHandler.postDelayed(timerTick, TIMER_INTERVAL_MS)
            updateRecordingUi()
        }
    }

    private fun stopRecording() {
        val rec = recorder
        if (!recording || rec == null) return
        helper?.recorder = null
        recording = false
        finalizing = true
        timerHandler.removeCallbacks(timerTick)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        rec.stop()
        updateRecordingUi()
        Toast.makeText(applicationContext, R.string.recording_saving, Toast.LENGTH_SHORT).show()
    }

    override fun onRecordingStarted(summary: VideoRecorder.RecordingSummary) {
        if (isDestroyed || isFinishing) return
        val encoder = getString(if (summary.hardwareEncoder) R.string.rec_encoder_hw else R.string.rec_encoder_sw)
        val info = getString(
            R.string.rec_started_info,
            summary.width,
            summary.height,
            summary.fps,
            summary.bitrate / 1_000_000f,
            encoder,
        )
        val message = if (summary.belowRequestedQuality) {
            info + "\n" + getString(R.string.rec_quality_downgraded, quality.label)
        } else {
            info
        }
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
    }

    override fun onRecordingFinished(location: String, uri: Uri?) {
        finalizing = false
        updateRecordingUi()
        if (uri != null) recordCameraHistory(uri, location, video = true)
        val message = getString(R.string.recording_saved, location)
        if (isDestroyed || isFinishing) {
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        } else if (!startRecordingCheck(uri, message)) {
            showSavedSnackbar(message, uri, "video/mp4")
        }
    }

    /**
     * Kontrola nahraného videa (od 1.8, volitelná): záznam má anonymizaci už vypálenou, čisté snímky se
     * kvůli soukromí nikam neukládají. Přehlédnutá tvář je ale v souboru vidět – proto se záznam ještě
     * jednou zpracuje offline (důkladnější detekce) a po úspěchu se původní soubor nahradí výsledkem.
     * Vrací true, když kontrola začala (o výsledku informuje karta zpracování).
     */
    private fun startRecordingCheck(uri: Uri?, savedMessage: String): Boolean {
        if (!settings.verifyVideo || settings.mode == AnonymizationMode.NONE || uri == null) return false
        val skip = when {
            helper?.excludedWhileRecording == true -> R.string.verify_video_skipped_excluded
            offlineActive || OfflineJob.isRunning -> R.string.verify_video_skipped_busy
            else -> null
        }
        if (skip != null) {
            showSavedSnackbar(savedMessage + "\n" + getString(skip), uri, "video/mp4")
            return true
        }
        return try {
            stopLiveCameraForOffline()
            loadOfflineThumbnail(uri)
            VideoAnonymizeService.start(this, uri, settings, replaceSource = true)
            Toast.makeText(this, R.string.verify_video_started, Toast.LENGTH_LONG).show()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Kontrolu videa nejde spustit.", e)
            restartCameraAfterFailedStart()
            false
        }
    }

    override fun onRecordingFailed(message: String) {
        finalizing = false
        if (recording) {
            // Selhal start: stav aplikace se vrací do nenahrávacího.
            recording = false
            helper?.recorder = null
            timerHandler.removeCallbacks(timerTick)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        updateRecordingUi()
        Toast.makeText(
            applicationContext,
            getString(R.string.recording_failed, message),
            Toast.LENGTH_LONG,
        ).show()
    }

    override fun onRecordingWarning(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
    }

    private fun updateTimer() {
        val elapsed = SystemClock.elapsedRealtime() - recordStartElapsed
        val text = StatusFormat.timer(elapsed)
        binding.recordTimer.text = getString(R.string.rec_timer_chip, text)
        binding.statusPill.contentDescription = getString(R.string.recording_active_description, text)
    }

    private fun updateRecordingUi(animate: Boolean = true) {
        val readyForCapture = frameWidth > 0 && helper?.isReady() == true && !photoSaving
        val busy = recording || finalizing
        binding.shutterButton.isEnabled = Shutter.enabled(captureMode, recording, finalizing, offlineActive, readyForCapture)
        binding.shutterButton.alpha = if (binding.shutterButton.isEnabled) 1f else 0.4f
        binding.shutterButton.contentDescription = getString(
            when {
                recording -> R.string.shutter_stop_description
                captureMode == CaptureMode.VIDEO -> R.string.shutter_record_description
                else -> R.string.shutter_photo_description
            },
        )
        shutter.apply(Shutter.style(captureMode, recording), animate)

        // Stavová kapsle: červená tečka a čas jen při nahrávání (přepínač kamery se pak skryje kvůli místu).
        val dotVisible = recording
        binding.recDot.visibility = if (dotVisible) View.VISIBLE else View.GONE
        binding.recordTimer.visibility = if (dotVisible) View.VISIBLE else View.GONE
        if (dotVisible) startRecDotPulse() else stopRecDotPulse()
        if (!recording) binding.statusPill.contentDescription = lastStatusDescription

        sheet.audioSwitch.isEnabled = !busy
        setGroupEnabled(sheet.voiceGroup, !busy)
        setGroupEnabled(sheet.qualityGroup, !busy)
        setGroupEnabled(sheet.bitrateGroup, !busy)
        setGroupEnabled(binding.captureGroup, Shutter.canChangeCaptureMode(recording, finalizing))
        binding.switchCameraButton.visibility = if (busy) View.GONE else View.VISIBLE
        binding.switchCameraButton.isEnabled = !busy
        binding.pickVideoButton.isEnabled = !busy && !offlineActive
    }

    private var lastStatusDescription: CharSequence? = null

    private fun startRecDotPulse() {
        if (recDotAnimator != null) return
        recDotAnimator = ObjectAnimator.ofFloat(binding.recDot, View.ALPHA, 1f, 0.25f).apply {
            duration = 700L
            repeatMode = ObjectAnimator.REVERSE
            repeatCount = ObjectAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
    }

    private fun stopRecDotPulse() {
        recDotAnimator?.cancel()
        recDotAnimator = null
        binding.recDot.alpha = 1f
    }

    // ------------------------------------------------------------------ fotka a výběr tváří

    private fun onPhotoClicked() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            requestPhotoPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            takePhoto()
        }
    }

    /** Uloží poslední zpracovaný snímek (s vypálenou anonymizací) jako JPEG do Pictures/FaceAnonymizer. */
    private fun takePhoto() {
        val capture = helper?.lastCapture
        if (capture == null || SystemClock.uptimeMillis() - capture.uptimeMs > PHOTO_MAX_AGE_MS) {
            Toast.makeText(this, R.string.photo_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        photoSaving = true
        updateRecordingUi()
        val executor = ioExecutor ?: Executors.newSingleThreadExecutor().also { ioExecutor = it }
        val appContext = applicationContext
        // „Kontrola před uložením“ (od 1.8): důkladná detekce na čistém snímku; Zrušit = fotka se neuloží.
        val verify = capture.settings.verifyPhoto && capture.settings.mode != AnonymizationMode.NONE
        val cancel = AtomicBoolean(false)
        val progress = if (verify) {
            Snackbar.make(binding.root, getString(R.string.verify_photo_progress, 0), Snackbar.LENGTH_INDEFINITE)
                .setAnchorView(binding.bottomPanel)
                .setAction(R.string.verify_cancel) { cancel.set(true) }
                .also { it.show() }
        } else {
            null
        }
        executor.execute {
            var check: PhotoCheck.Outcome? = null
            val outcome = try {
                if (verify) {
                    check = PhotoCheck.run(appContext, capture, { cancel.get() }) { fraction ->
                        runOnUiThread { progress?.setText(getString(R.string.verify_photo_progress, (fraction * 100).toInt())) }
                    }
                }
                if (cancel.get()) throw FrameVerifier.Cancelled()
                if (capture.settings.comparePhoto && capture.settings.mode != AnonymizationMode.NONE) {
                    // Porovnání před uložením (od 2.0): náhled jen v paměti, uloží se až po potvrzení.
                    val preview = PhotoSaver.render(capture.bitmap, capture.regions + check?.regions.orEmpty())
                    val extra = check?.regions.orEmpty()
                    runOnUiThread {
                        progress?.dismiss()
                        if (isDestroyed || isFinishing) {
                            preview.recycle()
                            return@runOnUiThread
                        }
                        showPhotoCompare(capture, preview, extra, check)
                    }
                    return@execute
                }
                Result.success(PhotoSaver.save(appContext, capture, check?.regions.orEmpty()))
            } catch (e: FrameVerifier.Cancelled) {
                Result.failure(e)
            } catch (e: Exception) {
                Log.e(TAG, "Uložení fotky selhalo.", e)
                Result.failure(e)
            }
            runOnUiThread {
                progress?.dismiss()
                if (isDestroyed || isFinishing) return@runOnUiThread
                photoSaving = false
                updateRecordingUi()
                outcome.onSuccess { saved ->
                    saved.uri?.let { recordCameraHistory(it, saved.location, video = false, s = capture.settings) }
                    val note = when {
                        check == null -> null
                        !check!!.available -> getString(R.string.verify_unavailable)
                        check!!.added > 0 -> getString(R.string.verify_photo_added, check!!.added)
                        else -> getString(R.string.verify_photo_clean)
                    }
                    val text = getString(R.string.photo_saved, saved.location) + (note?.let { "\n$it" } ?: "")
                    showSavedSnackbar(text, saved.uri, "image/jpeg")
                }.onFailure { e ->
                    if (e is FrameVerifier.Cancelled) {
                        Toast.makeText(this, R.string.verify_photo_cancelled, Toast.LENGTH_SHORT).show()
                        return@onFailure
                    }
                    Toast.makeText(
                        this,
                        getString(R.string.photo_failed, e.message ?: e.javaClass.simpleName),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    /** Porovnání před/po (od 2.0); originál ani náhled se neukládají, jen „Uložit“ zapíše anonymizovanou fotku. */
    private fun showPhotoCompare(
        capture: FrameCapture,
        preview: Bitmap,
        extra: List<AnonymizedRegion>,
        check: PhotoCheck.Outcome?,
    ) {
        CompareDialog.show(
            this, before = capture.bitmap, after = preview,
            positiveText = R.string.compare_save, negativeText = R.string.compare_discard,
            recycleBefore = false, recycleAfter = true,
            onPositive = {
                val executor = ioExecutor ?: Executors.newSingleThreadExecutor().also { ioExecutor = it }
                val appContext = applicationContext
                executor.execute {
                    val outcome = runCatching { PhotoSaver.save(appContext, capture, extra) }
                    runOnUiThread {
                        photoSaving = false
                        updateRecordingUi()
                        if (isDestroyed || isFinishing) return@runOnUiThread
                        outcome.onSuccess { saved ->
                            saved.uri?.let { recordCameraHistory(it, saved.location, video = false, s = capture.settings) }
                            val note = when {
                                check == null -> null
                                !check.available -> getString(R.string.verify_unavailable)
                                check.added > 0 -> getString(R.string.verify_photo_added, check.added)
                                else -> getString(R.string.verify_photo_clean)
                            }
                            showSavedSnackbar(getString(R.string.photo_saved, saved.location) + (note?.let { "\n$it" } ?: ""), saved.uri, "image/jpeg")
                        }.onFailure { e ->
                            Toast.makeText(this, getString(R.string.photo_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            },
            onNegative = {
                photoSaving = false
                updateRecordingUi()
                Toast.makeText(this, R.string.compare_discarded, Toast.LENGTH_SHORT).show()
            },
        )
    }

    /** Záznam z kamery do historie: originál neexistuje, opětovný export tedy nejde. */
    private fun recordCameraHistory(uri: Uri, location: String, video: Boolean, s: AnonymizationSettings = settings) {
        val appContext = applicationContext
        val executor = ioExecutor ?: Executors.newSingleThreadExecutor().also { ioExecutor = it }
        executor.execute {
            runCatching { AppHistory.record(appContext, video, uri, location, null, HistoryOrigin.CAMERA, s) }
        }
    }

    /** Snackbar s akcí Sdílet; klepnutím na text se soubor otevře. */
    private fun showSavedSnackbar(message: String, uri: Uri?, mime: String) {
        val bar = Snackbar.make(binding.root, message, SNACKBAR_MS).setAnchorView(binding.bottomPanel)
        if (uri != null) {
            bar.setAction(R.string.offline_share) { shareMedia(uri, mime) }
            bar.view.setOnClickListener {
                bar.dismiss()
                openMedia(uri, mime)
            }
        }
        bar.show()
    }

    private fun requestTextModel() {
        val anonymizer = helper ?: return
        if (!TextRecognizerClient.AVAILABLE || textModelRequested) return
        textModelRequested = true
        Toast.makeText(this, R.string.text_model_loading, Toast.LENGTH_SHORT).show()
        anonymizer.prepareText { success, message ->
            if (!success) {
                runOnUiThread {
                    textModelRequested = false
                    if (!isDestroyed) {
                        Toast.makeText(
                            this,
                            getString(R.string.text_model_failed, message.orEmpty()),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ offline video

    /** Výběr z galerie (od 2.0): jedno video = volba Zpracovat / Ručně doladit, jinak dávka. */
    /** Po pádu (nebo nedokončeném zpracování) při příštím spuštění nabídne zobrazení podrobností – jednou za událost. */
    private fun maybeShowCrashPrompt() {
        if (isDestroyed || isFinishing) return
        val event = runCatching { CrashReporter.unseenEventMs(this) }.getOrNull() ?: return
        CrashReporter.markSeen(this, event)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.crash_prompt_title)
            .setMessage(R.string.crash_prompt_message)
            .setPositiveButton(R.string.crash_prompt_show) { _, _ -> CrashReportDialog.show(this) }
            .setNegativeButton(R.string.crash_prompt_later, null)
            .show()
    }

    /** Otevře výběr z galerie; když systém výběr více souborů odmítne, zkusí výběr jedné položky. */
    private fun launchMediaPicker() {
        val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
        try {
            pickMedia.launch(request)
        } catch (e: Exception) {
            Log.w(TAG, "Výběr více souborů selhal, zkouším jeden.", e)
            CrashReporter.recordCaught(this, "otevření výběru z galerie", e)
            try {
                pickSingleMedia.launch(request)
            } catch (e2: Exception) {
                reportFailure("otevření výběru z galerie", e2)
            }
        }
    }

    /** Ošetřená chyba na hlavním vlákně: zapíše se (Nastavení → Poslední chyba) a uživatel dostane zprávu místo pádu. */
    private fun reportFailure(where: String, e: Throwable) {
        Log.e(TAG, "Chyba: $where", e)
        CrashReporter.recordCaught(this, where, e)
        if (!isDestroyed && !isFinishing) {
            Toast.makeText(
                this,
                getString(R.string.action_failed, e.message ?: e.javaClass.simpleName),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun onMediaPicked(uris: List<Uri>) {
        try {
            onMediaPickedUnsafe(uris)
        } catch (e: Exception) {
            reportFailure("onMediaPicked", e)
        }
    }

    private fun onMediaPickedUnsafe(uris: List<Uri>) {
        if (recording || finalizing || offlineActive || OfflineJob.isRunning) {
            Toast.makeText(this, R.string.offline_busy, Toast.LENGTH_SHORT).show()
            return
        }
        // Trvalý přístup ke zdroji = možnost opětovného exportu z historie (když ho výběr dovolí).
        val items = uris.mapNotNull { uri ->
            val video = BatchMath.isVideo(runCatching { contentResolver.getType(uri) }.getOrNull()) ?: return@mapNotNull null
            AppHistory.tryPersist(this, uri)
            uri to video
        }
        if (items.isEmpty()) return
        if (items.size == 1 && items[0].second) {
            onVideoPicked(items[0].first)
            return
        }
        pendingBatch = items
        val needed = ArrayList<String>()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            needed += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isEmpty()) beginBatchAfterPermissions() else requestBatchPermissions.launch(needed.toTypedArray())
    }

    private fun beginBatchAfterPermissions() {
        try {
            beginBatchAfterPermissionsUnsafe()
        } catch (e: Exception) {
            reportFailure("beginBatchAfterPermissions", e)
        }
    }

    private fun beginBatchAfterPermissionsUnsafe() {
        val items = pendingBatch
        pendingBatch = emptyList()
        if (items.isEmpty()) return
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            Toast.makeText(this, R.string.storage_permission_denied, Toast.LENGTH_LONG).show()
            return
        }
        try {
            stopLiveCameraForOffline()
            items.firstOrNull { it.second }?.let { loadOfflineThumbnail(it.first) }
            OfflineJob.startedFromShare = false
            VideoAnonymizeService.startBatch(this, items, settings, HistoryOrigin.GALLERY)
        } catch (e: Exception) {
            Log.e(TAG, "Dávku se nepodařilo spustit.", e)
            CrashReporter.recordCaught(this, "spuštění dávky", e)
            restartCameraAfterFailedStart()
            Toast.makeText(this, getString(R.string.offline_start_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    private fun onVideoPicked(uri: Uri) {
        try {
            onVideoPickedUnsafe(uri)
        } catch (e: Exception) {
            reportFailure("onVideoPicked", e)
        }
    }

    private fun onVideoPickedUnsafe(uri: Uri) {
        if (recording || finalizing || offlineActive || OfflineJob.isRunning) {
            Toast.makeText(this, R.string.offline_busy, Toast.LENGTH_SHORT).show()
            return
        }
        pendingVideo = uri
        val needed = ArrayList<String>()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            needed += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        // Oznámení o průběhu: volitelné, zpracování běží i bez něj.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isEmpty()) {
            beginOfflineAfterPermissions()
        } else {
            requestOfflinePermissions.launch(needed.toTypedArray())
        }
    }

    private fun beginOfflineAfterPermissions() {
        try {
            beginOfflineAfterPermissionsUnsafe()
        } catch (e: Exception) {
            reportFailure("beginOfflineAfterPermissions", e)
        }
    }

    private fun beginOfflineAfterPermissionsUnsafe() {
        val uri = pendingVideo ?: return
        pendingVideo = null
        val storageOk = Build.VERSION.SDK_INT > Build.VERSION_CODES.P ||
            hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (!storageOk) {
            Toast.makeText(this, R.string.storage_permission_denied, Toast.LENGTH_LONG).show()
            return
        }
        // Od 1.9: volba „Zpracovat hned“ nebo „Ručně doladit“ (editor s přidáním / odebráním oblastí).
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.offline_choice_title)
            .setItems(arrayOf(getString(R.string.offline_choice_now), getString(R.string.offline_choice_edit))) { _, which ->
                if (which == 0) startOffline(uri, VideoEdits()) else editVideo.launch(uri)
            }
            .setNegativeButton(R.string.offline_choice_cancel, null)
            .show()
    }

    private fun startOffline(uri: Uri, edits: VideoEdits) {
        if (recording || finalizing || offlineActive || OfflineJob.isRunning) {
            Toast.makeText(this, R.string.offline_busy, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            stopLiveCameraForOffline()
            loadOfflineThumbnail(uri)
            OfflineJob.startedFromShare = false
            VideoAnonymizeService.start(this, uri, settings, edits = edits)
        } catch (e: Exception) {
            Log.e(TAG, "Službu se nepodařilo spustit.", e)
            CrashReporter.recordCaught(this, "spuštění zpracování videa", e)
            restartCameraAfterFailedStart()
            Toast.makeText(
                this,
                getString(R.string.offline_start_failed, e.message ?: e.javaClass.simpleName),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    override fun onState(state: OfflineJob.State) {
        if (isDestroyed) return
        try {
            handleOfflineState(state)
        } catch (e: Exception) {
            reportFailure("stav zpracování", e)
        }
    }

    private fun handleOfflineState(state: OfflineJob.State) {
        when (state) {
            OfflineJob.State.Idle -> Unit
            is OfflineJob.State.Running -> {
                if (!offlineActive) enterOfflineMode()
                val indicator = binding.offlineProgress
                val overall = state.overall
                if (overall >= 0f && (state.progress >= 0f || state.total > 1)) {
                    val percent = (overall * 100).toInt()
                    if (indicator.isIndeterminate) {
                        indicator.visibility = View.INVISIBLE
                        indicator.isIndeterminate = false
                        indicator.visibility = View.VISIBLE
                    }
                    indicator.setProgressCompat(percent, true)
                    binding.offlineStatus.text = if (state.total > 1) {
                        getString(
                            R.string.batch_progress_item, state.index + 1, state.total,
                            if (state.progress >= 0f) getString(R.string.offline_progress, (state.progress * 100).toInt())
                            else getString(R.string.offline_preparing),
                        )
                    } else if (state.etaSeconds != null) {
                        getString(
                            R.string.offline_progress_eta,
                            percent,
                            VideoAnonymizeService.formatEta(state.etaSeconds),
                        )
                    } else {
                        getString(R.string.offline_progress, percent)
                    }
                } else {
                    if (!indicator.isIndeterminate) {
                        indicator.visibility = View.INVISIBLE
                        indicator.isIndeterminate = true
                        indicator.visibility = View.VISIBLE
                    }
                    binding.offlineStatus.setText(R.string.offline_preparing)
                }
            }
            is OfflineJob.State.Done -> {
                leaveOfflineMode()
                // Dávku ze sdílení dokončí obrazovka sdílení (nabídne výsledek ke sdílení dál).
                if (!OfflineJob.startedFromShare) {
                    showOfflineDone(state)
                    OfflineJob.acknowledge()
                }
            }
            is OfflineJob.State.Failed -> {
                leaveOfflineMode()
                if (OfflineJob.startedFromShare) return
                AlertDialog.Builder(this)
                    .setTitle(R.string.offline_notification_title)
                    .setMessage(getString(R.string.offline_failed, state.message))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                OfflineJob.acknowledge()
            }
            OfflineJob.State.Cancelled -> {
                leaveOfflineMode()
                if (OfflineJob.startedFromShare) return
                Snackbar.make(binding.root, R.string.offline_cancelled, Snackbar.LENGTH_LONG)
                    .setAnchorView(binding.bottomPanel)
                    .show()
                OfflineJob.acknowledge()
            }
        }
    }

    /** Uvolní kameru a CPU pro zpracování videa; místo ovládání se ukáže karta s průběhem. */
    private fun enterOfflineMode() {
        offlineActive = true
        TransitionManager.beginDelayedTransition(binding.bottomPanel, AutoTransition().setDuration(MODE_ANIM_MS))
        binding.offlineCard.visibility = View.VISIBLE
        binding.liveControls.visibility = View.GONE
        binding.shutterArea.visibility = View.GONE
        binding.offlineCancelButton.isEnabled = true
        offlineThumbBitmap?.let { showOfflineThumb(it) }
        stopLiveCameraForOffline()
        binding.overlayView.clear()
        binding.statusText.setText(R.string.status_paused)
        updateRecordingUi()
    }

    /**
     * Od 2.0.2: živý náhled se zastaví DŘÍV, než se spustí služba s offline zpracováním: odpojí se analyzér, počká se na
     * dokončení rozpracovaného snímku (jednovláknový cameraExecutor) a teprve potom se pod zámkem zavřou živé detektory.
     * Dřív se zavíral GPU FaceLandmarker souběžně s analyzérem a se startem MediaCodec ve službě (nativní SIGSEGV).
     */
    private fun stopLiveCameraForOffline() {
        runCatching { imageAnalysis?.clearAnalyzer() }
        runCatching { cameraProvider?.unbindAll() }
        val executor = cameraExecutor
        if (executor != null && !executor.isShutdown) {
            try {
                executor.submit {}.get(LIVE_DRAIN_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                Log.w(TAG, "Analyzér se nepodařilo dočkat.", e)
            }
        }
        runCatching { helper?.close() }
        frameWidth = 0
    }

    /** Služba se nespustila: živý náhled (zastavený před startem) se vrátí. */
    private fun restartCameraAfterFailedStart() {
        if (!offlineActive && !OfflineJob.isRunning && hasCameraPermission() && !isFinishing) runCatching { startCamera() }
    }

    private fun leaveOfflineMode() {
        if (!offlineActive) return
        offlineActive = false
        TransitionManager.beginDelayedTransition(binding.bottomPanel, AutoTransition().setDuration(MODE_ANIM_MS))
        binding.offlineCard.visibility = View.GONE
        binding.liveControls.visibility = View.VISIBLE
        binding.shutterArea.visibility = View.VISIBLE
        binding.offlineThumb.setImageResource(R.drawable.ic_video_library)
        val pad = thumbPlaceholderPaddingPx()
        binding.offlineThumb.setPadding(pad, pad, pad, pad)
        offlineThumbBitmap?.recycle()
        offlineThumbBitmap = null
        updateStatusIdle()
        updateRecordingUi()
        if (hasCameraPermission() && !isFinishing) startCamera()
    }

    private fun thumbPlaceholderPaddingPx(): Int = (20 * resources.displayMetrics.density).toInt()

    private fun showOfflineThumb(bitmap: Bitmap) {
        binding.offlineThumb.setPadding(0, 0, 0, 0)
        binding.offlineThumb.setImageBitmap(bitmap)
    }

    /** Miniatura videa pro kartu s průběhem (první snímek); na pozadí, při chybě zůstane ikona. */
    private fun loadOfflineThumbnail(uri: Uri) {
        val executor = ioExecutor ?: Executors.newSingleThreadExecutor().also { ioExecutor = it }
        val appContext = applicationContext
        executor.execute {
            val bitmap = try {
                VideoThumbnails.load(appContext, uri, THUMB_SIZE_PX)
            } catch (e: Throwable) {
                Log.w(TAG, "Miniatura videa se nenačetla.", e)
                null
            }
            if (bitmap == null) return@execute
            runOnUiThread {
                if (isDestroyed || isFinishing) {
                    bitmap.recycle()
                    return@runOnUiThread
                }
                offlineThumbBitmap?.recycle()
                offlineThumbBitmap = bitmap
                if (offlineActive) showOfflineThumb(bitmap)
            }
        }
    }

    private fun showOfflineDone(done: OfflineJob.State.Done) {
        if (done.total != 1 || done.results.size != 1 || done.cancelled) {
            showBatchDone(done)
            return
        }
        val single = done.single ?: return
        if (!single.ok) {
            AlertDialog.Builder(this)
                .setTitle(R.string.offline_notification_title)
                .setMessage(getString(R.string.offline_failed, single.error.orEmpty()))
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val message = buildString {
            append(getString(R.string.offline_done_message, done.location))
            done.warning?.let { append("\n\n").append(getString(R.string.offline_warning_prefix, it)) }
            ReportFormat.summary(this@MainActivity, single.report).takeIf { it.isNotEmpty() }?.let { append("\n\n").append(it) }
        }
        val report = single.report
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.offline_done_title)
            .setMessage(message)
        if (report != null && !report.clean) {
            // Úseky k ověření: místo „Zavřít“ nabídnout kontrolu (dialog jde zavřít i zpět / klepnutím mimo).
            builder.setNegativeButton(R.string.offline_review) { _, _ -> reviewVideo.launch(single.source to report) }
        } else {
            builder.setNegativeButton(R.string.offline_close, null)
        }
        val uri = done.uri
        if (uri != null) {
            builder.setPositiveButton(R.string.offline_share) { _, _ -> shareMedia(uri, single.mime) }
            builder.setNeutralButton(R.string.offline_open) { _, _ -> openMedia(uri, single.mime) }
        }
        builder.show()
    }

    /** Souhrn dávky (od 2.0): výsledky po položkách, sdílení všech úspěšných, odkaz do historie. */
    private fun showBatchDone(done: OfflineJob.State.Done) {
        val total = maxOf(done.results.size, done.total)
        val (ok, failed, skipped) = BatchMath.counts(done.results, total)
        val message = buildString {
            append(getString(R.string.batch_done_summary, ok, total, failed, skipped))
            if (done.cancelled) append("\n").append(getString(R.string.batch_cancelled_rest))
            for ((i, r) in done.results.withIndex()) {
                if (!r.ok) append("\n• ").append(getString(R.string.batch_item_failed, i + 1, r.error.orEmpty()))
            }
            done.results.mapNotNull { it.warning }.distinct().forEach { append("\n\n").append(getString(R.string.offline_warning_prefix, it)) }
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.batch_done_title)
            .setMessage(message)
            .setNegativeButton(R.string.offline_close, null)
            .setNeutralButton(R.string.history_title) { _, _ -> startActivity(Intent(this, HistoryActivity::class.java)) }
        if (ok > 0) builder.setPositiveButton(R.string.offline_share) { _, _ -> startActivity(ShareResults.chooser(this, done.okResults)) }
        builder.show()
    }

    private fun shareMedia(uri: Uri, mime: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType(mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val title = if (mime.startsWith("image/")) R.string.share_photo_chooser else R.string.offline_share_chooser
        startActivity(Intent.createChooser(send, getString(title)))
    }

    private fun openMedia(uri: Uri, mime: String) {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(view)
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, R.string.offline_no_viewer, Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------ výsledky

    override fun onResult(frame: AnonymizedFrame) {
        runOnUiThread {
            if (isDestroyed || isFinishing) return@runOnUiThread
            val firstFrame = frameWidth <= 0
            frameWidth = frame.imageWidth
            frameHeight = frame.imageHeight
            if (firstFrame) updateRecordingUi()
            binding.overlayView.submit(frame)
            if (!exclusionHintShown && frame.faces.isNotEmpty()) {
                exclusionHintShown = true
                Toast.makeText(this, R.string.exclusion_hint, Toast.LENGTH_LONG).show()
            }
            val dt = if (lastTimestampMs > 0L) (frame.timestampMs - lastTimestampMs).toFloat() else 0f
            lastTimestampMs = frame.timestampMs
            if (dt > 0f) {
                val instantFps = 1000f / dt
                fpsEma = if (fpsEma == 0f) instantFps else fpsEma * 0.85f + instantFps * 0.15f
            }
            // Počet = oblasti, které se skutečně kreslí (tváře včetně podržených + postavy; od 1.7.1).
            val text = if (frame.personCount > 0) {
                getString(R.string.status_chip_persons, frame.faceCount, fpsEma, frame.personCount)
            } else {
                getString(R.string.status_chip, frame.faceCount, fpsEma)
            }
            if (text != lastStatusText) {
                lastStatusText = text
                binding.statusText.text = text
                lastStatusDescription = getString(
                    R.string.status_chip_description,
                    frame.faceCount,
                    fpsEma,
                    frame.inferenceMs.toFloat(),
                )
                if (!recording) binding.statusPill.contentDescription = lastStatusDescription
            }
        }
    }

    override fun onError(message: String, exception: Exception?) {
        Log.e(TAG, message, exception)
        runOnUiThread {
            if (isDestroyed || isFinishing) return@runOnUiThread
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateStatusIdle() {
        lastStatusText = ""
        binding.statusText.setText(R.string.status_waiting)
    }

    // ------------------------------------------------------------------ pomocné

    private fun targetFromId(id: Int): AnonymizationTarget = when (id) {
        R.id.targetEyes -> AnonymizationTarget.EYES
        R.id.targetBoth -> AnonymizationTarget.BOTH
        else -> AnonymizationTarget.FACE
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hasCameraPermission(): Boolean = hasPermission(Manifest.permission.CAMERA)

    private fun showPermissionUi(visible: Boolean) {
        binding.permissionGroup.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) {
            binding.permissionMessage.setText(R.string.permission_denied)
            binding.permissionButton.setText(
                if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                    R.string.grant_permission
                } else {
                    R.string.open_settings
                },
            )
        }
    }

    private fun showMissingModelDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.model_missing_title)
            .setMessage(R.string.model_missing_message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // ------------------------------------------------------------------ životní cyklus

    override fun onPause() {
        // Kamera se při pauze odpojí, rozpracovaná nahrávka se tedy bezpečně dokončí.
        stopRecording()
        super.onPause()
    }

    override fun onDestroy() {
        stopRecording()
        OfflineJob.removeListener(this)
        timerHandler.removeCallbacks(timerTick)
        stopRecDotPulse()
        shutter.cancel()
        if (settingsDialog.isShowing) settingsDialog.dismiss()
        offlineThumbBitmap = null
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        // Nejdřív odvázat kameru, teprve potom zavřít landmarker a executor.
        cameraProvider?.unbindAll()
        cameraProvider = null
        helper?.close()
        helper = null
        cameraExecutor?.shutdown()
        cameraExecutor = null
        ioExecutor?.shutdown()
        ioExecutor = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FaceAnonymizer"
        private const val TIMER_INTERVAL_MS = 500L
        private const val PHOTO_MAX_AGE_MS = 2_000L
        private const val SNACKBAR_MS = 8_000
        private const val MODE_ANIM_MS = 180L
        private const val THUMB_SIZE_PX = 256
        private const val LIVE_DRAIN_TIMEOUT_MS = 1_500L

        private val MASK_BUTTON_IDS = intArrayOf(R.id.mask0, R.id.mask1, R.id.mask2, R.id.mask3, R.id.mask4)

    }
}
