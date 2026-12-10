package app.zigs.android

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.PathParser
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject

internal data class WalletArtIdentity(val network: WalletNetwork, val address: String)

internal fun WalletPage.setupArtIdentity(): WalletArtIdentity? {
    val verified = setup.wallet ?: return null
    if (!started || setup.title != "Wallet ready" || protection == DeviceProtection.Locked) return null
    return verified.artIdentity(rules.network)
}

internal fun savedWalletArtIdentity(group: String, local: JSONObject?, network: WalletNetwork): WalletArtIdentity? {
    val checked = local?.text("checkedWallet") ?: return null
    val record = runCatching { JSONArray(checked) }.getOrNull() ?: return null
    if (record.length() != 5 || record.opt(0) != "zigs-doc-v1" || record.opt(1) != group ||
        record.opt(2) != "meta/wallet" || record.opt(3) != 1) return null
    val verified = record.optJSONObject(4) ?: return null
    if ((verified.whole("birthday") ?: 0L) <= 0L) return null
    return verified.artIdentity(network)
}

private fun JSONObject.artIdentity(network: WalletNetwork): WalletArtIdentity? {
    if (text("network") != network.wire) return null
    val address = text("address") ?: return null
    if (address.length > 2048 || !address.startsWith(network.addressPrefix) ||
        address.any { it !in 'a'..'z' && it !in '0'..'9' }) return null
    return WalletArtIdentity(network, address)
}

internal enum class LeatherTier(val label: String, val odds: String, val detail: String) {
    Common("Common", "~71%", "Signature brushed zebra leather and stripe pattern."),
    Uncommon("Uncommon", "~24%", "Distinct tonal stripes and contrast pairing."),
    Rare("Rare", "4%", "Collector edition with signature inlay."),
    Elite("Elite", "1%", "Rarest finish with collector inlay."),
}

internal enum class StripeCurve { Diagonal, Current, Wave, Arc, Vertical, Fan, Crest }

internal data class LeatherPattern(val name: String, val curve: StripeCurve, val widths: List<Double>, val fork: Int = -1)

internal data class WalletLeather(
    val tier: LeatherTier, val pattern: LeatherPattern, val dark: Int, val light: Int, val accent: Int,
    val accentBands: Set<Int>, val mirror: Boolean, val ivory: Boolean, val phase: Double, val lift: Double,
) {
    val facing = if (ivory) light else dark
    val stripe = if (ivory) dark else light
}

private val patterns = listOf(
    listOf(
        LeatherPattern("Sweep", StripeCurve.Diagonal, listOf(.13, .29, .18, .11)),
        LeatherPattern("Tide", StripeCurve.Wave, listOf(.21, .17, .25, .13)),
        LeatherPattern("Twin", StripeCurve.Arc, listOf(.27, .08, .26)),
    ),
    listOf(
        LeatherPattern("Contour", StripeCurve.Vertical, listOf(.18, .10, .27, .14)),
        LeatherPattern("Current", StripeCurve.Current, listOf(.25, .09, .11, .12, .08)),
        LeatherPattern("Sash", StripeCurve.Wave, listOf(.12, .42, .10)),
    ),
    listOf(
        LeatherPattern("Fork", StripeCurve.Arc, listOf(.23, .27, .15, .09), 1),
        LeatherPattern("Fan", StripeCurve.Fan, listOf(.20, .12, .16, .23)),
        LeatherPattern("Crosswind", StripeCurve.Vertical, listOf(.34, .07, .21, .08), 2),
    ),
    listOf(
        LeatherPattern("Confluence", StripeCurve.Fan, listOf(.18, .24, .17), 1),
        LeatherPattern("Spur", StripeCurve.Diagonal, listOf(.13, .45, .12), 1),
        LeatherPattern("Crest", StripeCurve.Crest, listOf(.15, .25, .15, .15), 1),
    ),
)

private val accents = listOf("#b46f4e", "#4d7898", "#63866c", "#9d515a")
private val palettes = listOf("#171819" to "#e9dcc8", "#1e1b18" to "#dfd4c1", "#15191d" to "#f1e7d6")
private val accentCutoffs = listOf(
    listOf(.45, .90, .98, 1.0), listOf(.10, .42, .91, 1.0),
    listOf(0.0, .10, .65, 1.0), listOf(0.0, .10, .50, 1.0),
)

/** Matches web/wallet-identity.js and web/wallet-leather-art.js using display data only. */
internal fun WalletArtIdentity.leather(): WalletLeather {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("[\"zcash:${network.wire}\",\"$address\"]".encodeToByteArray())
    val bytes = digest.map { it.toInt() and 255 }
    val rank = (bytes[28] * 256 + bytes[29]) / 65536.0
    val rare = bytes[30] * 256 + bytes[31] < 3277
    val tier = if (rare) {
        if (rank < .2) LeatherTier.Elite else LeatherTier.Rare
    } else {
        if (rank < .25) LeatherTier.Uncommon else LeatherTier.Common
    }
    val pattern = patterns[tier.ordinal][bytes[15] % 3]
    val count = accentCutoffs[tier.ordinal].indexOfFirst { bytes[16] / 256.0 < it }
    val (dark, light) = palettes[bytes[17] % palettes.size]
    return WalletLeather(tier, pattern, color(dark), color(light), color(accents[bytes[18] % accents.size]),
        pattern.widths.indices.sortedBy { bytes[20 + it] }.take(count).toSet(),
        bytes[19] % 2 == 0, bytes[26] % 4 == 0, bytes[25] / 255.0, (bytes[27] / 255.0 - .5) * .22)
}

private fun StripeCurve.offset(t: Double, middle: Double, phase: Double): Double = when (this) {
    StripeCurve.Diagonal -> (t - .54) * -.64 + sin(t * PI * 2 + phase) * .065
    StripeCurve.Current -> (t - .43) * .52 + sin(t * PI * 2 + phase) * .06
    StripeCurve.Wave -> sin((t * 1.15 + .1) * PI * 2 + phase) * .22 - (t - .5) * .22
    StripeCurve.Arc -> -sin(t * PI) * .39 + (t - .55) * .18 + .18
    StripeCurve.Vertical -> sin((t * 1.2 + .15) * PI + phase) * .15 - (t - .5) * .19
    StripeCurve.Fan -> (t - .5) * (-.49 + middle * .61) + sin(t * PI + phase) * .22
    StripeCurve.Crest -> sin((t * 1.4 + middle * .26) * PI) * -.34 + .13
}

private fun WalletLeather.bandCenter(index: Int, t: Double): Double {
    val middle = (index + 1.0) / (pattern.widths.size + 1)
    return middle + lift + pattern.curve.offset(t, middle, (phase - .5) * 1.8 + index * .08)
}

private fun WalletLeather.stripePoint(index: Int, t: Double, edge: Int, gap: Boolean): Pair<Float, Float> {
    val center = bandCenter(index, t)
    val taper = .68 + .61 * sin(PI * (t + .16 + index * .10)).pow(2)
    val neighbor = index + edge
    val room = if (neighbor !in pattern.widths.indices) .3 else (abs(bandCenter(neighbor, t) - center) - .034) / 2
    val halfWidth = minOf(pattern.widths[index] * .5 * taper, room)
    val split = maxOf(0.0, t - .30).pow(1.6)
    val inset = if (gap) .025 * split + edge * minOf(.105 * split, halfWidth * .49) else edge * halfWidth
    val u = center + inset
    val vertical = pattern.curve == StripeCurve.Vertical
    val cross = if (vertical) u else t
    val x = if (mirror) 1 - cross else cross
    val y = if (vertical) t else u
    return (22 + x * 276).toFloat() to (157 - x * 49 + y * (102 + x * 47)).toFloat()
}

private fun WalletLeather.band(index: Int, gap: Boolean = false): Path {
    val start = if (gap) .30 else -.16
    val step = (1.18 - start) / 32
    return Path().apply {
        val (x, y) = stripePoint(index, start, 1, gap)
        moveTo(x, y)
        for (point in 1..32) {
            val (nextX, nextY) = stripePoint(index, start + point * step, 1, gap)
            lineTo(nextX, nextY)
        }
        for (point in 32 downTo 0) {
            val (nextX, nextY) = stripePoint(index, start + point * step, -1, gap)
            lineTo(nextX, nextY)
        }
        close()
    }
}

internal fun renderWalletLeather(art: WalletLeather, texture: Bitmap?, mark: Bitmap?, pixels: Int = 448): Bitmap {
    val bitmap = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val scale = pixels / 320f
    canvas.scale(scale, scale)
    LeatherCanvas(canvas, art, texture, mark).paintWallet()
    return bitmap
}

internal enum class WalletLeatherTileLayer { Full, Back, Card, Front }

internal fun renderWalletLeatherTile(art: WalletLeather, texture: Bitmap?, mark: Bitmap?,
    layer: WalletLeatherTileLayer = WalletLeatherTileLayer.Full,
): Bitmap {
    val bitmap = Bitmap.createBitmap(640, 288, Bitmap.Config.ARGB_8888)
    LeatherCanvas(Canvas(bitmap), art, texture, mark).paintTile(layer)
    return bitmap
}

private fun color(hex: String): Int = Color.parseColor(hex)
private fun tint(hex: String, opacity: Float): Int =
    (color(hex) and 0xffffff) or ((opacity * 255).toInt() shl 24)

private fun path(svg: String): Path = PathParser.createPathFromPathData(svg)
private fun box(x: Float, y: Float, width: Float, height: Float, radius: Float): Path =
    Path().apply { addRoundRect(x, y, x + width, y + height, radius, radius, Path.Direction.CW) }

private fun gradient(x: Float, y: Float, endX: Float, endY: Float, vararg stops: Pair<Float, Int>) =
    LinearGradient(x, y, endX, endY, stops.map { it.second }.toIntArray(),
        stops.map { it.first }.toFloatArray(), Shader.TileMode.CLAMP)

private class LeatherCanvas(
    private val canvas: Canvas, private val art: WalletLeather, private val texture: Bitmap?, private val mark: Bitmap?,
) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun paintWallet() {
        back()
        card()
        front()
    }

    fun paintTile(layer: WalletLeatherTileLayer) {
        if (layer == WalletLeatherTileLayer.Full || layer == WalletLeatherTileLayer.Back) tileBack()
        if (layer == WalletLeatherTileLayer.Full || layer == WalletLeatherTileLayer.Card) tileCard()
        if (layer == WalletLeatherTileLayer.Full || layer == WalletLeatherTileLayer.Front) tileFront()
    }

    private fun fill(shape: Path, color: Int = Color.BLACK, shader: Shader? = null) {
        paint.color = color
        paint.shader = shader
        canvas.drawPath(shape, paint)
        paint.shader = null
    }

    private fun stroke(shape: Path, color: Int, width: Float, shader: Shader? = null, dash: FloatArray? = null) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.pathEffect = dash?.let { DashPathEffect(it, 0f) }
        fill(shape, color, shader)
        paint.style = Paint.Style.FILL
        paint.pathEffect = null
    }

    private inline fun clipped(shape: Path, body: () -> Unit) {
        val saved = canvas.save()
        canvas.clipPath(shape)
        body()
        canvas.restoreToCount(saved)
    }

    private fun shadow(shape: Path, color: Int, radius: Float, offset: Float, opacity: Float) {
        paint.setShadowLayer(radius, 0f, offset, tint("#000000", opacity))
        fill(shape, color)
        paint.clearShadowLayer()
    }

    private fun grain(opacity: Float, startY: Int = 0) {
        val leather = texture ?: return
        paint.blendMode = BlendMode.SOFT_LIGHT
        paint.alpha = (255 * opacity).toInt()
        for (y in startY until 320 step leather.height) canvas.drawBitmap(leather, 0f, y.toFloat(), paint)
        paint.alpha = 255
        paint.blendMode = null
    }

    private fun back() {
        val shell = box(18f, 59f, 284f, 205f, 27f)
        shadow(shell, color("#111212"), 15f, 8f, .49f)
        fill(shell, shader = gradient(76f, 55f, 125f, 275f, 0f to color("#4f4a45"), .03f to color("#82817b"),
            .052f to color("#282929"), .28f to color("#151415"), 1f to color("#09090a")))
        stroke(shell, color("#1a1919"), 2f)
        val interior = box(26f, 68f, 268f, 184f, 21f)
        fill(interior, shader = gradient(40f, 65f, 184f, 258f, 0f to color("#101113"), .12f to color("#252628"),
            .65f to color("#0e1011"), 1f to color("#050607")))
        clipped(interior) { grain(.59f) }
        stroke(interior, tint("#000000", .7f), 1.8f)
        stroke(path("M35 78 Q41 69 56 69 H273"), tint("#fff2e2", .28f), 1.5f)
        val spine = path("M20 84 Q26 74 42 78 L50 90 L54 241 L23 244 Z")
        clipped(spine) {
            fill(spine, art.facing)
            for (y in 89 until 246 step 32) {
                fill(path("M18 $y Q38 ${y + 13} 55 ${y + 15} v12 Q36 ${y + 26} 18 ${y + 14} Z"), art.stripe)
            }
            grain(.62f)
            fill(spine, shader = gradient(18f, 90f, 54f, 90f, 0f to tint("#000000", .56f),
                .6f to tint("#ffffff", .10f), 1f to tint("#000000", .60f)))
        }
    }

    private fun card() {
        val metal = box(51f, 84f, 226f, 133f, 12f)
        shadow(metal, color("#222426"), 11f, 4f, .65f)
        fill(metal, shader = gradient(54f, 84f, 227f, 215f, 0f to color("#777778"), .19f to color("#45474b"),
            .52f to color("#27292c"), .85f to color("#3d3d40"), 1f to color("#151719")))
        stroke(metal, Color.BLACK, 1.3f, gradient(50f, 83f, 271f, 216f, 0f to color("#d7d2ca"),
            .26f to color("#8b8986"), .63f to color("#424448"), 1f to color("#787479")))
        stroke(path("M63 88 H265"), tint("#fffbf2", .22f), .7f)
    }

    private fun front() {
        val outline = path("M24 155 Q34 146 53 144 L296 103 Q302 102 302 110 V240 Q302 263 277 264 H45 Q20 263 20 239 V167 Q20 159 24 155Z")
        clipped(outline) {
            fill(outline, art.facing)
            bands()
            grain(.76f, 91)
            fill(outline, shader = gradient(0f, 93f, 7f, 264f, 0f to tint("#fff2dc", .20f),
                .39f to tint("#ffffff", .045f), .65f to tint("#000000", .04f), 1f to tint("#000000", .29f)))
            fill(outline, shader = gradient(20f, 0f, 302f, 0f, 0f to tint("#000000", .54f),
                .10f to tint("#fff6e0", .09f), .65f to tint("#ffffff", .015f), 1f to tint("#000000", .50f)))
        }
        stroke(outline, color("#181614"), 3.3f)
        stroke(path("M27 170 V240 Q27 255 45 256 H279 Q295 255 295 240 V118"), tint("#120e0e", .66f), 2f)
        val seam = path("M28 168 L291 120 M28 172 V239 Q28 254 44 255 H279 Q293 254 294 240 V123")
        val dash = floatArrayOf(2.3f, 2f)
        stroke(seam, tint("#000000", .55f), 2.3f, dash = dash)
        stroke(seam, tint("#f1dcbe", .59f), .85f, dash = dash)
        val bead = path("M23 158 Q34 148 51 145 L298 105 L298 111 L50 154 Q35 156 24 164Z")
        fill(bead, shader = gradient(23f, 150f, 298f, 113f, 0f to color("#242323"), .084f to color("#969391"),
            .34f to color("#d4d1c9"), .68f to color("#8e8c89"), .92f to color("#5c5957"), 1f to color("#252526")))
        stroke(path("M25 158 Q35 148 51 145 L297 105"), tint("#fff7e0", .48f), .8f)
        patch()
    }

    private fun bands() {
        for (index in art.pattern.widths.indices) {
            val stripe = art.band(index)
            fill(stripe, if (index in art.accentBands) art.accent else art.stripe)
            if (art.pattern.fork == index) clipped(stripe) { fill(art.band(index, gap = true), art.facing) }
        }
    }

    private fun tileGrain(opacity: Float) {
        val leather = texture ?: return
        val shader = BitmapShader(leather, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        shader.setLocalMatrix(Matrix().apply { setScale(.68f, .68f) })
        paint.color = tint("#ffffff", opacity)
        paint.shader = shader
        paint.blendMode = BlendMode.SOFT_LIGHT
        canvas.drawRect(0f, 0f, 640f, 288f, paint)
        paint.shader = null
        paint.blendMode = null
        paint.alpha = 255
    }

    private fun tileBack() {
        val rim = box(3f, 4f, 634f, 280f, 28f)
        fill(rim, shader = gradient(45f, 4f, 69f, 282f, 0f to color("#514d47"), .025f to color("#73706b"),
            .049f to color("#282625"), .22f to color("#1b1a1a"), .91f to color("#111112"), 1f to color("#08090a")))
        stroke(rim, color("#0f0e0f"), 2f)
        val mouth = box(13f, 13f, 614f, 257f, 22f)
        fill(mouth, shader = gradient(20f, 13f, 51f, 269f, 0f to color("#0b0b0c"),
            .11f to color("#222022"), .45f to color("#1b1918"), 1f to color("#0a0a0a")))
        clipped(mouth) { tileGrain(.8f) }
        stroke(path("M17 38 Q17 15 43 15 H600 Q621 15 625 34"), tint("#eaddcd", .24f), 1.2f)
    }

    private fun tileCard() {
        val metal = box(35f, 25f, 573f, 214f, 15f)
        shadow(metal, color("#1e2021"), 10f, 4f, .62f)
        fill(metal, shader = gradient(45f, 25f, 64f, 73f, 0f to color("#dedbd1"), .045f to color("#8a8985"),
            .23f to color("#b6b4ac"), .52f to color("#6c6c6c"), .66f to color("#515351"), 1f to color("#242628")))
        clipped(metal) {
            for (row in 3 until 46 step 2) {
                paint.color = if (row % 4 == 1) tint("#fff9eb", .085f) else tint("#080809", .17f)
                canvas.drawRect(35f, 25f + row, 608f, 25.6f + row, paint)
            }
        }
        stroke(path("M37 43 Q39 26 52 26 H592 Q602 26 606 37"), tint("#f5ede0", .36f), .85f)
        fill(metal, shader = gradient(35f, 0f, 608f, 0f, 0f to tint("#0b0a09", .76f),
            .62f to tint("#0b0a09", .67f), .82f to tint("#0b0a09", 0f)))
    }

    private fun tileFront() {
        val facing = path("M11 63 Q20 51 45 52 L596 39 Q623 38 630 51 L634 249 Q634 280 603 280 H37 Q6 280 6 252 V76 Q6 67 11 63Z")
        clipped(facing) {
            fill(facing, art.facing)
            val saved = canvas.save()
            canvas.concat(Matrix().apply { setValues(floatArrayOf(2.1f, 0f, 34f, -.63f, 1.42f, 74f, 0f, 0f, 1f)) })
            bands()
            canvas.restoreToCount(saved)
            fill(facing, shader = gradient(255f, 61f, 449f, 178f, 0f to color("#232120"), .44f to color("#1c1b1b"),
                .62f to tint("#171616", .97f), .77f to tint("#171616", .58f), 1f to tint("#171616", 0f)))
            tileGrain(.9f)
            fill(facing, shader = gradient(38f, 50f, 49f, 279f, 0f to tint("#fce9d1", .15f),
                .15f to tint("#f2decd", .055f), .51f to tint("#000000", 0f),
                .94f to tint("#000000", .11f), 1f to tint("#000000", .44f)))
        }
        stroke(facing, color("#121113"), 2.4f)
        val stitchedEdge = path("M21 66 Q29 61 47 61 L594 48 Q619 47 620 68 V252 Q620 267 601 269 H38 Q19 269 19 250 V76")
        stroke(stitchedEdge, tint("#0c0b0b", .76f), 3.5f)
        stroke(stitchedEdge, tint("#ddc4a2", .50f), .95f, dash = floatArrayOf(2.4f, 2.1f))
        stroke(path("M13 64 Q21 53 46 53 L596 40 Q615 40 626 46"), tint("#f5e2c9", .26f), 1.4f)
        val saved = canvas.save()
        canvas.translate(503f, 156f)
        canvas.scale(1.28f, 1.18f)
        canvas.translate(-223f, -174f)
        patch()
        canvas.restoreToCount(saved)
    }

    private fun patch() {
        val patch = box(223f, 174f, 57f, 62f, 15f)
        shadow(patch, color("#151415"), 7f, 3f, .65f)
        fill(patch, shader = gradient(223f, 173f, 273f, 236f, 0f to color("#35312f"),
            .46f to color("#211d1b"), 1f to color("#101112")))
        clipped(patch) { grain(.48f) }
        stroke(patch, tint("#000000", .74f), 2f)
        stroke(box(227f, 178f, 49f, 54f, 12f), tint("#c3a98b", .50f), 1f, dash = floatArrayOf(1.8f, 1.8f))
        val logo = mark ?: return
        val bounds = RectF(232f, 184f, 271f, 225f)
        val layer = canvas.saveLayer(bounds, null)
        canvas.drawBitmap(logo, null, bounds, paint)
        paint.blendMode = BlendMode.SRC_IN
        paint.shader = gradient(232f, 184f, 234f, 225f, 0f to color("#f8ead0"), 1f to color("#c7ad87"))
        canvas.drawRect(bounds, paint)
        paint.shader = null
        paint.blendMode = null
        canvas.restoreToCount(layer)
    }
}
