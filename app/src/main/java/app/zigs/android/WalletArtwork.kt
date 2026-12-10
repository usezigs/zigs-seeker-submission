package app.zigs.android

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class WalletArtworkSize { Mark, Reveal, Tile }

private class WalletArtworkMaterials(val texture: Bitmap?, val logo: Bitmap?)

private val artworkDispatcher = Dispatchers.Default.limitedParallelism(2)
private var sharedMaterials: WalletArtworkMaterials? = null

@Synchronized
private fun artworkMaterials(assets: AssetManager): WalletArtworkMaterials =
    sharedMaterials ?: WalletArtworkMaterials(
        assets.open("pebbled-leather.png").use { BitmapFactory.decodeStream(it) },
        assets.open("rail-zebra.png").use { BitmapFactory.decodeStream(it) },
    ).also { sharedMaterials = it }

internal data class WalletOpeningArtwork(val back: ImageBitmap, val card: ImageBitmap, val front: ImageBitmap)

internal suspend fun loadWalletOpeningArtwork(assets: AssetManager, identity: WalletArtIdentity): WalletOpeningArtwork? =
    withContext(artworkDispatcher) {
        runCatching {
            val materials = artworkMaterials(assets)
            val art = identity.leather()
            fun paint(layer: WalletLeatherTileLayer) =
                renderWalletLeatherTile(art, materials.texture, materials.logo, layer).asImageBitmap()
            WalletOpeningArtwork(paint(WalletLeatherTileLayer.Back), paint(WalletLeatherTileLayer.Card),
                paint(WalletLeatherTileLayer.Front))
        }.getOrNull()
    }

@Composable
internal fun WalletArtwork(
    identity: WalletArtIdentity?,
    size: WalletArtworkSize,
    modifier: Modifier,
    onReady: ((Boolean) -> Unit)? = null,
    fallback: @Composable () -> Unit = { Glyph(R.drawable.zigs_wallet) },
) {
    key(identity, size) {
        val assets = LocalContext.current.assets
        val image by produceState<ImageBitmap?>(null, assets) {
            val current = identity ?: return@produceState
            value = withContext(artworkDispatcher) {
                runCatching {
                    val materials = artworkMaterials(assets)
                    val art = current.leather()
                    val bitmap = when (size) {
                        WalletArtworkSize.Mark -> renderWalletLeather(art, materials.texture, materials.logo, pixels = 144)
                        WalletArtworkSize.Reveal -> renderWalletLeather(art, materials.texture, materials.logo)
                        WalletArtworkSize.Tile -> renderWalletLeatherTile(art, materials.texture, materials.logo)
                    }
                    bitmap.asImageBitmap()
                }.getOrNull()
            }
        }
        if (onReady != null) SideEffect { onReady(image != null) }
        Box(modifier, contentAlignment = Alignment.Center) {
            val bitmap = image
            if (bitmap == null) fallback()
            else Image(bitmap, contentDescription = null, modifier = Modifier.matchParentSize(),
                contentScale = if (size == WalletArtworkSize.Tile) ContentScale.FillBounds else ContentScale.Fit)
        }
    }
}
