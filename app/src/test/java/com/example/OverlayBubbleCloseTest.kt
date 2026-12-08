package com.example

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.example.service.CardDispatchCoordinator
import com.example.service.OverlayBubbleService
import com.example.service.PortalNetworkMonitor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OverlayBubbleCloseTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ShadowSettings.setCanDrawOverlays(true)
        PortalNetworkMonitor.syncBubbleEnabled(context, true)
        PortalNetworkMonitor.clearUserDismissalLock()
        CardDispatchCoordinator.setBubbleRunning(false)
        CardDispatchCoordinator.setPortalBrowserOpen(false)
        CardDispatchCoordinator.setScannerOverlayRunning(false)
    }

    @After
    fun tearDown() {
        PortalNetworkMonitor.clearUserDismissalLock()
        CardDispatchCoordinator.setBubbleRunning(false)
    }

    @Test
    fun `portal notification cooldown blocks immediate respawn after user dismissal`() {
        PortalNetworkMonitor.markUserDismissedCurrentSession(context, "FADHA.NET_40")

        assertTrue(PortalNetworkMonitor.isUserDismissCooldownActive("FADHA.NET_40"))
        assertTrue(PortalNetworkMonitor.isUserDismissCooldownActive(""))
        assertFalse(PortalNetworkMonitor.triggerBubbleFromNotification(context, "FADHA.NET_40"))

        // Genuinely different network is allowed
        assertFalse(PortalNetworkMonitor.isUserDismissCooldownActive("OTHER_WIFI_99"))

        // Explicit user restart clears cooldown lock
        PortalNetworkMonitor.clearUserDismissalLock()
        assertFalse(PortalNetworkMonitor.isUserDismissCooldownActive("FADHA.NET_40"))
    }

    @Test
    fun `close button has 48dp touch target inside 96dp root and closes without opening quick menu`() {
        val controller = Robolectric.buildService(OverlayBubbleService::class.java)
        val service = controller.create().get()

        val root = getField<FrameLayout?>(service, "bubbleRoot")
        val params = getField<WindowManager.LayoutParams?>(service, "layoutParams")
        assertNotNull(root)
        assertNotNull(params)
        root!!
        params!!

        val density = context.resources.displayMetrics.density
        val expectedRootPx = (96 * density).toInt()
        val expectedClosePx = (48 * density).toInt()
        assertEquals(expectedRootPx, params.width)
        assertEquals(expectedRootPx, params.height)

        root.measure(
            View.MeasureSpec.makeMeasureSpec(expectedRootPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(expectedRootPx, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, expectedRootPx, expectedRootPx)

        val closeTarget = root.findViewWithTag<View>("bubble_close_button")
        val mainBubble = root.findViewWithTag<View>("bubble_main_button")
        assertNotNull(closeTarget)
        assertNotNull(mainBubble)
        assertEquals(expectedClosePx, closeTarget.width)
        assertEquals(expectedClosePx, closeTarget.height)

        // Tap near the inner corner edge of the 48dp close touch target (still inside close, overlapping main bubble corner)
        val tapX = closeTarget.left + 3f
        val tapY = closeTarget.bottom - 3f
        dispatchTouch(root, MotionEvent.ACTION_DOWN, tapX, tapY)
        dispatchTouch(root, MotionEvent.ACTION_UP, tapX, tapY)

        assertNull("Bubble root should be removed immediately", getField<Any?>(service, "bubbleRoot"))
        assertNull("Quick menu must NOT open on close tap", getField<Any?>(service, "quickMenuOverlayView"))
        assertFalse("Service running flag should be false after close", CardDispatchCoordinator.isBubbleRunning.value)
        assertTrue("Cooldown lock must prevent immediate re-appearance", PortalNetworkMonitor.isUserDismissCooldownActive())
    }

    @Test
    fun `dragging close button does not move bubble or open quick menu`() {
        val controller = Robolectric.buildService(OverlayBubbleService::class.java)
        val service = controller.create().get()
        val root = getField<FrameLayout>(service, "bubbleRoot")
        val params = getField<WindowManager.LayoutParams>(service, "layoutParams")
        val density = context.resources.displayMetrics.density
        val sizePx = (96 * density).toInt()

        root.measure(
            View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, sizePx, sizePx)

        val closeTarget = root.findViewWithTag<View>("bubble_close_button")
        val startX = params.x
        val startY = params.y
        val centerX = (closeTarget.left + closeTarget.right) / 2f
        val centerY = (closeTarget.top + closeTarget.bottom) / 2f

        dispatchTouch(root, MotionEvent.ACTION_DOWN, centerX, centerY)
        dispatchTouch(root, MotionEvent.ACTION_MOVE, centerX + 50f, centerY + 50f)
        dispatchTouch(root, MotionEvent.ACTION_UP, centerX, centerY)

        assertEquals(startX, params.x)
        assertEquals(startY, params.y)
        assertNull(getField<Any?>(service, "quickMenuOverlayView"))
        assertNull(getField<Any?>(service, "bubbleRoot"))
    }

    @Test
    fun `tapping main bubble opens quick menu and stop action dismisses safely twice`() {
        val controller = Robolectric.buildService(OverlayBubbleService::class.java)
        val service = controller.create().get()
        val root = getField<FrameLayout>(service, "bubbleRoot")
        val density = context.resources.displayMetrics.density
        val sizePx = (96 * density).toInt()

        root.measure(
            View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, sizePx, sizePx)

        val mainBubble = root.findViewWithTag<View>("bubble_main_button")
        val tapX = (mainBubble.left + mainBubble.right) / 2f
        val tapY = mainBubble.bottom - (10f * density)

        dispatchTouch(root, MotionEvent.ACTION_DOWN, tapX, tapY)
        dispatchTouch(root, MotionEvent.ACTION_UP, tapX, tapY)

        assertNotNull("Quick menu should open when main bubble is tapped", getField<Any?>(service, "quickMenuOverlayView"))
        assertNotNull("Bubble root should remain active (hidden while menu visible)", getField<Any?>(service, "bubbleRoot"))

        // Calling ACTION_STOP twice should dismiss everything cleanly without crashing
        val stopIntent = Intent(context, OverlayBubbleService::class.java).apply {
            action = OverlayBubbleService.ACTION_STOP
        }
        service.onStartCommand(stopIntent, 0, 1)
        service.onStartCommand(stopIntent, 0, 2)

        assertNull(getField<Any?>(service, "quickMenuOverlayView"))
        assertNull(getField<Any?>(service, "bubbleRoot"))
        assertFalse(CardDispatchCoordinator.isBubbleRunning.value)
    }

    private fun dispatchTouch(view: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        try {
            view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> getField(target: Any, name: String): T {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target) as T
    }
}
