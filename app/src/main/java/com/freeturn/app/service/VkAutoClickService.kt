package com.freeturn.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.freeturn.app.domain.proxy.ProxyStore

/**
 * Автонажатие «Продолжить как <Имя>» в браузере: обновлению токена ВК нужна
 * одна кнопка, сессия «Продолжить как» живёт в Chrome. Сервис просыпается
 * только на флаге [ProxyStore.vkAutoClick] - его ставит ProxyService прямо
 * перед открытием браузера и снимает, когда токен вернулся. Без флага сервис
 * мёртв: ни одной чужой кнопки он не нажимает и сам по себе не запускается.
 *
 * Клик идёт не по узлу с текстом, а по ближайшему кликабельному предку (текст
 * может лежать в дочерней вьюхе). Экран входа (пароль) - сигнал, что тихо не
 * выйдет: жать «Продолжить» бессмысленно, пусть решает окно входа приложения.
 */
class VkAutoClickService : AccessibilityService() {

    private var lastClickAt = 0L

    @Volatile private var isRunning = false

    // Цикл опроса: события окон летят только при изменениях, а кнопку надо
    // жать и тогда, когда страница «ожила» позже первого клика. Флаг снят -
    // цикл спит, флаг снова поднят - снова жмёт.
    private val scan = object : Runnable {
        override fun run() {
            try {
                if (isRunning && ProxyStore.vkAutoClick.value) {
                    val now = System.currentTimeMillis()
                    if (now - lastClickAt >= CLICK_COOLDOWN_MS) {
                        val root = rootInActiveWindow
                        if (root != null && tryClick(root)) {
                            lastClickAt = now
                            Log.d(TAG, "autoclick: нажал кнопку входа")
                        }
                    }
                    handler.postDelayed(this, SCAN_PERIOD_MS)
                } else {
                    handler.postDelayed(this, SCAN_IDLE_MS)
                }
            } catch (e: Exception) {
                Log.d(TAG, "autoclick: ${e.message}")
                handler.postDelayed(this, SCAN_IDLE_MS)
            }
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onServiceConnected() {
        serviceInfo = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            notificationTimeout = 300
        }
        isRunning = true
        handler.post(scan)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        isRunning = false
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // Кнопку ведёт цикл [scan]: событиям остаётся только разгон после смены окна.
        if (!isRunning || !ProxyStore.vkAutoClick.value) return
        val now = System.currentTimeMillis()
        if (now - lastClickAt < CLICK_COOLDOWN_MS) return
        if (event.packageName == packageName) return
        val root = rootInActiveWindow ?: return
        if (tryClick(root)) {
            lastClickAt = now
            Log.d(TAG, "autoclick: нажал кнопку входа (событие)")
        }
    }

    override fun onInterrupt() {}

    /** true - кнопка найдена и нажата. Экран входа (пароль) - ничего не жмём. */
    private fun tryClick(root: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = null
        var sawPassword = false

        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (target != null || sawPassword || depth > MAX_DEPTH) return
            val text = node.text?.toString()?.trim().orEmpty()
            if (node.isPassword && node.className == EDITOR_CLASS) sawPassword = true
            if (target == null && text.isNotEmpty()) {
                val hit = when {
                    text.startsWith(CONTINUE_PREFIX) -> true
                    text == OPEN_SHEET || text.startsWith(OPEN_APP_PREFIX) -> true
                    else -> false
                }
                if (hit) target = node
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child, depth + 1)
            }
        }
        walk(root, 0)

        if (sawPassword) return false
        val node = target ?: return false
        val clickNode = if (node.isClickable) node else clickableAncestor(node) ?: node
        return clickNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node.parent
        var hops = 0
        while (current != null && hops < 5) {
            if (current.isClickable) return current
            current = current.parent
            hops++
        }
        return null
    }

    private companion object {
        const val TAG = "VkAuth"

        /** Кулдаун: VK ID перерисовывает окно часто, жать чаще бессмысленно. */
        const val CLICK_COOLDOWN_MS = 2_500L

        /** Период цикла при активном флаге. */
        const val SCAN_PERIOD_MS = 1_500L

        /** Период цикла, когда флаг снят. */
        const val SCAN_IDLE_MS = 3_000L

        const val MAX_DEPTH = 25

        const val CONTINUE_PREFIX = "Продолжить"

        /** Chrome: шторка «Открыть в приложении?» после redirect'а на схему. */
        const val OPEN_SHEET = "Открыть"
        const val OPEN_APP_PREFIX = "Открыть приложение"

        val EDITOR_CLASS = android.widget.EditText::class.java.name
    }
}
