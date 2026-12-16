package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "JarvisAccessibility"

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

        val label = target.text?.toString()?.takeIf { it.isNotBlank() }
            ?: target.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: trimmed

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
                return Result.success("Tapped '$label'.")
            }
        }

        return Result.failure(IllegalStateException("Found '$label' but could not tap it."))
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

    fun readVisibleElements(maxItems: Int = 25): List<String> {
        val results = LinkedHashSet<String>()
        val roots = collectRootNodes()
        for (root in roots) {
            collectVisibleLabels(root, results, maxItems)
            if (results.size >= maxItems) break
        }
        return results.toList()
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

    private fun findMatchingNode(
        node: AccessibilityNodeInfo?,
        queryLower: String,
        onCandidate: (AccessibilityNodeInfo, Boolean) -> Unit
    ) {
        if (node == null || !node.isVisibleToUser) return
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()

        val exact = text.equals(queryLower, ignoreCase = true) ||
            desc.equals(queryLower, ignoreCase = true)
        val partial = !exact && (
            text.lowercase().contains(queryLower) ||
                desc.lowercase().contains(queryLower)
            )

        if (exact || partial) {
            onCandidate(node, exact)
        }

        for (i in 0 until node.childCount) {
            findMatchingNode(node.getChild(i), queryLower, onCandidate)
        }
    }

    private fun collectVisibleLabels(
        node: AccessibilityNodeInfo?,
        out: MutableSet<String>,
        maxItems: Int
    ) {
        if (node == null || out.size >= maxItems || !node.isVisibleToUser) return
        val label = node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
        if (label != null) {
            val tag = if (node.isClickable) "[clickable] $label" else label
            out.add(tag.take(60))
        }
        for (i in 0 until node.childCount) {
            collectVisibleLabels(node.getChild(i), out, maxItems)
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
