package app.zigs.android

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.WriterException
import com.google.zxing.qrcode.QRCodeWriter

@Composable
internal fun ReceiveQr(address: String, description: String = "Receiving address QR code") {
    val bitmap = remember(address) {
        val modules = try {
            QRCodeWriter().encode(address, BarcodeFormat.QR_CODE, 500, 500)
        } catch (_: WriterException) {
            return@remember null
        }
        val pixels = IntArray(modules.width * modules.height) { offset ->
            if (modules.get(offset % modules.width, offset / modules.width)) android.graphics.Color.BLACK
            else android.graphics.Color.WHITE
        }
        Bitmap.createBitmap(pixels, modules.width, modules.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    if (bitmap == null) StatusText("This content does not fit in a QR code. Copy it instead.")
    else {
        val painter = remember(bitmap) { BitmapPainter(bitmap, filterQuality = FilterQuality.None) }
        Image(painter, description, Modifier.widthIn(max = 280.dp).fillMaxWidth())
    }
}
