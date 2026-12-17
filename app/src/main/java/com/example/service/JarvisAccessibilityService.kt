package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "JarvisAccessibility"

data class ScreenElementInfo(
    val type: String,
    val label: String,
    val centerX: Int,
    val centerY: Int,
    val isClickable: Boolean,
    val isEditable: Boolean
) {
    fun toFormattedLine(): String = "[$type] '$label' at (x=$centerX, y=$centerY)"
}

class JarvisAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        Log.i(TAG, "Jarvis Accessibility Service connected.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Window state is queried on demand when Jarvis executes a screen action.
    }

    override fun onInterrupt() {
        Log.w(TAG, "Jarvis Accessibility Service interrupted.")
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        super.onDestroy()
    }

    /**
     * Dispatches a single tap on a neutral empty screen area (15% width, 22% height)
     * clear of the top-center floating avatar and bottom Assistant popup card.
     */
    suspend fun dispatchNeutralScreenDismissTap(): Boolean {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels * 0.15f
        val y = metrics.heightPixels * 0.22f
        val ok = dispatchTapGesture(x, y)
        Log.i(TAG, "Auto-dismiss neutral tap at (${x.toInt()}, ${y.toInt()}) -> $ok")
        return ok
    }

    suspend fun tapNodeByText(query: String): Result<String> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            return Result.failure(IllegalArgumentException("No target label was provided to tap."))
        }

        val roots = collectRootNodes()
        if (roots.isEmpty()) {
            return Result.failure(IllegalStateException("Could not read active window content."))
        }

        var exactMatch: AccessibilityNodeInfo? = null
        var partialMatch: AccessibilityNodeInfo? = null

        for (root in roots) {
            findMatchingNode(root, trimmed.lowercase()) { node, isExact ->
                if (isExact && exactMatch == null) {
                    exactMatch = node
                } else if (!isExact && partialMatch == null) {
                    partialMatch = node
                }
            }
            if (exactMatch != null) break
        }

        val target = exactMatch ?: partialMatch
            ?: return Result.failure(IllegalStateException("Could not find '$trimmed' on the current screen."))

        val label = extractNodeLabel(target) ?: trimmed

        // First try clicking the node or its nearest clickable parent.
        var clickableNode: AccessibilityNodeInfo? = target
        while (clickableNode != null && !clickableNode.isClickable) {
            clickableNode = clickableNode.parent
        }
        if (clickableNode != null && clickableNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return Result.success("Tapped '$label'.")
        }

        // Fallback to dispatching a gesture tap at the node's center bounds.
        val rect = Rect()
        target.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
            val tapped = dispatchTapGesture(rect.centerX().toFloat(), rect.centerY().toFloat())
            if (tapped) {
                return Result.success("Tapped '$label' at (${rect.centerX()}, ${rect.centerY()}).")
            }
        }

        return Result.failure(IllegalStateException("Found '$label' but could not tap it."))
    }

    suspend fun tapCoordinates(x: Int, y: Int): Result<String> {
        val metrics = resources.displayMetrics
        val clampedX = x.coerceIn(1, (metrics.widthPixels - 1).coerceAtLeast(1)).toFloat()
        val clampedY = y.coerceIn(1, (metrics.heightPixels - 1).coerceAtLeast(1)).toFloat()
        val tapped = dispatchTapGesture(clampedX, clampedY)
        return if (tapped) {
            Result.success("Tapped coordinates (${clampedX.toInt()}, ${clampedY.toInt()}).")
        } else {
            Result.failure(IllegalStateException("Gesture tap failed at ($x, $y)."))
        }
    }

    suspend fun tapPercent(xPercent: Float, yPercent: Float): Result<String> {
        val metrics = resources.displayMetrics
        val x = (metrics.widthPixels * (xPercent.coerceIn(1f, 99f) / 100f))
        val y = (metrics.heightPixels * (yPercent.coerceIn(1f, 99f) / 100f))
        val tapped = dispatchTapGesture(x, y)
        return if (tapped) {
            Result.success("Tapped screen at ${xPercent.toInt()}%, ${yPercent.toInt()}%.")
        } else {
            Result.failure(IllegalStateException("Gesture tap failed at (${xPercent.toInt()}%, ${yPercent.toInt()}%)."))
        }
    }

    suspend fun typeText(
        targetLabel: String,
        text: String,
        submit: Boolean
    ): Result<String> {
        val roots = collectRootNodes()
        if (roots.isEmpty()) {
            return Result.failure(IllegalStateException("Could not read active window content to locate input box."))
        }

        val targetNode = findTargetInputNode(roots, targetLabel.trim())
            ?: return Result.failure(
                IllegalStateException("Could not find an input field matching '${targetLabel.ifBlank { "focused/editable box" }}'.")
            )

        // Focus and tap the target input box so native and WebView editors activate properly.
        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val rect = Rect()
        targetNode.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
            dispatchTapGesture(rect.centerX().toFloat(), rect.centerY().toFloat())
            delay(200L)
        }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var entered = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        // Clipboard paste fallback for web editors / WebViews where ACTION_SET_TEXT fails
        if (!entered) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("jarvis_text", text))
                val existingLen = targetNode.text?.length ?: 0
                if (existingLen > 0) {
                    val selArgs = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
                    }
                    targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                }
                entered = targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
        }

        if (!entered) {
            return Result.failure(IllegalStateException("Located input box but failed to enter text."))
        }

        var submittedNote = ""
        if (submit) {
            delay(180L)
            var submitted = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                submitted = targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            if (!submitted) {
                // Fallback: look for common submit/search/go button labels if IME_ENTER wasn't handled
                val submitCandidates = listOf("Search", "Go", "Submit", "Send", "Generate", "Create")
                for (candidate in submitCandidates) {
                    if (tapNodeByText(candidate).isSuccess) {
                        submitted = true
                        break
                    }
                }
            }
            submittedNote = if (submitted) " and submitted" else " (submit button not triggered)"
        }

        val labelDesc = extractNodeLabel(targetNode) ?: targetLabel.ifBlank { "input field" }
        return Result.success("Typed into '$labelDesc'$submittedNote.")
    }

    suspend fun scrollScreen(direction: String): Result<String> {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f

        val path = Path()
        val normalized = direction.lowercase().trim()
        when (normalized) {
            "down" -> {
                path.moveTo(cx, h * 0.74f)
                path.lineTo(cx, h * 0.26f)
            }
            "up" -> {
                path.moveTo(cx, h * 0.28f)
                path.lineTo(cx, h * 0.76f)
            }
            "left" -> {
                path.moveTo(w * 0.82f, cy)
                path.lineTo(w * 0.18f, cy)
            }
            "right" -> {
                path.moveTo(w * 0.18f, cy)
                path.lineTo(w * 0.82f, cy)
            }
            else -> return Result.failure(IllegalArgumentException("Unsupported scroll direction: $direction"))
        }

        val stroke = GestureDescription.StrokeDescription(path, 0L, 350L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGestureAwait(gesture)
        return if (ok) {
            Result.success("Scrolled $normalized.")
        } else {
            Result.failure(IllegalStateException("Scroll gesture '$normalized' was cancelled."))
        }
    }

    fun performSystemNavigation(action: String): Result<String> {
        val globalAction = when (action.lowercase().trim()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return Result.failure(IllegalArgumentException("Unsupported navigation action: $action"))
        }
        val ok = performGlobalAction(globalAction)
        return if (ok) {
            Result.success("Performed $action navigation.")
        } else {
            Result.failure(IllegalStateException("System rejected $action action."))
        }
    }

    fun getDetailedScreenElements(maxItems: Int = 45): List<ScreenElementInfo> {
        val results = mutableListOf<ScreenElementInfo>()
        val seenKeys = HashSet<String>()
        val roots = collectRootNodes()
        val rect = Rect()
        for (root in roots) {
            collectDetailedElements(root, results, seenKeys, rect, maxItems)
            if (results.size >= maxItems) break
        }
        return results
    }

    fun readVisibleElements(maxItems: Int = 35): List<String> {
        return getDetailedScreenElements(maxItems).map { it.toFormattedLine() }
    }

    private fun collectRootNodes(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { list.add(it) }
        runCatching {
            windows?.forEach { window ->
                window.root?.let { root ->
                    if (root !in list) list.add(root)
                }
            }
        }
        return list
    }

    private fun findTargetInputNode(
        roots: List<AccessibilityNodeInfo>,
        targetLabel: String
    ): AccessibilityNodeInfo? {
        val queryLower = targetLabel.lowercase()
        var bestExactEditable: AccessibilityNodeInfo? = null
        var bestPartialEditable: AccessibilityNodeInfo? = null
        var bestLabelMatch: AccessibilityNodeInfo? = null
        var focusedEditable: AccessibilityNodeInfo? = null
        var firstEditable: AccessibilityNodeInfo? = null

        for (root in roots) {
            traverseNodes(root) { node ->
                if (!node.isVisibleToUser) return@traverseNodes
                val className = node.className?.toString().orEmpty()
                val isEditable = node.isEditable ||
                    className.contains("EditText", ignoreCase = true) ||
                    className.contains("AutoCompleteTextView", ignoreCase = true)

                if (isEditable) {
                    if (firstEditable == null) firstEditable = node
                    if (node.isFocused && focusedEditable == null) focusedEditable = node
                }

                if (queryLower.isNotBlank()) {
                    val label = extractNodeLabel(node)?.lowercase().orEmpty()
                    val exact = label == queryLower
                    val partial = !exact && label.contains(queryLower)
                    if (exact) {
                        if (isEditable && bestExactEditable == null) bestExactEditable = node
                        else if (bestLabelMatch == null) bestLabelMatch = node
                    } else if (partial) {
                        if (isEditable && bestPartialEditable == null) bestPartialEditable = node
                        else if (bestLabelMatch == null) bestLabelMatch = node
                    }
                }
            }
        }

        val resolved = bestExactEditable ?: bestPartialEditable ?: bestLabelMatch ?: focusedEditable ?: firstEditable
        if (resolved != null && !resolved.isEditable) {
            // If matched node is a label wrapping an editable child, return the editable child if present
            var editableChild: AccessibilityNodeInfo? = null
            traverseNodes(resolved) { child ->
                if (editableChild == null && child.isEditable && child.isVisibleToUser) {
                    editableChild = child
                }
            }
            if (editableChild != null) return editableChild
        }
        return resolved
    }

    private fun traverseNodes(
        node: AccessibilityNodeInfo?,
        visitor: (AccessibilityNodeInfo) -> Unit
    ) {
        if (node == null) return
        visitor(node)
        for (i in 0 until node.childCount) {
            traverseNodes(node.getChild(i), visitor)
        }
    }

    private fun findMatchingNode(
        node: AccessibilityNodeInfo?,
        queryLower: String,
        onCandidate: (AccessibilityNodeInfo, Boolean) -> Unit
    ) {
        if (node == null || !node.isVisibleToUser) return
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim().orEmpty()
        } else ""

        val exact = text.equals(queryLower, ignoreCase = true) ||
            desc.equals(queryLower, ignoreCase = true) ||
            hint.equals(queryLower, ignoreCase = true)
        val partial = !exact && (
            text.lowercase().contains(queryLower) ||
                desc.lowercase().contains(queryLower) ||
                hint.lowercase().contains(queryLower)
            )

        if (exact || partial) {
            onCandidate(node, exact)
        }

        for (i in 0 until node.childCount) {
            findMatchingNode(node.getChild(i), queryLower, onCandidate)
        }
    }

    private fun extractNodeLabel(node: AccessibilityNodeInfo): String? {
        val text = node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
        if (text != null) return text
        val desc = node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
        if (desc != null) return desc
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val hint = node.hintText?.toString()?.trim()?.takeIf { it.isNotBlank() }
            if (hint != null) return hint
        }
        return null
    }

    private fun collectDetailedElements(
        node: AccessibilityNodeInfo?,
        out: MutableList<ScreenElementInfo>,
        seenKeys: MutableSet<String>,
        rect: Rect,
        maxItems: Int
    ) {
        if (node == null || out.size >= maxItems || !node.isVisibleToUser) return

        val className = node.className?.toString().orEmpty()
        val isEditable = node.isEditable ||
            className.contains("EditText", ignoreCase = true) ||
            className.contains("AutoCompleteTextView", ignoreCase = true)
        val label = extractNodeLabel(node)
            ?: if (isEditable) "Input field" else null

        if (label != null) {
            node.getBoundsInScreen(rect)
            if (!rect.isEmpty && rect.width() > 0 && rect.height() > 0) {
                val type = when {
                    isEditable -> "input"
                    className.contains("Button", ignoreCase = true) -> "button"
                    node.isClickable && label.startsWith("http", ignoreCase = true) -> "link"
                    node.isClickable -> "button"
                    else -> "text"
                }
                val cleanLabel = label.take(80)
                val cx = rect.centerX()
                val cy = rect.centerY()
                val dedupKey = "$type|$cleanLabel|${cx / 16}|${cy / 16}"
                if (seenKeys.add(dedupKey)) {
                    out.add(
                        ScreenElementInfo(
                            type = type,
                            label = cleanLabel,
                            centerX = cx,
                            centerY = cy,
                            isClickable = node.isClickable,
                            isEditable = isEditable
                        )
                    )
                }
            }
        }

        for (i in 0 until node.childCount) {
            collectDetailedElements(node.getChild(i), out, seenKeys, rect, maxItems)
            if (out.size >= maxItems) return
        }
    }

    private suspend fun dispatchTapGesture(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAwait(gesture)
    }

    private suspend fun dispatchGestureAwait(gesture: GestureDescription): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    deferred.complete(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    deferred.complete(false)
                }
            },
            null
        )
        if (!dispatched) return false
        return withTimeoutOrNull(2500L) { deferred.await() } ?: false
    }

    companion object {
        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()
    }
}
