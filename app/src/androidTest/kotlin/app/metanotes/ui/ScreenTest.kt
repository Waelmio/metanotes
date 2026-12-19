package app.metanotes.ui

import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.metanotes.ui.theme.MetanotesTheme
import java.io.OutputStream
import java.util.Locale
import org.junit.After

/**
 * A page of the app alone on the phone's screen, touched as a finger does. It is read as a screen reader reads it,
 * so what a test finds is also what TalkBack says.
 */
abstract class ScreenTest {
    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val phoneLocale = Locale.getDefault()
    private var screen: ActivityScenario<ComponentActivity>? = null

    protected fun show(content: @Composable () -> Unit) {
        Locale.setDefault(Locale.UK)
        shell("input keyevent KEYCODE_WAKEUP")
        screen = ActivityScenario.launch(ComponentActivity::class.java).onActivity { a ->
            a.setContent {
                MetanotesTheme {
                    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) { content() }
                }
            }
        }
    }

    @After fun closeScreen() {
        screen?.close()
        screen = null
        Locale.setDefault(phoneLocale)
    }

    // ---- Reading ----

    protected fun nodes(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun add(n: AccessibilityNodeInfo?) {
            if (n == null) return
            if (n.isVisibleToUser) out += n
            for (i in 0 until n.childCount) add(n.getChild(i))
        }
        add(automation.rootInActiveWindow)
        return out
    }

    private fun AccessibilityNodeInfo.says(name: String) = contentDescription?.toString() == name || text?.toString() == name

    protected fun find(name: String): AccessibilityNodeInfo? = nodes().firstOrNull { it.says(name) }

    protected fun <T : Any> soon(what: String, get: () -> T?): T {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            get()?.let { return it }
            Thread.sleep(100)
        }
        throw AssertionError("$what; the screen says: " + nodes().mapNotNull { it.contentDescription ?: it.text })
    }

    protected fun sees(name: String) = soon("No \"$name\"") { find(name) }

    protected fun seesNot(name: String) {
        soon("Still \"$name\"") { if (find(name) == null) true else null }
    }

    // ---- Touching ----

    /** With a finger, in the middle of it, once it stands still (the tabs may be sliding). */
    protected fun tap(name: String) {
        touch(still(name))
        automation.waitForIdle(400, 5_000)
    }

    /** A long press, with a finger. */
    protected fun hold(name: String) {
        val at = still(name)
        val xy = "${at.centerX()} ${at.centerY()}"
        shell("input swipe $xy $xy 900")
        automation.waitForIdle(400, 5_000)
    }

    protected fun touch(at: Rect) = shell("input tap ${at.centerX()} ${at.centerY()}")

    /** Closes the keyboard, which a page with a text field opens by itself a moment after it shows. */
    protected fun closeKeyboard() {
        val end = System.currentTimeMillis() + 5_000
        while (!keyboardOpen() && System.currentTimeMillis() < end) Thread.sleep(100)
        screen?.onActivity { a -> WindowCompat.getInsetsController(a.window, a.window.decorView).hide(WindowInsetsCompat.Type.ime()) }
        soon("The keyboard stays") { if (!keyboardOpen()) true else null }
    }

    private fun keyboardOpen(): Boolean {
        var open = false
        screen?.onActivity { a -> open = ViewCompat.getRootWindowInsets(a.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        return open
    }

    private fun still(name: String): Rect {
        var at = Rect()
        var same = 0
        return soon("\"$name\" doesn't stand still") {
            val before = at
            at = Rect().also { sees(name).getBoundsInScreen(it) }
            same = if (at == before) same + 1 else 0
            // Twice: a slow phone can take that long over one step of a slide.
            if (same == 2) at else null.also { Thread.sleep(200) }
        }
    }

    /** Runs it on the phone and waits until it is done. */
    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.copyTo(OutputStream.nullOutputStream()) }
    }
}
