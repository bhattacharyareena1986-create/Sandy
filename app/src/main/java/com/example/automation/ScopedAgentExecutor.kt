package com.example.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pillar 2 (Mode 2) — Opt-In Task-Scoped Phone Control Agent.
 *
 * Security & Safety Invariants:
 * - Runs ONLY when explicitly started by the user for a declared [AgentTaskPlan].
 * - Enforces a hard [AgentTaskPlan.allowedPackages] allowlist BEFORE every click, paste,
 *   setText, scroll, or gesture.
 * - Immediately pauses and announces in the user's active language when encountering
 *   password fields (`isPassword`), CAPTCHAs, Google Sign-In / 2FA / OTP, permission dialogs,
 *   or payment screens.
 * - Supports instant cancellation (`< 200ms`) via [stopImmediately].
 */
sealed class AgentTaskStep(val label: String) {
    data class InputText(val targetHint: String, val text: String, val labelOverride: String? = null) :
        AgentTaskStep(labelOverride ?: "Entering text")

    data class ClickByText(val matchText: String, val labelOverride: String? = null) :
        AgentTaskStep(labelOverride ?: "Tapping '$matchText'")

    data class Scroll(val forward: Boolean = true, val labelOverride: String? = null) :
        AgentTaskStep(labelOverride ?: if (forward) "Scrolling down" else "Scrolling up")

    data class WaitForStableText(val stableDurationMs: Long = 2_500L, val maxWaitMs: Long = 60_000L) :
        AgentTaskStep("Verifying output stability")
}

data class AgentTaskPlan(
    val taskId: String,
    val label: String,
    val allowedPackages: Set<String>,
    val steps: List<AgentTaskStep>
)

enum class AgentExecutionState {
    IDLE,
    RUNNING,
    PAUSED_SENSITIVE_SCREEN,
    PAUSED_OFF_ALLOWLIST,
    PAUSED_BY_USER,
    COMPLETED,
    ABORTED,
    ERROR
}

data class AgentStatusSnapshot(
    val state: AgentExecutionState = AgentExecutionState.IDLE,
    val taskLabel: String = "",
    val currentStepIndex: Int = 0,
    val totalSteps: Int = 0,
    val stepMessage: String = "",
    val activePackage: String = "",
    val pauseReasonMessage: String? = null
)

object ScopedAgentSafetyGuard {

    private val SENSITIVE_KEYWORDS = listOf(
        "password", "passcode", "sign in", "log in", "login", "2-step", "2fa",
        "two-factor", "verification code", "enter otp", "otp", "captcha",
        "i'm not a robot", "verify you are human", "security check",
        "credit card", "debit card", "cvv", "pay now", "confirm payment",
        "allow access", "grant permission", "accounts.google.com"
    )

    fun isPackageAllowed(activePackage: String?, allowedPackages: Set<String>): Boolean {
        if (allowedPackages.isEmpty()) return false
        val pkg = activePackage?.trim().orEmpty()
        if (pkg.isEmpty()) return false
        return allowedPackages.any { it.equals(pkg, ignoreCase = true) }
    }

    fun containsSensitiveText(visibleTexts: Iterable<String>): Boolean {
        for (raw in visibleTexts) {
            val lower = raw.lowercase()
            if (SENSITIVE_KEYWORDS.any { it in lower }) return true
        }
        return false
    }

    fun sensitiveScreenAnnouncement(languageTag: String): String = when {
        languageTag.startsWith("bn", ignoreCase = true) ->
            "লগইন বা ভেরিফিকেশন স্ক্রিন এসেছে, দয়া করে নিজে কমপ্লিট করে Resume চাপো।"
        languageTag.startsWith("hi", ignoreCase = true) ->
            "लॉगिन या वेरिफिकेशन स्क्रीन आई है, कृपया खुद पूरा करके Resume दबाएं।"
        else ->
            "A login, verification, or payment screen appeared. Please complete it manually and tap Resume."
    }

    fun offAllowlistAnnouncement(languageTag: String, pkg: String): String = when {
        languageTag.startsWith("bn", ignoreCase = true) ->
            "অনুমোদিত অ্যাপের বাইরে ($pkg) চলে গেছে। এজেন্ট পজ করা হয়েছে।"
        languageTag.startsWith("hi", ignoreCase = true) ->
            "अनुमत ऐप से बाहर ($pkg) चले गए हैं। एजेंट पॉज़ किया गया है।"
        else ->
            "Left the allowed app ($pkg). Agent paused for your safety."
    }
}

/**
 * Thread-safe bridge connecting [com.example.multimodal.testing.recorder.QaAccessibilityService]
 * with [ScopedAgentExecutor] WITHOUT affecting existing [com.example.multimodal.testing.recorder.QaEventSessionBridge].
 */
object ScopedAgentSessionBridge {
    private val agentActive = AtomicBoolean(false)

    @Volatile
    private var serviceRef: WeakReference<AccessibilityService>? = null

    @Volatile
    private var latestWindowPackage: String = ""

    fun attachService(service: AccessibilityService) {
        serviceRef = WeakReference(service)
    }

    fun detachService() {
        serviceRef = null
    }

    fun getService(): AccessibilityService? = serviceRef?.get()

    fun setAgentActive(active: Boolean) {
        agentActive.set(active)
    }

    fun isAgentActive(): Boolean = agentActive.get()

    fun onWindowEvent(event: AccessibilityEvent?) {
        if (!agentActive.get() || event == null) return
        val pkg = event.packageName?.toString()?.trim().orEmpty()
        if (pkg.isNotEmpty()) {
            latestWindowPackage = pkg
        }
    }

    fun currentPackage(): String {
        val rootPkg = runCatching { serviceRef?.get()?.rootInActiveWindow?.packageName?.toString() }.getOrNull()
        return rootPkg?.takeIf { it.isNotBlank() } ?: latestWindowPackage
    }
}

class ScopedAgentExecutor(
    private val context: Context,
    private val overlayController: AgentOverlayController? = null,
    private val onVoiceAnnouncement: (String) -> Unit = {},
    private val languageTagProvider: () -> String = { "en-IN" },
    private val activeEngineBadgeProvider: () -> String = { "" }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null
    private val pausedFlag = AtomicBoolean(false)

    private val _status = MutableStateFlow(AgentStatusSnapshot())
    val status: StateFlow<AgentStatusSnapshot> = _status.asStateFlow()

    fun startPlan(plan: AgentTaskPlan) {
        stopImmediately()
        if (plan.allowedPackages.isEmpty() || plan.steps.isEmpty()) {
            _status.value = AgentStatusSnapshot(
                state = AgentExecutionState.ERROR,
                taskLabel = plan.label,
                stepMessage = "Task plan requires an explicit package allowlist and at least one step."
            )
            return
        }
        pausedFlag.set(false)
        ScopedAgentSessionBridge.setAgentActive(true)
        overlayController?.show(
            stepText = "Step 1/${plan.steps.size}: Starting...",
            isPaused = false,
            onTogglePause = { togglePauseResume() },
            onStop = { stopImmediately() }
        )

        activeJob = scope.launch {
            try {
                for ((index, step) in plan.steps.withIndex()) {
                    val stepNum = index + 1
                    updateStepStatus(plan, stepNum, "Step $stepNum/${plan.steps.size}: ${step.label}")

                    awaitIfPausedOrUnsafe(plan)

                    val ok = when (step) {
                        is AgentTaskStep.InputText -> executeInputText(plan, step)
                        is AgentTaskStep.ClickByText -> executeClickByText(plan, step)
                        is AgentTaskStep.Scroll -> executeScroll(plan, step)
                        is AgentTaskStep.WaitForStableText -> executeWaitForStable(plan, step)
                    }
                    if (!ok) {
                        awaitIfPausedOrUnsafe(plan)
                    }
                    delay(250L)
                }
                _status.update {
                    it.copy(
                        state = AgentExecutionState.COMPLETED,
                        stepMessage = "Completed ${plan.steps.size}/${plan.steps.size} steps."
                    )
                }
                onVoiceAnnouncement("Task steps completed.")
            } catch (_: CancellationException) {
                _status.update { it.copy(state = AgentExecutionState.ABORTED, stepMessage = "Stopped by user.") }
            } catch (t: Throwable) {
                _status.update {
                    it.copy(
                        state = AgentExecutionState.ERROR,
                        stepMessage = t.localizedMessage ?: "Agent encountered an error."
                    )
                }
            } finally {
                ScopedAgentSessionBridge.setAgentActive(false)
                overlayController?.dismiss()
            }
        }
    }

    fun togglePauseResume() {
        val current = _status.value.state
        if (current == AgentExecutionState.RUNNING) {
            pausedFlag.set(true)
            _status.update { it.copy(state = AgentExecutionState.PAUSED_BY_USER, stepMessage = "Paused by user.") }
            overlayController?.update(stepText = "Paused — tap Resume", isPaused = true)
        } else if (current == AgentExecutionState.PAUSED_BY_USER ||
            current == AgentExecutionState.PAUSED_SENSITIVE_SCREEN ||
            current == AgentExecutionState.PAUSED_OFF_ALLOWLIST
        ) {
            pausedFlag.set(false)
            _status.update { it.copy(state = AgentExecutionState.RUNNING, pauseReasonMessage = null) }
            overlayController?.update(stepText = _status.value.stepMessage.ifBlank { "Resuming..." }, isPaused = false)
        }
    }

    /**
     * Hard kill switch (< 200ms): cancels coroutine job, clears agent bridge, and dismisses overlay.
     */
    fun stopImmediately() {
        pausedFlag.set(false)
        activeJob?.cancel()
        activeJob = null
        ScopedAgentSessionBridge.setAgentActive(false)
        overlayController?.dismiss()
        if (_status.value.state != AgentExecutionState.IDLE && _status.value.state != AgentExecutionState.ABORTED) {
            _status.update {
                it.copy(state = AgentExecutionState.ABORTED, stepMessage = "Stopped immediately.")
            }
        }
    }

    private suspend fun awaitIfPausedOrUnsafe(plan: AgentTaskPlan) {
        while (true) {
            val service = ScopedAgentSessionBridge.getService()
            val root = runCatching { service?.rootInActiveWindow }.getOrNull()
            try {
                val activePkg = root?.packageName?.toString()
                if (!ScopedAgentSafetyGuard.isPackageAllowed(activePkg, plan.allowedPackages)) {
                    val msg = ScopedAgentSafetyGuard.offAllowlistAnnouncement(languageTagProvider(), activePkg.orEmpty())
                    if (_status.value.state != AgentExecutionState.PAUSED_OFF_ALLOWLIST) {
                        _status.update {
                            it.copy(
                                state = AgentExecutionState.PAUSED_OFF_ALLOWLIST,
                                activePackage = activePkg.orEmpty(),
                                pauseReasonMessage = msg
                            )
                        }
                        overlayController?.update("Paused: outside allowed app", isPaused = true)
                        onVoiceAnnouncement(msg)
                    }
                    pausedFlag.set(true)
                } else if (root != null && isSensitiveScreen(root)) {
                    val msg = ScopedAgentSafetyGuard.sensitiveScreenAnnouncement(languageTagProvider())
                    if (_status.value.state != AgentExecutionState.PAUSED_SENSITIVE_SCREEN) {
                        _status.update {
                            it.copy(
                                state = AgentExecutionState.PAUSED_SENSITIVE_SCREEN,
                                activePackage = activePkg.orEmpty(),
                                pauseReasonMessage = msg
                            )
                        }
                        overlayController?.update("Paused: login/verification", isPaused = true)
                        onVoiceAnnouncement(msg)
                    }
                    pausedFlag.set(true)
                }
            } finally {
                @Suppress("DEPRECATION")
                runCatching { root?.recycle() }
            }

            if (!pausedFlag.get()) {
                _status.update { it.copy(state = AgentExecutionState.RUNNING, pauseReasonMessage = null) }
                return
            }
            delay(350L)
        }
    }

    private fun executeInputText(plan: AgentTaskPlan, step: AgentTaskStep.InputText): Boolean {
        val service = ScopedAgentSessionBridge.getService() ?: return false
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return false
        try {
            if (!ScopedAgentSafetyGuard.isPackageAllowed(root.packageName?.toString(), plan.allowedPackages)) return false
            if (isSensitiveScreen(root)) return false

            val target = findEditableNode(root, step.targetHint) ?: return false
            try {
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)

                // Attempt ACTION_SET_TEXT first
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.text)
                }
                val setOk = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                target.refresh()
                val updatedText = target.text?.toString().orEmpty()
                if (setOk && updatedText.contains(step.text.take(12))) {
                    return true
                }

                // Fallback for Chrome rich web editors: clipboard paste (while foregrounded)
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("sandy_agent_input", step.text))
                return target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } finally {
                @Suppress("DEPRECATION")
                runCatching { target.recycle() }
            }
        } finally {
            @Suppress("DEPRECATION")
            runCatching { root.recycle() }
        }
    }

    private fun executeClickByText(plan: AgentTaskPlan, step: AgentTaskStep.ClickByText): Boolean {
        val service = ScopedAgentSessionBridge.getService() ?: return false
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return false
        try {
            if (!ScopedAgentSafetyGuard.isPackageAllowed(root.packageName?.toString(), plan.allowedPackages)) return false
            if (isSensitiveScreen(root)) return false

            val matches = root.findAccessibilityNodeInfosByText(step.matchText).orEmpty()
            val node = matches.firstOrNull { it.isClickable } ?: matches.firstOrNull()
            if (node == null) return false
            try {
                val clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if (clicked) return true
                val rect = Rect()
                node.getBoundsInScreen(rect)
                return if (!rect.isEmpty) dispatchTapGesture(service, rect.exactCenterX(), rect.exactCenterY()) else false
            } finally {
                matches.forEach { n ->
                    @Suppress("DEPRECATION")
                    runCatching { n.recycle() }
                }
            }
        } finally {
            @Suppress("DEPRECATION")
            runCatching { root.recycle() }
        }
    }

    private fun executeScroll(plan: AgentTaskPlan, step: AgentTaskStep.Scroll): Boolean {
        val service = ScopedAgentSessionBridge.getService() ?: return false
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return false
        try {
            if (!ScopedAgentSafetyGuard.isPackageAllowed(root.packageName?.toString(), plan.allowedPackages)) return false
            if (isSensitiveScreen(root)) return false

            val dm = context.resources.displayMetrics
            val x = dm.widthPixels * 0.5f
            val startY = if (step.forward) dm.heightPixels * 0.72f else dm.heightPixels * 0.28f
            val endY = if (step.forward) dm.heightPixels * 0.28f else dm.heightPixels * 0.72f
            return dispatchSwipeGesture(service, x, startY, x, endY)
        } finally {
            @Suppress("DEPRECATION")
            runCatching { root.recycle() }
        }
    }

    private suspend fun executeWaitForStable(plan: AgentTaskPlan, step: AgentTaskStep.WaitForStableText): Boolean {
        val startMs = System.currentTimeMillis()
        var lastSnapshot = ""
        var lastChangeMs = startMs
        while (System.currentTimeMillis() - startMs < step.maxWaitMs) {
            awaitIfPausedOrUnsafe(plan)
            val service = ScopedAgentSessionBridge.getService() ?: return false
            val root = runCatching { service.rootInActiveWindow }.getOrNull()
            val textSnap = try {
                if (root != null) collectVisibleTextSummary(root, maxNodes = 60).joinToString(" ") else ""
            } finally {
                @Suppress("DEPRECATION")
                runCatching { root?.recycle() }
            }
            val now = System.currentTimeMillis()
            if (textSnap != lastSnapshot) {
                lastSnapshot = textSnap
                lastChangeMs = now
            } else if (textSnap.isNotEmpty() && now - lastChangeMs >= step.stableDurationMs) {
                return true
            }
            delay(500L)
        }
        return false
    }

    private fun isSensitiveScreen(root: AccessibilityNodeInfo): Boolean {
        var hasPassword = false
        val texts = ArrayList<String>(40)
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14 || texts.size >= 80 || hasPassword) return
            if (node.isPassword) {
                hasPassword = true
                return
            }
            node.text?.toString()?.takeIf { it.isNotBlank() }?.let(texts::add)
            node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(texts::add)
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull()
                if (child != null) {
                    try {
                        walk(child, depth + 1)
                    } finally {
                        @Suppress("DEPRECATION")
                        runCatching { child.recycle() }
                    }
                }
            }
        }
        walk(root, 0)
        return hasPassword || ScopedAgentSafetyGuard.containsSensitiveText(texts)
    }

    private fun collectVisibleTextSummary(root: AccessibilityNodeInfo, maxNodes: Int): List<String> {
        val out = ArrayList<String>(maxNodes)
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 12 || out.size >= maxNodes) return
            node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it.take(80)) }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull()
                if (child != null) {
                    try {
                        walk(child, depth + 1)
                    } finally {
                        @Suppress("DEPRECATION")
                        runCatching { child.recycle() }
                    }
                }
            }
        }
        walk(root, 0)
        return out
    }

    private fun findEditableNode(root: AccessibilityNodeInfo, hint: String): AccessibilityNodeInfo? {
        val lowerHint = hint.trim().lowercase()
        var firstEditable: AccessibilityNodeInfo? = null
        fun walk(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 14) return null
            val isEditable = node.isEditable || node.className?.toString()?.contains("EditText", ignoreCase = true) == true
            if (isEditable) {
                val hintStr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString().orEmpty() else ""
                val combined = "$hintStr ${node.contentDescription?.toString().orEmpty()} ${node.text?.toString().orEmpty()}".lowercase()
                if (lowerHint.isEmpty() || lowerHint in combined) {
                    return AccessibilityNodeInfo.obtain(node)
                }
                if (firstEditable == null) {
                    firstEditable = AccessibilityNodeInfo.obtain(node)
                }
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull()
                if (child != null) {
                    try {
                        val found = walk(child, depth + 1)
                        if (found != null) return found
                    } finally {
                        @Suppress("DEPRECATION")
                        runCatching { child.recycle() }
                    }
                }
            }
            return null
        }
        val exact = walk(root, 0)
        if (exact != null) {
            firstEditable?.let {
                @Suppress("DEPRECATION")
                runCatching { it.recycle() }
            }
            return exact
        }
        return firstEditable
    }

    private fun dispatchTapGesture(service: AccessibilityService, x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        return service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun dispatchSwipeGesture(
        service: AccessibilityService,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float
    ): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
        return service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun updateStepStatus(plan: AgentTaskPlan, stepNum: Int, message: String) {
        _status.update {
            it.copy(
                state = AgentExecutionState.RUNNING,
                taskLabel = plan.label,
                currentStepIndex = stepNum,
                totalSteps = plan.steps.size,
                stepMessage = message
            )
        }
        overlayController?.update(message, isPaused = pausedFlag.get())
    }
}
