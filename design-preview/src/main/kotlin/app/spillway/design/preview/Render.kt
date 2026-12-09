package app.spillway.design.preview

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import app.spillway.design.RelayTheme
import app.spillway.design.tokens.RelayFonts
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/** Renders each gallery sheet to PNG: build/gallery/<sheet>-<light|dark>.png (412dp wide at 2×). */
fun main(args: Array<String>) {
    val out = File(args[0]).apply { mkdirs() }
    val fonts = loadFonts(File(args[1]))
    val sheets: List<Pair<String, @Composable () -> Unit>> = listOf(
        "1-desk" to { DeskSheet() },
        "2-capture" to { CaptureSheet() },
        "3-review" to { ReviewSheet() },
        "4-dispatch" to { DispatchSheet() },
        "5-archive" to { ArchiveSheet() },
        "6-components" to { ComponentsSheet() },
    )
    for ((name, content) in sheets) {
        for (dark in listOf(false, true)) {
            render(File(out, "$name-${if (dark) "dark" else "light"}.png"), 412, sheetHeight(name), 1f) {
                RelayTheme(dark = dark, fonts = fonts) { Frame(content) }
            }
        }
    }
    // Accessibility checks: 200 % font scale and high contrast.
    render(File(out, "7-desk-fontscale2.png"), 412, 1500, 2f) { RelayTheme(dark = false, fonts = fonts) { Frame { DeskSheet() } } }
    render(File(out, "7-capture-fontscale2.png"), 412, 1400, 2f) { RelayTheme(dark = false, fonts = fonts) { Frame { CaptureSheet() } } }
    render(File(out, "8-dispatch-highcontrast-dark.png"), 412, sheetHeight("4-dispatch"), 1f) { RelayTheme(dark = true, highContrast = true, fonts = fonts) { Frame { DispatchSheet() } } }
    println("Rendered to ${out.absolutePath}")
}

private fun sheetHeight(name: String) = when (name) {
    "1-desk" -> 1240
    "2-capture" -> 1010
    "3-review" -> 1260
    "4-dispatch" -> 1500
    "5-archive" -> 1100
    else -> 1500
}

private fun render(file: File, widthDp: Int, heightDp: Int, fontScale: Float, content: @Composable () -> Unit) {
    val scale = 2f
    val scene = ImageComposeScene((widthDp * scale).toInt(), (heightDp * scale).toInt(), Density(scale, fontScale), content = content)
    // Step the frame clock so entrance animations (stamps) settle before the captured frame.
    var t = 0L
    repeat(60) { scene.render(t); t += 50_000_000L }
    val img = scene.render(t)
    file.writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
    scene.close()
}

private fun loadFonts(dir: File): RelayFonts {
    fun f(name: String, w: FontWeight) = Font(File(dir, name), w)
    return RelayFonts(
        display = FontFamily(f("space_grotesk_medium.ttf", FontWeight.Medium), f("space_grotesk_bold.ttf", FontWeight.Bold)),
        body = FontFamily(f("inter_regular.ttf", FontWeight.Normal), f("inter_medium.ttf", FontWeight.Medium), f("inter_semibold.ttf", FontWeight.SemiBold)),
        mono = FontFamily(f("plex_mono_regular.ttf", FontWeight.Normal), f("plex_mono_medium.ttf", FontWeight.Medium), f("plex_mono_semibold.ttf", FontWeight.SemiBold)),
    )
}
