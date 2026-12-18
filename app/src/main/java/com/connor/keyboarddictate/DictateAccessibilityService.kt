package com.connor.keyboarddictate

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.ImageView
import android.widget.Toast
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.connor.keyboarddictate.R
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Microphone button that exists only while an input-method window is on
 * screen. Detection and insertion are deliberately narrower than Phravia's
 * (com.omkar.voiceflow): see learnings/ime-window-and-insert.md.
 */
class DictateAccessibilityService : AccessibilityService() {
    private enum class Phase { IDLE, RECORDING, TRANSCRIBING }

    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settle = Runnable { syncButton() }

    /** Pull templates + replacements from the sync server while the service lives. */
    private val periodicSync: Runnable = Runnable {
        Templates.sync(this)
        WordReplacements.sync(this)
        handler.postDelayed(periodicSync, PERIODIC_SYNC_MS)
    }
    private val autoStop = Runnable { stopAndTranscribe() }

    private var phase = Phase.IDLE
    private var button: ImageView? = null
    private var buttonAdded = false
    private var foreground = false
    private var recorder: MediaRecorder? = null
    // Pre-created, pre-prepared recorder kept ready while the button is
    // shown, so a tap only pays MediaRecorder.start(). Guarded by
    // prewarmLock; built on a background thread (see maybePrewarm).
    private val prewarmLock = Any()
    @Volatile private var preparedRecorder: MediaRecorder? = null
    @Volatile private var preparedFile: File? = null
    @Volatile private var prewarmInFlight = false
    @Volatile private var prewarmFailed = false
    @Volatile private var prewarmGeneration = 0
    @Volatile private var prebuiltNotification: android.app.Notification? = null
    private var recordFile: File? = null
    private var audioFocusHeld = false
    private var hideRunnable: Runnable? = null
    private var lastImeBounds: Rect? = null
    private var lastImeLog: String? = null
    private var lastButtonLog: String? = null
    private var dragging = false
    private var movedPastSlop = false
    private var downRawX = 0f
    private var downRawY = 0f
    private var originX = 0
    private var originY = 0
    private var currentX = 0
    private var currentY = 0
    private var appliedSizePx = 0

    /** Source of the last view-focus change (an owned copy). The live
     *  findFocus lookup wins; this covers the states where it returns
     *  nothing. Never tracks the keyboard's own fields. */
    private var trackedFocused: AccessibilityNodeInfo? = null

    private fun trackFocused(event: AccessibilityEvent) {
        val source = event.source ?: return
        // The IME's own text slot accepts text and can hold view focus;
        // inserting there is the classic wrong-target failure of
        // keyboard-button apps. Never track it.
        val imePkg = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')
        if (imePkg != null && event.packageName?.toString() == imePkg) {
            source.recycle()
            return
        }
        val copy = if (acceptsText(source)) AccessibilityNodeInfo.obtain(source) else null
        source.recycle()
        if (copy == null) return
        trackedFocused?.recycle()
        trackedFocused = copy
    }

    /** The tracked node, when it still resolves to an editable field.
     *  Drops it when it has gone stale so it cannot be retried forever. */
    private fun trackedUsable(): Boolean {
        val node = trackedFocused ?: return false
        val ok = runCatching { node.refresh() }.getOrDefault(false) && acceptsText(node)
        if (!ok) {
            node.recycle()
            trackedFocused = null
            Log.i(TAG, "tracked focus unusable; dropped")
        }
        return ok
    }
    private val longPress = Runnable {
        dragging = true
        button?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        Log.i(TAG, "button drag started")
    }
    private val sizeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            SettingsStore.KEY_BTN_SIZE -> handler.post { onSizePrefChanged() }
            SettingsStore.KEY_BTN_BG, SettingsStore.KEY_BTN_FG, SettingsStore.KEY_BTN_OPACITY ->
                handler.post { paintButton() }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // Flags and event types live in the XML config. Pushing a new
        // serviceInfo from here makes the system rebind the service, which
        // reconnects, pushes again, and the process never stays up.
        SettingsStore(this).register(sizeListener)
        Log.i(TAG, "service connected")
        syncButton()
        // Periodic pull: sync on connect, then every PERIODIC_SYNC_MS while
        // the service lives, so rules and templates edited on another device
        // arrive without the settings screen being opened. Failures are
        // recorded by SyncHealth and shown in settings; sync stays off when
        // no server is configured (the stores skip the attempt themselves).
        scope.launch {
            Templates.sync(this@DictateAccessibilityService)
            WordReplacements.sync(this@DictateAccessibilityService)
        }
        handler.postDelayed(periodicSync, PERIODIC_SYNC_MS)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                syncButton()
                // A window event often fires before the IME animation has
                // produced a real bounds rect. Always take one more sample
                // after the burst, instead of cancelling the follow-up.
                handler.removeCallbacks(settle)
                handler.postDelayed(settle, SETTLE_MS)
            }
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> trackFocused(event)
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        SettingsStore(this).unregister(sizeListener)
        discardPrepared()
        stopRecorderQuietly()
        abandonAudioFocus()
        leaveForeground()
        hideNow()
        trackedFocused?.recycle()
        trackedFocused = null
        scope.cancel()
        super.onDestroy()
    }

    private fun syncButton() {
        val ime = findImeBounds()
        logIme(ime)
        if (ime != null) {
            lastImeBounds = Rect(ime)
            cancelHide()
            showAt(ime)
            return
        }
        if (phase != Phase.IDLE) {
            cancelHide()
            lastImeBounds?.let { showAt(it) }
            return
        }
        scheduleHide()
    }

    /**
     * Largest input-method window that is tall enough to be a real keyboard.
     * A 1px frame during the open animation is ignored. If the platform does
     * not label the window as an IME, fall back to the current IME package
     * only when the window sits in the lower part of the screen.
     */
    private fun findImeBounds(): Rect? {
        val wins = windows ?: return null
        var best: Rect? = null
        var bestArea = 0
        val minH = dp(MIN_IME_DP)
        val screen = overlayWindowManager().currentWindowMetrics.bounds
        val imePkg = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')
        try {
            for (win in wins) {
                val rect = Rect()
                win.getBoundsInScreen(rect)
                if (rect.height() < minH || rect.width() < minH) continue
                val area = rect.width() * rect.height()
                val isIme = win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                val pkgMatch = !isIme && imePkg != null && windowPackage(win) == imePkg &&
                    rect.top > screen.height() * 2 / 5 &&
                    rect.height() < screen.height() * 9 / 10
                if ((isIme || pkgMatch) && area > bestArea) {
                    best = Rect(rect)
                    bestArea = area
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "ime bounds", e)
        } finally {
            wins.forEach { runCatching { it.recycle() } }
        }
        return best
    }

    private fun overlayWindowManager(): WindowManager =
        getSystemService(WindowManager::class.java)

    private fun windowPackage(win: AccessibilityWindowInfo): String? {
        val root = win.root ?: return null
        return try {
            root.packageName?.toString()
        } finally {
            root.recycle()
        }
    }

    private fun showAt(bounds: Rect) {
        val view = ensureButton()
        val size = buttonSizePx()
        val margin = dp(10)
        val metrics = overlayWindowManager().currentWindowMetrics
        val screen = metrics.bounds
        val status = metrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
            .top
        if (!dragging) {
            var x = bounds.right - size - margin
            var y = bounds.top - size - margin
            if (y < status + margin) y = bounds.top + margin
            val saved = SettingsStore(this).buttonAnchor()
            val spot = ButtonPlacement.resolve(
                savedXFraction = saved?.first,
                savedYFraction = saved?.second,
                screenWidth = screen.width(),
                screenHeight = screen.height(),
                statusTop = status,
                size = size,
                margin = margin,
                defaultX = x,
                defaultY = y,
            )
            currentX = spot.x
            currentY = spot.y
            applyLayout(view, size, if (spot.usedSaved) "saved" else "default")
        } else {
            applyLayout(view, size, "drag")
        }
    }

    private fun applyLayout(view: View, size: Int, source: String) {
        val lp = layoutParams(size, currentX, currentY)
        val wm = overlayWindowManager()
        if (!buttonAdded) {
            wm.addView(view, lp)
            buttonAdded = true
        } else {
            wm.updateViewLayout(view, lp)
        }
        appliedSizePx = size
        if (phase == Phase.IDLE) maybePrewarm()
        if (source == "drag") return
        val line = "button shown x=$currentX y=$currentY size=$size source=$source phase=$phase"
        if (line != lastButtonLog) {
            lastButtonLog = line
            Log.i(TAG, line)
        }
    }

    private fun layoutParams(size: Int, x: Int, y: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            setTitle(WINDOW_TITLE)
        }
    }

    private fun ensureButton(): ImageView {
        button?.let { return it }
        val created = ImageView(this).apply {
            setImageResource(R.drawable.ic_mic)
            scaleType = ImageView.ScaleType.FIT_CENTER
            isClickable = true
            isLongClickable = true
            isFocusable = false
            isFocusableInTouchMode = false
            isSoundEffectsEnabled = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            // TalkBack activates the click listener. A finger tap also calls
            // onMicTapped, but only when the gesture was not a long-press drag.
            setOnClickListener { onMicTapped() }
            setOnTouchListener { _, event -> onButtonTouch(event) }
        }
        button = created
        applyButtonPadding(created)
        paintButton()
        return created
    }

    private fun paintButton() {
        val view = button ?: return
        val store = SettingsStore(this)
        // Opacity is the whole button's, background and glyph together, and
        // holds in every phase. The custom colors are the idle look only:
        // recording and transcribing keep their status colors so the state
        // change stays unmistakable.
        view.alpha = SettingsStore.opacityFraction(store.buttonOpacityPercent())
        val bg: Int
        val fg: Int
        when (phase) {
            Phase.IDLE -> {
                bg = store.buttonBgColor()
                fg = store.buttonFgColor()
            }
            Phase.RECORDING -> {
                bg = 0xFFC62828.toInt()
                fg = 0xFFFFFFFF.toInt()
            }
            Phase.TRANSCRIBING -> {
                bg = 0xFF546E7A.toInt()
                fg = 0xFFFFFFFF.toInt()
            }
        }
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(bg)
        }
        view.imageTintList = ColorStateList.valueOf(fg)
        view.contentDescription = when (phase) {
            Phase.IDLE -> "Start dictation"
            Phase.RECORDING -> "Stop dictation"
            Phase.TRANSCRIBING -> "Transcribing"
        }
    }

    private fun scheduleHide() {
        if (!buttonAdded || hideRunnable != null) return
        val runnable = Runnable {
            hideRunnable = null
            if (phase == Phase.IDLE && findImeBounds() == null) hideNow()
        }
        hideRunnable = runnable
        handler.postDelayed(runnable, HIDE_CONFIRM_MS)
    }

    private fun cancelHide() {
        hideRunnable?.let { handler.removeCallbacks(it) }
        hideRunnable = null
    }

    private fun onButtonTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                handler.removeCallbacks(longPress)
                dragging = false
                movedPastSlop = false
                downRawX = event.rawX
                downRawY = event.rawY
                originX = currentX
                originY = currentY
                handler.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging) {
                    val slop = ViewConfiguration.get(this).scaledTouchSlop
                    if (dx * dx + dy * dy > slop * slop) {
                        handler.removeCallbacks(longPress)
                        movedPastSlop = true
                    }
                } else {
                    moveDraggedButton(dx, dy)
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPress)
                Log.i(TAG, "button touch up dragging=$dragging moved=$movedPastSlop")
                if (dragging) {
                    moveDraggedButton(event.rawX - downRawX, event.rawY - downRawY)
                    persistDraggedSpot()
                    dragging = false
                } else if (!movedPastSlop) {
                    button?.performClick()
                }
                movedPastSlop = false
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                if (dragging) persistDraggedSpot()
                dragging = false
                movedPastSlop = false
            }
        }
        return true
    }

    private fun moveDraggedButton(dx: Float, dy: Float) {
        val view = button ?: return
        val size = buttonSizePx()
        val margin = dp(10)
        val metrics = overlayWindowManager().currentWindowMetrics
        val screen = metrics.bounds
        val status = metrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
            .top
        currentX = ButtonPlacement.clamp(originX + dx.toInt(), screen.width(), size, margin)
        currentY = ButtonPlacement.clamp(originY + dy.toInt(), screen.height(), size, status + margin)
        applyLayout(view, size, "drag")
    }

    private fun persistDraggedSpot() {
        val screen = overlayWindowManager().currentWindowMetrics.bounds
        SettingsStore(this).saveButtonAnchor(currentX, currentY, screen.width(), screen.height())
        lastButtonLog = null
        Log.i(TAG, "button drag saved x=$currentX y=$currentY")
    }

    private fun hideNow() {
        discardPrepared()
        prewarmFailed = false
        cancelHide()
        handler.removeCallbacks(longPress)
        if (dragging) {
            persistDraggedSpot()
            dragging = false
        }
        val view = button
        if (buttonAdded && view != null) {
            runCatching { overlayWindowManager().removeView(view) }
            buttonAdded = false
            if (lastButtonLog != "button hidden") {
                lastButtonLog = "button hidden"
                Log.i(TAG, "button hidden")
            }
        }
    }

    private fun onMicTapped() {
        Log.i(TAG, "mic tapped phase=$phase")
        when (phase) {
            Phase.IDLE -> startRecording()
            Phase.RECORDING -> stopAndTranscribe()
            Phase.TRANSCRIBING -> Unit
        }
    }

    private fun configureRecorder(mr: MediaRecorder, file: File) {
        mr.setAudioSource(MediaRecorder.AudioSource.MIC)
        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        mr.setAudioSamplingRate(16_000)
        mr.setAudioEncodingBitRate(64_000)
        mr.setOutputFile(file.absolutePath)
        mr.setMaxDuration(MAX_RECORD_MS)
        mr.setOnInfoListener { _, what, _ ->
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                handler.post { stopAndTranscribe() }
            }
        }
    }

    /**
     * Pays the recorder setup cost while the button is merely shown, not
     * after a tap: create + configure + prepare() on a background thread,
     * plus the notification channel/object enterForeground() needs. The
     * baseline tap path measured 1,511 ms on the e2e emulator, of which
     * create/configure was 357 ms and start() 912 ms; everything that can
     * move off the tap path moves here. A failed prewarm is remembered
     * for this show cycle so a broken audio device is not retried in a
     * loop; the tap then takes the synchronous fallback in
     * startRecording(), which keeps the old error and fixture behavior.
     */
    private fun maybePrewarm() {
        if (!buttonAdded || phase != Phase.IDLE) return
        if (preparedRecorder != null || prewarmInFlight || prewarmFailed) return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        if (!GroqClient.hasTranscriptionToken(SettingsStore(this).get())) return
        prewarmInFlight = true
        val gen = ++prewarmGeneration
        val t0 = SystemClock.elapsedRealtimeNanos()
        scope.launch(Dispatchers.Default) {
            var mr: MediaRecorder? = null
            try {
                ensureNotificationChannel()
                prebuiltNotification = buildNotification()
                // Warm the lazy AudioFocusRequest so its build is not on the tap path.
                @Suppress("UNUSED_EXPRESSION") audioFocusRequest
                val file = File(cacheDir, "dictate.m4a")
                if (file.exists()) file.delete()
                mr = MediaRecorder(this@DictateAccessibilityService)
                configureRecorder(mr, file)
                mr.prepare()
                val ready = synchronized(prewarmLock) {
                    if (gen == prewarmGeneration && phase == Phase.IDLE && buttonAdded) {
                        preparedRecorder = mr
                        preparedFile = file
                        true
                    } else {
                        false
                    }
                }
                if (ready) {
                    Log.i(TAG, "timing prewarm_ready ms=${(SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000}")
                    mr = null
                }
            } catch (e: Exception) {
                Log.w(TAG, "prewarm failed; tap will use the synchronous path", e)
                synchronized(prewarmLock) { if (gen == prewarmGeneration) prewarmFailed = true }
            } finally {
                mr?.let { runCatching { it.reset() }; runCatching { it.release() } }
                // This launch is the only one that can be in flight (the
                // guard in maybePrewarm admits one at a time), so it
                // always clears the flag, even when discardPrepared()
                // bumped the generation while it was working.
                prewarmInFlight = false
            }
        }
    }

    private fun discardPrepared() {
        prewarmGeneration++
        val stale = synchronized(prewarmLock) {
            val mr = preparedRecorder
            preparedRecorder = null
            preparedFile = null
            mr
        }
        stale?.let { runCatching { it.reset() }; runCatching { it.release() } }
    }

    private fun takePrepared(): MediaRecorder? = synchronized(prewarmLock) {
        val mr = preparedRecorder ?: return null
        preparedRecorder = null
        recordFile = preparedFile
        preparedFile = null
        mr
    }

    private fun startRecording() {
        if (phase != Phase.IDLE) return
        val tTap = SystemClock.elapsedRealtimeNanos()
        var tPrev = tTap
        fun seg(name: String) {
            val now = SystemClock.elapsedRealtimeNanos()
            Log.i(TAG, "timing $name ms=${(now - tPrev) / 1_000_000} total_ms=${(now - tTap) / 1_000_000}")
            tPrev = now
        }
        val settings = SettingsStore(this).get()
        if (!GroqClient.hasTranscriptionToken(settings)) {
            toast("Add a Groq API key in Float Dictate settings")
            return
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            toast("Allow the microphone in Float Dictate")
            return
        }
        seg("checks")
        // Feedback at tap time, before any recorder work: exactly one
        // activate haptic and the recording paint (v18 haptics spec).
        phase = Phase.RECORDING
        Haptics.activate(this)
        paintButton()
        seg("painted")
        Log.i(TAG, "timing tap_to_painted_ms=${(SystemClock.elapsedRealtimeNanos() - tTap) / 1_000_000}")
        try {
            enterForeground()
            seg("foreground")
            val prepared = takePrepared()
            if (prepared != null) {
                Log.i(TAG, "timing recorder path=prepared")
                prepared.start()
                recorder = prepared
                seg("start")
            } else {
                Log.i(TAG, "timing recorder path=fallback")
                val file = File(cacheDir, "dictate.m4a")
                if (file.exists()) file.delete()
                recordFile = file
                val mr = MediaRecorder(this)
                configureRecorder(mr, file)
                seg("recorder_create_configure")
                mr.prepare()
                seg("prepare")
                mr.start()
                recorder = mr
                seg("start")
            }
            // Focus is requested after capture has begun, not before: the
            // request is an IPC that only pauses other audio, and paying
            // it before start() delayed the first captured sample.
            requestAudioFocus()
            seg("audio_focus")
            Log.i(TAG, "recording started tap_to_capturing_ms=${(SystemClock.elapsedRealtimeNanos() - tTap) / 1_000_000}")
            if (fixtureFile() != null) handler.postDelayed(autoStop, FIXTURE_RECORD_MS)
        } catch (e: Exception) {
            Log.e(TAG, "recorder failed", e)
            stopRecorderQuietly()
            abandonAudioFocus()
            leaveForeground()
            if (fixtureFile() != null) {
                // Phase stays RECORDING and the tap haptic already fired:
                // exactly one activate tick, as on the success path.
                Log.i(TAG, "recorder unavailable; fixture will be uploaded")
                handler.post { stopAndTranscribe() }
            } else {
                phase = Phase.IDLE
                paintButton()
                toast("Couldn't start the microphone")
            }
        }
    }

    private fun stopAndTranscribe() {
        if (phase != Phase.RECORDING) return
        Haptics.stopAndSend(this)
        handler.removeCallbacks(autoStop)
        phase = Phase.TRANSCRIBING
        paintButton()
        val recorded = recordFile
        try {
            recorder?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "recorder stop", e)
        }
        stopRecorderQuietly()
        abandonAudioFocus()
        leaveForeground()
        val upload = chooseUpload(recorded)
        Log.i(
            TAG,
            "recording bytes=${recorded?.length() ?: 0} upload=${upload?.length() ?: 0} " +
                "source=${if (upload != null && upload != recorded) "fixture" else "mic"}",
        )
        if (upload == null) {
            phase = Phase.IDLE
            paintButton()
            toast("Didn't catch any audio")
            syncButton()
            return
        }
        scope.launch {
            val store = SettingsStore(this@DictateAccessibilityService)
            val result = withContext(Dispatchers.IO) {
                // Dangling silence is what Whisper turns into doubled output
                // and a trailing "Thank you."; trim it before upload. The
                // upload file stays untouched on any failure (see
                // trimForUpload), so this can only make things faster.
                val toSend = trimForUpload(upload)
                try {
                    runCatching { GroqClient.transcribe(toSend, store.get()) }
                        .map { raw ->
                            // Insertion waits for the proofread; the button stays in
                            // the TRANSCRIBING phase through this. Proofreader never
                            // throws; it returns the raw transcript on any failure.
                            if (raw.isBlank()) raw
                            else {
                                Proofreader.process(
                                    raw,
                                    WordReplacements.cached(this@DictateAccessibilityService),
                                    Templates.activePrompt(this@DictateAccessibilityService),
                                    store.proofreadModel(),
                                    store.proofreadEndpoint(),
                                    store.get().apiKey,
                                )
                            }
                        }
                } finally {
                    if (toSend !== upload) toSend.delete()
                }
            }
            result.fold(
                onSuccess = { text ->
                    Log.i(TAG, "groq status=200 chars=${text.length}")
                    if (text.isBlank()) {
                        toast("No speech heard")
                    } else {
                        onInsertResult(inserted = insertTranscript(text), transcript = text)
                    }
                },
                onFailure = { e ->
                    Log.w(TAG, "groq failed: ${e.message}")
                    toast(e.message ?: "Transcription failed")
                },
            )
            recorded?.delete()
            phase = Phase.IDLE
            paintButton()
            syncButton()
        }
    }

    private fun chooseUpload(recorded: File?): File? {
        fixtureFile()?.let {
            Log.i(TAG, "groq source=fixture name=${it.name}")
            return it
        }
        Log.i(TAG, "groq source=mic")
        return recorded?.takeIf { it.isFile && it.length() > 0L }
    }

    /**
     * m4a uploads get dangling silence trimmed off first (mic recordings are
     * always m4a; so is the e2e AAC fixture; the WAV fixtures e2e makes are
     * PCM and cannot be re-muxed, so they pass through). Returns the original
     * file whenever trimming cannot run or finds nothing to remove.
     */
    private fun trimForUpload(upload: File): File {
        if (!upload.name.endsWith(".m4a")) return upload
        val trimmed = File(cacheDir, "dictate-trimmed.m4a")
        return if (SilenceTrim.trim(upload, trimmed)) trimmed else {
            trimmed.delete()
            upload
        }
    }

    /**
     * Debug builds only, for e2e. When this marker file exists, the target
     * field pretends to reject the text commit; set text reports failure
     * and the paste action is refused; which is the production failure the
     * clipboard fallback exists for. Release builds never read these files.
     */
    private fun e2eFailInsert(): Boolean {
        if (!BuildConfig.DEBUG) return false
        return File(filesDir, E2E_FAIL_MARKER).isFile
    }

    /**
     * Debug builds only. A headless emulator is booted with no microphone, so
     * the end-to-end run can drop a known clip here. The release app never
     * reads these files.
     */
    private fun fixtureFile(): File? {
        if (!BuildConfig.DEBUG) return null
        if (!File(filesDir, FIXTURE_MARKER).isFile) return null
        return listOf("e2e-fixture.m4a", "e2e-fixture.wav")
            .map { File(filesDir, it) }
            .firstOrNull { it.isFile && it.length() > 0L }
    }

    private fun stopRecorderQuietly() {
        recorder?.apply { runCatching { reset() }; runCatching { release() } }
        recorder = null
    }

    /**
     * Transient, non-ducking focus while the mic is live: a player holding
     * focus pauses outright instead of fading (GAIN_TRANSIENT, never
     * MAY_DUCK; the fade belongs to the playing app). Requested when
     * recording starts and abandoned on every end path (tap, timeout,
     * error, service destroyed) so the paused player can resume. Nothing
     * to do on loss events while recording: we hold focus briefly and
     * never re-play it.
     */
    private val audioFocusRequest: AudioFocusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener { }
            .build()
    }

    private fun requestAudioFocus() {
        if (audioFocusHeld) return
        val manager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioFocusHeld =
            manager.requestAudioFocus(audioFocusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        Log.i(TAG, "audio focus request granted=$audioFocusHeld")
    }

    private fun abandonAudioFocus() {
        if (!audioFocusHeld) return
        val manager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        manager.abandonAudioFocusRequest(audioFocusRequest)
        audioFocusHeld = false
        Log.i(TAG, "audio focus abandoned")
    }

    /**
     * Insertion outcome for one dictation. A success leaves the field (and
     * the clipboard) alone; a failure puts the exact text insertion was
     * attempted with on the clipboard so it can be pasted by hand, and says
     * so. The clipboard is touched on the failure path only.
     */
    private fun onInsertResult(inserted: Boolean, transcript: String) {
        val fallback = InsertFallback.clipboardText(inserted = inserted, transcript = transcript) ?: return
        copyForManualPaste(fallback)
        toast(InsertFallback.TOAST)
    }

    private fun copyForManualPaste(text: String) {
        getSystemService(ClipboardManager::class.java)?.let { cm ->
            cm.setPrimaryClip(ClipData.newPlainText("dictation", text))
            Log.i(TAG, "dictated text copied to clipboard for manual paste: $text")
        }
    }

    private suspend fun insertTranscript(transcript: String): Boolean {
        val node = findTarget() ?: run {
            Log.w(TAG, "no editable target")
            return false
        }
        return try {
            if (tryCommitText(node, transcript)) true
            else if (trySetText(node, transcript)) true
            else if (node.isPassword) false
            else tryPaste(node, transcript)
        } finally {
            node.recycle()
        }
    }

    /**
     * Insert through the focused field's IME connection (commitText at the real
     * cursor). This is the channel every keyboard uses, so the IME's own mirror
     * of the field stays consistent; unlike ACTION_SET_TEXT, which rewrites the
     * whole buffer through the IME session and lets the keyboard's stale shadow
     * revert or misplace the edit (the wrong-position dictation bug).
     *
     * The connection accessor is a hidden framework API (an a11y service has no
     * public commitText), so it is reached reflectively; if enforcement blocks it
     * or the field has no input connection, the set-text splice below still runs.
     */
    private fun tryCommitText(node: AccessibilityNodeInfo, transcript: String): Boolean {
        val text = transcript.trim()
        if (text.isEmpty()) return false
        if (e2eFailInsert()) {
            Log.i(TAG, "e2e: set text rejected by target")
            return false
        }
        val conn = try {
            AccessibilityNodeInfo::class.java.getMethod("getConnection").invoke(node)
        } catch (e: Exception) {
            Log.i(TAG, "commit text: no connection accessor (${e.javaClass.simpleName})")
            null
        } ?: return false
        return try {
            val before = runCatching {
                conn.javaClass
                    .getMethod("getTextBeforeCursor", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                    .invoke(conn, 1, 0) as? CharSequence
            }.getOrNull()?.toString().orEmpty()
            val committed = conn.javaClass
                .getMethod("commitText", CharSequence::class.java, Int::class.javaPrimitiveType)
                .invoke(conn, spaced(text, before), 1) as? Boolean ?: false
            node.refresh()
            val needle = text.take(24)
            val now = node.text?.toString().orEmpty()
            if (!committed || (needle.isNotEmpty() && !now.contains(needle))) {
                Log.i(TAG, "commit text did not reach the field (committed=$committed)")
                return false
            }
            Log.i(TAG, "inserted via commit text: $text")
            true
        } catch (e: Exception) {
            Log.w(TAG, "commit text unavailable: ${e.javaClass.simpleName}")
            false
        }
    }

    /** Auto-space, mirroring DictationText: no leading space right after whitespace
     *  or at the start of the field, one space before a word otherwise. [before] is
     *  the character immediately left of the caret (empty when unavailable). */
    private fun spaced(text: String, before: String): String {
        if (text.isEmpty() || !text.first().isLetterOrDigit()) return text
        return if (before.isBlank() || before.last().isWhitespace()) text else " $text"
    }

    private fun findTarget(): AccessibilityNodeInfo? {
        val wins = windows ?: return null
        var result: AccessibilityNodeInfo? = null
        try {
            val apps = wins.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            val ordered = apps.sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isActive }
                    .thenByDescending { it.isFocused }
                    .thenByDescending { it.layer },
            )
            val tracked = trackedUsable()
            for (win in ordered) {
                val root = win.root ?: continue
                val found = pickEditable(root, tracked, win.isFocused)
                // pickEditable returns owned copies, never root itself.
                root.recycle()
                Log.i(
                    TAG,
                    "target: window active=${win.isActive} focused=${win.isFocused} layer=${win.layer} " +
                        "pick=${found?.let { describe(it) } ?: "none"}",
                )
                if (found != null) {
                    result = found
                    break
                }
                // A window whose input focus holds an unwritable field ends
                // the search: taking another window's (or another field's)
                // editable node would repeat the wrong-field bug.
                if (focusedRefused) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "find target", e)
        } finally {
            wins.forEach { runCatching { it.recycle() } }
        }
        return result
    }

    /** Set by [pickEditable] when the window holds input focus on a field
     *  this service cannot write: the search must not continue elsewhere. */
    private var focusedRefused = false

    private fun pickEditable(
        root: AccessibilityNodeInfo,
        trackedUsable: Boolean,
        windowFocused: Boolean,
    ): AccessibilityNodeInfo? {
        focusedRefused = false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null) {
            Log.i(TAG, "focus probe: ${describe(focused)}")
            val acceptable = acceptsText(focused)
            var match: AccessibilityNodeInfo? = null
            var viaSubtree = false
            var viaAncestor = false
            if (acceptable) {
                match = copyOf(focused)
            } else {
                walk(focused)?.let {
                    match = it
                    viaSubtree = true
                }
                if (match == null) walkUpEditable(focused)?.let {
                    match = it
                    viaAncestor = true
                }
            }
            focused.recycle()
            val decision = decideTarget(
                TargetProbe(
                    focusedFound = true,
                    focusedAcceptable = acceptable,
                    focusedSubtreeAcceptable = viaSubtree,
                    focusedAncestorAcceptable = viaAncestor,
                    trackedUsable = trackedUsable,
                    windowFocused = windowFocused,
                ),
            )
            Log.i(TAG, "target decision: $decision")
            if (match == null) focusedRefused = true
            return match
        }
        val editableCount = countEditables(root)
        val decision = decideTarget(
            TargetProbe(
                focusedFound = false,
                trackedUsable = trackedUsable,
                windowFocused = windowFocused,
                editableCount = editableCount,
            ),
        )
        Log.i(TAG, "target decision: $decision (no input focus, editables=$editableCount)")
        return when (decision) {
            TargetDecision.TRACKED -> trackedFocused?.let { copyOf(it) }
            TargetDecision.SOLE_FIELD -> walk(root)
            else -> null
        }
    }

    /** Owned copy of the nearest editable ANCESTOR, or null. Focus often
     *  sits on an inner editor view whose editable container is what
     *  actually holds the text; the chain nodes are recycled as climbed. */
    private fun walkUpEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var parent = node.getParent()
        while (parent != null) {
            if (acceptsText(parent)) {
                val copy = copyOf(parent)
                parent.recycle()
                return copy
            }
            val grand = parent.getParent()
            parent.recycle()
            parent = grand
        }
        return null
    }

    /** Editable fields on the window subtree, capped at 2; the count only
     *  distinguishes zero, one, and many. */
    private fun countEditables(node: AccessibilityNodeInfo): Int {
        var count = if (acceptsText(node)) 1 else 0
        if (count >= 2) return count
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            count += countEditables(child)
            child.recycle()
            if (count >= 2) return count
        }
        return count
    }

    /** Read-only one-line identity for target-selection logs. */
    private fun describe(node: AccessibilityNodeInfo): String {
        return "${node.className?.toString()?.substringAfterLast('.')} vid=${node.viewIdResourceName} " +
            "edit=${node.isEditable} setText=${hasAction(node, AccessibilityNodeInfo.ACTION_SET_TEXT)} " +
            "paste=${hasAction(node, AccessibilityNodeInfo.ACTION_PASTE)} " +
            "sel=${node.textSelectionStart}..${node.textSelectionEnd} " +
            "text=${node.text?.toString()?.take(24) ?: "null"}"
    }

    /** Owned copy. Callers recycle every child, so a returned match must not be that child. */
    private fun walk(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = if (acceptsText(child)) copyOf(child) else walk(child)
            child.recycle()
            if (match != null) return match
        }
        return null
    }

    private fun copyOf(node: AccessibilityNodeInfo): AccessibilityNodeInfo =
        AccessibilityNodeInfo.obtain(node)

    private fun acceptsText(node: AccessibilityNodeInfo): Boolean {
        return node.isEditable || hasAction(node, AccessibilityNodeInfo.ACTION_SET_TEXT)
    }

    private fun hasAction(node: AccessibilityNodeInfo, id: Int): Boolean {
        return node.actionList.any { it.id == id }
    }

    private suspend fun trySetText(node: AccessibilityNodeInfo, transcript: String): Boolean {
        if (e2eFailInsert()) {
            Log.i(TAG, "e2e: set text rejected by target")
            return false
        }
        if (!hasAction(node, AccessibilityNodeInfo.ACTION_SET_TEXT)) return false
        node.refresh()
        val hinting = node.isShowingHintText
        val existing = if (hinting) "" else node.text?.toString().orEmpty()
        val start = if (hinting || node.textSelectionStart < 0) existing.length else node.textSelectionStart
        val end = if (hinting || node.textSelectionEnd < 0) existing.length else node.textSelectionEnd
        val inserted = DictationText.insert(existing, start, end, transcript)
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                inserted.text,
            )
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        // Move the caret only after the target has recomposed around the new
        // buffer. Compose's SetSelection handler applies the requested
        // selection to the field value captured by its semantics; dispatch it
        // immediately and it re-writes the pre-edit buffer over the insertion
        // (the "dictation lands at the wrong position" bug: the transcript
        // spliced into whatever text sat at that offset when the snapshot was
        // taken). A short settle also lets the keyboard's own re-sync run, so
        // the selection sticks to the inserted text's end.
        delay(SET_SELECTION_DELAY_MS)
        val sel = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, inserted.caret)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, inserted.caret)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        node.refresh()
        val needle = transcript.trim().take(24)
        var now = node.text?.toString().orEmpty()
        if (needle.isNotEmpty() && !now.contains(needle)) {
            // The field may still be mid-recomposition (and mid IME re-sync)
            // when the first refresh lands; give it one more beat before
            // declaring the insertion lost.
            delay(VERIFY_SETTLE_MS)
            node.refresh()
            now = node.text?.toString().orEmpty()
        }
        if (needle.isNotEmpty() && !now.contains(needle)) {
            Log.i(TAG, "set text reported success but the field did not change")
            return false
        }
        Log.i(TAG, "inserted via set text: ${inserted.text}")
        return true
    }

    private fun tryPaste(node: AccessibilityNodeInfo, transcript: String): Boolean {
        // Under the e2e fail marker the paste action is treated as offered
        // even when the field does not advertise it, so the whole paste
        // path; clip set on the system clipboard, commit refused, pending
        // restore of the old clip; runs deterministically.
        if (!e2eFailInsert() && !hasAction(node, AccessibilityNodeInfo.ACTION_PASTE)) return false
        val cm = getSystemService(ClipboardManager::class.java)
        val previous = cm.primaryClip
        val clip = ClipData.newPlainText("dictation", transcript.trim())
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        cm.setPrimaryClip(clip)
        val ok = if (e2eFailInsert()) {
            Log.i(TAG, "e2e: paste rejected by target")
            false
        } else {
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
        if (ok) {
            Log.i(TAG, "inserted via paste: ${transcript.trim()}")
            // The dictation lives in the field now; give the user their
            // previous clipboard back.
            handler.postDelayed({
                runCatching {
                    if (previous != null) cm.setPrimaryClip(previous) else cm.clearPrimaryClip()
                }
            }, 500)
        }
        // On failure nothing is scheduled: the paste clip stays until
        // onInsertResult rewrites it with the exact untrimmed transcript,
        // so the delayed restore cannot clobber the fallback.
        return ok
    }

    private fun ensureNotificationChannel() {
        val manager = NotificationManagerCompat.from(this)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(getString(R.string.channel_dictation))
                    .build(),
            )
        }
    }

    private fun buildNotification(): android.app.Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.notif_listening))
            .setOngoing(true)
            .build()

    private fun enterForeground() {
        if (foreground) return
        ensureNotificationChannel()
        val notification = prebuiltNotification ?: buildNotification()
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
        foreground = true
    }

    private fun leaveForeground() {
        if (!foreground) return
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foreground = false
    }

    private fun toast(message: String) {
        handler.post { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    }

    private fun logIme(ime: Rect?) {
        val line = if (ime == null) "ime hidden" else "ime visible bounds=$ime"
        if (line != lastImeLog) {
            lastImeLog = line
            Log.i(TAG, line)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buttonSizePx(): Int = dp(SettingsStore(this).buttonSizeDp())

    private fun applyButtonPadding(view: ImageView) {
        val pad = dp(SettingsStore.paddingDp(SettingsStore(this).buttonSizeDp()))
        view.setPadding(pad, pad, pad, pad)
    }

    private fun onSizePrefChanged() {
        if (dragging) return
        val newSize = buttonSizePx()
        val view = button
        if (view == null) {
            appliedSizePx = newSize
            return
        }
        applyButtonPadding(view)
        if (!buttonAdded) {
            appliedSizePx = newSize
            return
        }
        if (SettingsStore(this).buttonAnchor() != null && appliedSizePx > 0) {
            val margin = dp(10)
            val metrics = overlayWindowManager().currentWindowMetrics
            val screen = metrics.bounds
            val status = metrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
                .top
            val kept = ButtonPlacement.keepCenter(
                oldX = currentX,
                oldY = currentY,
                oldSize = appliedSizePx,
                newSize = newSize,
                screenWidth = screen.width(),
                screenHeight = screen.height(),
                statusTop = status,
                margin = margin,
            )
            currentX = kept.x
            currentY = kept.y
            lastButtonLog = null
            applyLayout(view, newSize, "size")
        } else {
            lastButtonLog = null
            appliedSizePx = newSize
            syncButton()
        }
    }

    companion object {
        private const val TAG = "KeyboardDictate"
        const val WINDOW_TITLE = "KeyboardDictateButton"
        private const val CHANNEL = "dictation"
        private const val NOTIF_ID = 7
        private const val MIN_IME_DP = 80
        private const val SETTLE_MS = 280L

        /** Periodic pull cadence while the accessibility service lives. */
        private const val PERIODIC_SYNC_MS = 15 * 60 * 1000L
        private const val HIDE_CONFIRM_MS = 150L
        private const val MAX_RECORD_MS = 600_000
        private const val FIXTURE_RECORD_MS = 1_000L
        private const val SET_SELECTION_DELAY_MS = 250L
        private const val VERIFY_SETTLE_MS = 250L
        const val FIXTURE_MARKER = "e2e-use-fixture"
        const val E2E_FAIL_MARKER = "e2e-fail-insert"
    }
}
