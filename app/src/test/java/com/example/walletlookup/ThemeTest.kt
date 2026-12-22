package com.example.walletlookup

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every text colour can be read on what it is written on, in all three themes (WCAG AA: 4.5 to 1). */
class ThemeTest {
    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    private fun check(name: String, text: Color, back: Color) =
        contrast(text, back).let { assertTrue("$name is only $it", it >= 4.5f) }

    @Test fun `text is readable in every theme`() {
        for (p in listOf(DarkPalette, OledPalette, LightPalette)) for (back in listOf(p.background, p.panel)) {
            check("muted", p.muted, back)
            check("gold", goldText(p.isLight), back)
            check("positive", positiveOn(p.isLight), back)
            check("negative", negativeOn(p.isLight), back)
            check("caution", cautionOn(p.isLight), back)
        }
    }

    @Test fun `the main button and the danger banner are readable`() {
        check("button", OnGold, Gold)
        check("danger", Color.White, DangerFill)
        for (p in listOf(DarkPalette, OledPalette, LightPalette)) {
            val ink = if (p.isLight) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
            check("caution panel", ink, cautionOn(p.isLight).copy(alpha = 0.16f).compositeOver(p.panel))
        }
    }
}
