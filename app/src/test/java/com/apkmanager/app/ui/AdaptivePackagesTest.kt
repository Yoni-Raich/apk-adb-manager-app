package com.apkmanager.app.ui

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.compose.ui.test.*
import android.graphics.Canvas
import android.graphics.Bitmap
import org.robolectric.annotation.GraphicsMode
import java.io.File
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.apkmanager.app.ApkManagerApplication
import com.apkmanager.app.ui.screens.packages.PackagesScreen
import com.apkmanager.app.ui.screens.wireless.WirelessScreen
import com.apkmanager.app.ui.theme.ApkManagerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class AdaptivePackagesTest {
    @get:Rule val ui = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val app get() = RuntimeEnvironment.getApplication() as ApkManagerApplication

    private fun snapshot(name: String) {
        val bitmap = ui.runOnIdle {
            val view = ui.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        val dir = File("build/reports/ui").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun openDetails() {
        val pkg = PackageInfo().apply {
            packageName = "org.test.notes"
            versionName = "1.0"
            applicationInfo = ApplicationInfo().also {
                it.packageName = "org.test.notes"
                it.nonLocalizedLabel = "Test notes"
                it.targetSdkVersion = 34
            }
        }
        shadowOf(app.packageManager).installPackage(pkg)
        ui.setContent { ApkManagerTheme { PackagesScreen(app.adbRepository, app.packageRepository, {}) } }
        ui.waitUntil(8000) { ui.onAllNodesWithText("Test notes").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Test notes").performClick()
        ui.onNodeWithText("Uninstall").performScrollTo().performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Uninstall").assertExists()
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-mdpi")
    fun compactNavigationAndCancel() {
        openDetails()
        ui.onNodeWithText("Installed apps").assertDoesNotExist()
        snapshot("phone")
        ui.onNodeWithText("Back to apps").performScrollTo().performClick()
        ui.onNodeWithText("Installed apps").assertExists()
    }

    @Test @Config(qualifiers = "w1024dp-h740dp-land-mdpi")
    fun expandedListStaysVisible() {
        openDetails()
        ui.onNodeWithText("Installed apps").assertIsDisplayed()
        snapshot("wide")
        ui.onNodeWithText("Close details").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w360dp-h780dp-port-mdpi")
    fun localSetupWithoutWifi() {
        ui.setContent { ApkManagerTheme { WirelessScreen(app.adbRepository, {}, {}) } }
        snapshot("local")
        ui.onNodeWithText("Enable local installs").assertIsDisplayed()
        ui.onNodeWithText("Shizuku backup").performClick()
        ui.onNodeWithText("Get Shizuku").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Wireless ADB settings").performScrollTo().performClick()
        ui.onNodeWithText("Pair this phone").assertExists()
    }
}
