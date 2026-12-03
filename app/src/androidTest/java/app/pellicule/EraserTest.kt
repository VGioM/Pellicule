package app.pellicule

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pellicule.ai.Eraser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Gomme magique, avec le vrai modèle : l'objet peint disparaît, le reste de l'image ne bouge pas d'un pixel. */
@RunWith(AndroidJUnit4::class)
class EraserTest {

    @Test fun erasesPaintedObjectAndKeepsTheRest() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PelliculeApp
        // Mur gris uni de 2000 × 1500 avec un carré rouge au milieu
        val w = 2000; val h = 1500
        val img = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(img).apply { drawColor(Color.rgb(150, 150, 150)); drawRect(900f, 650f, 1100f, 850f, Paint().apply { color = Color.RED }) }
        // Un trait qui recouvre le carré
        val stroke = Eraser.Stroke((650..850 step 20).map { 1000f to it.toFloat() }, radius = 130f)
        val out = try { app.eraser.apply(img, listOf(stroke)) } finally { app.models.releaseInpaint() }

        assertEquals(w, out.width); assertEquals(h, out.height)
        // Plus de rouge là où était le carré
        val c = out.getPixel(1000, 750)
        assertTrue("Encore du rouge au centre : ${Integer.toHexString(c)}", Color.red(c) - Color.green(c) < 40)
        assertTrue("Le centre n'est pas redevenu gris : ${Integer.toHexString(c)}", Color.red(c) in 110..190 && Color.green(c) in 110..190)
        // Loin du trait : exactement la photo d'origine
        for ((x, y) in listOf(10 to 10, 1990 to 1490, 100 to 750, 1900 to 750, 1000 to 100, 1000 to 1400)) {
            assertEquals("Pixel ($x, $y) modifié", img.getPixel(x, y), out.getPixel(x, y))
        }
    }
}
