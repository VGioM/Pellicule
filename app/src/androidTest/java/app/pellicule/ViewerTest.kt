package app.pellicule

import android.content.Intent
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * Visionneuse : zoomer puis déplacer la photo ne doit jamais laisser l'écran noir, et au bord d'une
 * photo agrandie on passe à la suivante. Gestes à un et deux doigts simulés.
 */
@RunWith(AndroidJUnit4::class)
class ViewerTest {

    private val instr = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instr)
    private val pkg = instr.targetContext.packageName
    private val thumb = By.desc(Pattern.compile(".*\\.(jpg|jpeg|png)$", Pattern.CASE_INSENSITIVE))

    private fun shell(cmd: String) = instr.uiAutomation.executeShellCommand(cmd).close()

    @Before fun open() {
        for (p in listOf("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "ACCESS_MEDIA_LOCATION")) shell("pm grant $pkg android.permission.$p")
        (instr.targetContext.applicationContext as PelliculeApp).store.setColumns(4)
        instr.targetContext.startActivity(Intent(instr.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertTrue(device.wait(Until.hasObject(thumb), 15_000))
        device.waitForIdle()
        // Une photo (pas une vidéo) de la chronologie, une fois la grille remplie
        val end = System.currentTimeMillis() + 15_000
        while (device.findObjects(thumb).size < 4 && System.currentTimeMillis() < end) Thread.sleep(300)
        for (i in 0 until 5) {
            try { device.findObjects(thumb)[1].click(); break } catch (_: StaleObjectException) { Thread.sleep(300) }
        }
        assertTrue("La visionneuse ne s'ouvre pas", device.wait(Until.hasObject(By.text("Partager")), 5_000))
        Thread.sleep(1500)
    }

    private val w get() = device.displayWidth
    private val h get() = device.displayHeight

    /** Part de pixels presque noirs au centre de l'écran (0 à 1). */
    private fun blackCenter(): Float {
        device.waitForIdle(); Thread.sleep(900)
        val bmp: Bitmap = instr.uiAutomation.takeScreenshot()
        var black = 0; var n = 0
        for (y in (h * 0.35).toInt() until (h * 0.65).toInt() step 12) for (x in (w * 0.25).toInt() until (w * 0.75).toInt() step 12) {
            val p = bmp.getPixel(x, y)
            if (((p shr 16) and 0xFF) < 12 && ((p shr 8) and 0xFF) < 12 && (p and 0xFF) < 12) black++
            n++
        }
        return black.toFloat() / n
    }

    /** Photo affichée (son nom). */
    private fun shown(): Set<String> = device.findObjects(thumb).mapNotNull { it.contentDescription }.toSet()

    private fun swipe(dx: Int, dy: Int) = device.swipe(w / 2, h / 2, w / 2 + dx, h / 2 + dy, 25)

    @Test fun dragAfterDoubleTapNeverShowsBlack() {
        val before = blackCenter()
        assertTrue("La photo de départ est déjà noire au centre ($before)", before < 0.5f)
        // Double toucher : zoom ×2,5
        device.click(w / 2, h / 2); Thread.sleep(80); device.click(w / 2, h / 2)
        Thread.sleep(600)
        // Déplacements longs dans tous les sens (bien plus que la taille de la photo)
        for ((dx, dy) in listOf(0 to h, 0 to -h, 0 to -h, w / 2 to 0, -w / 2 to 0, w / 3 to h / 2, -w / 3 to -h / 2)) {
            swipe(dx, dy)
            val black = blackCenter()
            assertTrue("Écran noir au centre après un déplacement ($dx, $dy) : ${(black * 100).toInt()} %", black < 0.5f)
        }
    }

    @Test fun pinchZoomThenDragNeverShowsBlack() {
        val grid = device.findObject(By.desc(Pattern.compile(".*\\.(jpg|jpeg|png)$", Pattern.CASE_INSENSITIVE)))!!
        grid.setGestureMargin(100)
        grid.pinchOpen(1f, 600); Thread.sleep(400)
        grid.pinchOpen(1f, 600); Thread.sleep(1500) // zoom fort : la version plus nette se charge
        assertTrue("Noir pendant le zoom fort", blackCenter() < 0.5f)
        for ((dx, dy) in listOf(0 to h, 0 to -h, 0 to -h, 0 to h, w / 3 to h / 3, -w / 3 to -h / 3)) {
            swipe(dx, dy)
            val black = blackCenter()
            assertTrue("Écran noir au centre après zoom fort puis déplacement ($dx, $dy) : ${(black * 100).toInt()} %", black < 0.5f)
        }
    }

    @Test fun swipeAtEdgeOfZoomedPhotoGoesToNext() {
        device.click(w / 2, h / 2); Thread.sleep(80); device.click(w / 2, h / 2)
        Thread.sleep(800)
        val start = shown()
        // Plusieurs glissements vers la gauche : d'abord jusqu'au bord droit de la photo, puis photo suivante
        repeat(4) { device.swipe(w * 8 / 10, h / 2, w * 2 / 10, h / 2, 20); Thread.sleep(500) }
        Thread.sleep(800)
        assertNotEquals("Toujours sur la même photo après avoir glissé au bord", start, shown())
    }
}
