package app.pellicule

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * Le geste « pincer » de la chronologie, avec deux vrais doigts simulés (impossible avec adb) :
 * écarter = moins de colonnes (vignettes plus grandes), rapprocher = plus de colonnes.
 * Nécessite au moins quelques photos sur l'appareil.
 */
@RunWith(AndroidJUnit4::class)
class PinchTest {

    private val instr = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instr)
    private val pkg = instr.targetContext.packageName
    private val thumb = By.desc(Pattern.compile(".*\\.(jpg|jpeg|png|mp4)$", Pattern.CASE_INSENSITIVE))

    private fun shell(cmd: String) = instr.uiAutomation.executeShellCommand(cmd).close()

    @Before fun open() {
        for (p in listOf("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "ACCESS_MEDIA_LOCATION")) shell("pm grant $pkg android.permission.$p")
        // On part de 4 colonnes (réglage lu au démarrage de l'appli, qui tourne dans ce processus)
        (instr.targetContext.applicationContext as PelliculeApp).store.setColumns(4)
        instr.targetContext.startActivity(Intent(instr.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertTrue("Aucune vignette affichée", device.wait(Until.hasObject(thumb), 15_000))
        device.waitForIdle()
    }

    /** Largeur d'une vignette (on relit l'écran si la grille se redessine pendant la mesure). */
    private fun thumbWidth(): Int {
        device.waitForIdle(); Thread.sleep(800)
        device.wait(Until.hasObject(thumb), 5_000)
        repeat(10) {
            // La largeur la plus fréquente : celle des vignettes (pas la carte « Il y a 1 an »)
            try { return device.findObjects(thumb).map { it.visibleBounds.width() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0 }
            catch (_: StaleObjectException) { Thread.sleep(300) }
        }
        return 0
    }

    private fun grid(): UiObject2 = device.findObject(By.scrollable(true).hasDescendant(thumb))!!

    private fun pinch(open: Boolean, percent: Float) {
        repeat(3) {
            try {
                val g = grid(); g.setGestureMargin(200)
                if (open) g.pinchOpen(percent, 800) else g.pinchClose(percent, 800)
                return
            } catch (_: StaleObjectException) { Thread.sleep(300) }
        }
    }

    @Test fun pinchChangesColumns() {
        val w4 = thumbWidth()
        assertTrue(w4 > 0)

        pinch(open = true, 0.5f)
        val wBig = thumbWidth()
        assertTrue("Écarter devait agrandir les vignettes ($w4 → $wBig)", wBig > w4 * 1.15)

        pinch(open = false, 0.8f)
        pinch(open = false, 0.8f)
        val wSmall = thumbWidth()
        assertTrue("Rapprocher devait réduire les vignettes ($wBig → $wSmall)", wSmall < wBig * 0.85)

        // Le geste n'ouvre pas de photo et ne sélectionne rien
        assertNull("Une photo s'est ouverte", device.findObject(By.text("Partager")))
        assertNull("Une sélection a commencé", device.findObject(By.desc("Annuler la sélection")))

        // Le choix est gardé
        val saved = (instr.targetContext.applicationContext as PelliculeApp).store.columns.value
        assertTrue("Colonnes non enregistrées : $saved", saved > 4)
    }
}
