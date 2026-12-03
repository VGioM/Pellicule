package app.pellicule

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/** Couper une vidéo : l'image en grand et la bande d'images s'affichent, et suivent la poignée déplacée. */
@RunWith(AndroidJUnit4::class)
class TrimTest {

    private val instr = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instr)

    /** Part de pixels presque noirs au centre de l'écran. */
    private fun blackCenter(): Float {
        device.waitForIdle(); Thread.sleep(800)
        val bmp = instr.uiAutomation.takeScreenshot()
        val w = bmp.width; val h = bmp.height
        var black = 0; var n = 0
        for (y in (h * 0.3).toInt() until (h * 0.6).toInt() step 10) for (x in (w * 0.1).toInt() until (w * 0.9).toInt() step 10) {
            val p = bmp.getPixel(x, y)
            if (((p shr 16) and 0xFF) < 12 && ((p shr 8) and 0xFF) < 12 && (p and 0xFF) < 12) black++
            n++
        }
        return black.toFloat() / n
    }

    @Test fun framesAreShownAndFollowTheHandles() {
        val ctx = instr.targetContext
        for (p in listOf("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO")) instr.uiAutomation.executeShellCommand("pm grant ${ctx.packageName} android.permission.$p").close()
        ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertTrue(device.wait(Until.hasObject(By.text("Albums")), 15_000))
        device.findObject(By.text("Albums")).click()
        assertTrue(device.wait(Until.hasObject(By.text("Vidéos")), 5_000))
        device.findObject(By.text("Vidéos")).click()
        val video = By.desc(Pattern.compile(".*\\.mp4$"))
        assertTrue("Aucune vidéo sur l'appareil", device.wait(Until.hasObject(video), 10_000))
        device.findObjects(video).last().click()
        assertNotNull("Pas de bouton Couper", device.wait(Until.findObject(By.text("Couper")), 5_000))
        device.findObject(By.text("Couper")).click()
        assertTrue(device.wait(Until.hasObject(By.text("Couper la vidéo")), 5_000))
        assertNotNull("L'image du début n'apparaît pas", device.wait(Until.findObject(By.descStartsWith("Image à")), 5_000))
        val atStart = blackCenter()
        assertTrue("Image du début noire (${(atStart * 100).toInt()} %)", atStart < 0.6f)
        // Poignée de fin tirée vers la gauche : l'image montrée devient celle de la fin
        val w = device.displayWidth
        val slider = device.findObject(By.textContains("Tire les deux poignées")).visibleBounds.top - 70
        device.swipe(w - 70, slider, w * 6 / 10, slider, 30)
        assertNotNull("L'image ne suit pas la poignée de fin", device.wait(Until.findObject(By.textStartsWith("Fin ·")), 3_000))
        assertTrue("Image de fin noire", blackCenter() < 0.6f)
    }
}
