package com.vivekkaushik.wrtpulse.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.PersistableBundle
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import com.google.zxing.common.BitMatrix
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.ops.WifiCode
import com.vivekkaushik.wrtpulse.ops.WifiQr
import com.vivekkaushik.wrtpulse.ops.WifiQrImages
import com.vivekkaushik.wrtpulse.ops.WifiShare
import com.vivekkaushik.wrtpulse.ui.GhostButton
import com.vivekkaushik.wrtpulse.ui.MonoTag
import com.vivekkaushik.wrtpulse.ui.PrimaryButton
import com.vivekkaushik.wrtpulse.ui.WrtIcons
import com.vivekkaushik.wrtpulse.ui.mono
import com.vivekkaushik.wrtpulse.ui.sans
import com.vivekkaushik.wrtpulse.ui.theme.Wrt
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The code's dark modules: the app's darkest ink, on white for the contrast a camera needs. */
private const val QR_INK = 0xFF0E1413.toInt()
private const val QR_PAPER = 0xFFFFFFFF.toInt()

/**
 * Share as QR (design 12): the code, the network's name, security and bands, the password with
 * Copy, what scanning does, and "Share as image". Opened from the Guest and IoT Wi-Fi sheet and
 * from any access point in Wireless. Showing the password is the point of the sheet; it never
 * goes anywhere else than the screen, the clipboard on Copy, and the image the user shares.
 */
@Composable
fun WifiShareSheet(share: WifiShare, onDone: () -> Unit) {
    val code = share.code ?: return
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    // A password in clear and a code that joins the network: on Android 13+, keep them out of
    // the recents thumbnail while the sheet is up. Screenshots and screen casting still work,
    // on purpose: showing the code to someone is what the sheet is for.
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.setRecentsScreenshotEnabled(false)
        }
        onDispose {
            if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                activity.setRecentsScreenshotEnabled(true)
            }
        }
    }
    var copied by remember(code) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember(code) { mutableStateOf<String?>(null) }
    val qr = remember(code) { runCatching { WifiQr.encode(code.payload).toBitmap().asImageBitmap() }.getOrNull() }

    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        Row(Modifier.padding(top = 4.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(WrtIcons.Qr, null, Modifier.size(18.dp), tint = Wrt.AccentInk)
            Spacer(Modifier.size(9.dp))
            Text(stringResource(R.string.share_title, code.ssid), style = sans(16f, 650), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.Center) {
            if (qr != null) {
                Image(
                    qr,
                    stringResource(R.string.share_cd_qr, code.ssid),
                    // One bitmap pixel per module, scaled up unfiltered: sharp module edges,
                    // which is what a camera locks on to. The quiet zone is the white border.
                    Modifier.size(208.dp).clip(RoundedCornerShape(12.dp)),
                    filterQuality = FilterQuality.None,
                )
            } else {
                Text(
                    stringResource(R.string.share_error_draw),
                    style = mono(10.5f, 500, Wrt.Red),
                    modifier = Modifier.padding(vertical = 20.dp),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                code.ssid,
                style = sans(15f, 650),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.size(8.dp))
            MonoTag(code.label, size = 9.5f)
        }
        Text(
            listOfNotNull(
                stringResource(if (share.onAir) R.string.guest_state_on_air else R.string.guest_state_off),
                if (code.hidden) stringResource(R.string.share_state_hidden) else null,
                share.bands.joinToString(", ").ifEmpty { null },
            ).joinToString(" · "),
            style = sans(11f, 400, if (share.onAir) Wrt.Green else Wrt.Amber),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
        )

        if (!code.open) {
            Spacer(Modifier.height(10.dp))
            FieldLabel(stringResource(R.string.common_label_password))
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .border(1.dp, Wrt.BorderInput, RoundedCornerShape(10.dp))
                    .background(Wrt.BgDeep, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(code.key, style = mono(13f, 500), modifier = Modifier.weight(1f))
                Icon(
                    WrtIcons.Copy, stringResource(R.string.share_cd_copy),
                    Modifier.size(16.dp).clickable { copySecret(context, code.key); copied = true },
                    tint = if (copied) Wrt.AccentInk else Wrt.TextTertiary,
                )
            }
            if (copied) {
                Text(stringResource(R.string.common_copied), style = sans(10f, 400, Wrt.AccentInk), modifier = Modifier.padding(top = 5.dp))
            }
        }

        Text(
            stringResource(R.string.share_hint),
            style = sans(11f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            stringResource(if (code.open) R.string.share_image_open else R.string.share_image_key),
            style = sans(11f, 400, Wrt.TextSecondary, lineHeight = 17.sp),
        )
        if (share.pendingChanges) {
            Text(
                stringResource(R.string.share_pending),
                style = sans(11f, 400, Wrt.Amber, lineHeight = 16.sp),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        failure?.let {
            Text(it, style = mono(10.5f, 500, Wrt.Red, lineHeight = 16.sp), modifier = Modifier.padding(top = 8.dp))
        }

        Spacer(Modifier.height(12.dp))
        PrimaryButton(
            stringResource(if (busy) R.string.share_making else R.string.share_as_image),
            enabled = !busy && qr != null,
        ) {
            scope.launch {
                busy = true
                failure = null
                try {
                    val file = withContext(Dispatchers.IO) { WifiQrImage.write(context, code) }
                    WifiQrImage.share(context, file, code.ssid)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The message names a file or a format problem, never the password.
                    failure = resources.getString(R.string.share_error_image, e.message ?: e.javaClass.simpleName)
                } finally {
                    busy = false
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        GhostButton(stringResource(R.string.common_done), onClick = onDone)
        Spacer(Modifier.height(20.dp))
    }
}

/** "Share" with the QR glyph, full width: what opens [WifiShareSheet] from a network's sheet. */
@Composable
fun ShareQrButton(onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(WrtIcons.Qr, null, Modifier.size(16.dp), tint = Wrt.AccentInk)
        Spacer(Modifier.size(8.dp))
        Text(stringResource(R.string.common_share), style = sans(13.5f, 650, Wrt.AccentInk))
    }
}

/** The same action as a chip, for a top bar. */
@Composable
fun ShareQrChip(onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(9.dp))
            .border(1.dp, Wrt.AccentInk.copy(alpha = 0.5f), RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(WrtIcons.Qr, null, Modifier.size(13.dp), tint = Wrt.AccentInk)
        Text(stringResource(R.string.common_share), style = sans(11.5f, 600, Wrt.AccentInk))
    }
}

/**
 * Copies the password marked sensitive, so Android 13's copy preview hides it and a keyboard
 * that reads the flag can keep it out of its clipboard history. The extra is spelled out
 * because its constant, ClipDescription.EXTRA_IS_SENSITIVE, only exists from API 33.
 */
private fun copySecret(context: Context, secret: String) {
    val clip = ClipData.newPlainText(context.getString(R.string.share_clip_label), secret)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) } // i18n-keep: Android's extra key
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
}

/** One pixel per module, quiet zone included. */
internal fun BitMatrix.toBitmap(): Bitmap {
    val pixels = IntArray(width * height) { i -> if (get(i % width, i / width)) QR_INK else QR_PAPER }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

/**
 * "Share as image": the code on a white card with the network's name and, under it, the
 * password as text, for the guest who receives the picture on the very phone that has to
 * join and cannot point that phone's camera at its own screen. The code carries the password
 * in plain text anyway, so the text adds no exposure the picture did not already have.
 */
internal object WifiQrImage {
    private const val WIDTH = 1080
    private const val PAD = 84
    private const val DIM = 0xFF5C7169.toInt()

    /** Renders the card into the app's cache, after sweeping out any image old enough to go. */
    fun write(context: Context, code: WifiCode): File {
        val now = System.currentTimeMillis()
        WifiQrImages.sweep(context.cacheDir, now)
        val folder = WifiQrImages.folderFor(context.cacheDir, now)
        if (!folder.mkdirs() && !folder.isDirectory) throw IOException(context.getString(R.string.share_error_folder, folder.path))
        val file = File(folder, WifiQrImages.fileName(code.ssid))
        val card = render(context, code)
        try {
            file.outputStream().use { out ->
                if (!card.compress(Bitmap.CompressFormat.PNG, 100, out)) throw IOException(context.getString(R.string.share_error_png))
            }
        } finally {
            card.recycle()
        }
        return file
    }

    /** Android's share sheet with the PNG, readable by whichever app the user picks. */
    fun share(context: Context, file: File, ssid: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file) // i18n-keep: provider authority
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png" // i18n-keep: MIME type
            putExtra(Intent.EXTRA_STREAM, uri)
            // Lets the share sheet show the card itself in its preview.
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, context.getString(R.string.share_title, ssid)))
    }

    private fun render(context: Context, code: WifiCode): Bitmap {
        val matrix = WifiQr.encode(code.payload)
        val inner = WIDTH - 2 * PAD
        // Whole pixels per module, so every module edge is sharp in the PNG.
        val module = inner / matrix.width
        val qrSize = module * matrix.width
        val sansFace = font(context, R.font.instrument_sans_var, Typeface.SANS_SERIF)
        val monoFace = font(context, R.font.red_hat_mono_var, Typeface.MONOSPACE)

        val kicker = block(
            listOfNotNull(
                context.getString(R.string.share_card_kicker),
                code.label,
                if (code.hidden) context.getString(R.string.share_card_hidden) else null,
            ).joinToString(" · "),
            paint(sansFace, 30f, DIM, 600, tracking = 0.12f), inner,
        )
        val name = block(code.ssid, paint(sansFace, 60f, QR_INK, 650), inner)
        val keyLabel = if (code.open) null else block(context.getString(R.string.common_label_password), paint(sansFace, 28f, DIM, 600, tracking = 0.12f), inner)
        val key = if (code.open) {
            block(context.getString(R.string.share_card_open), paint(sansFace, 36f, DIM, 500), inner)
        } else {
            block(code.key, paint(monoFace, 46f, QR_INK, 500), inner)
        }
        val hint = block(context.getString(R.string.share_card_hint), paint(sansFace, 30f, DIM, 400), inner)

        val height = PAD + kicker.height + 14 + name.height + 44 + qrSize + 44 +
            (keyLabel?.let { it.height + 12 } ?: 0) + key.height + 40 + hint.height + PAD
        val bitmap = createBitmap(WIDTH, height)
        val canvas = Canvas(bitmap)
        canvas.drawColor(QR_PAPER)
        var y = PAD
        fun draw(layout: StaticLayout, gapAfter: Int) {
            canvas.withTranslation(PAD.toFloat(), y.toFloat()) { layout.draw(this) }
            y += layout.height + gapAfter
        }
        draw(kicker, 14)
        draw(name, 44)
        val left = (WIDTH - qrSize) / 2
        val ink = Paint().apply { color = QR_INK; style = Paint.Style.FILL }
        for (my in 0 until matrix.height) {
            for (mx in 0 until matrix.width) {
                if (!matrix.get(mx, my)) continue
                val x0 = (left + mx * module).toFloat()
                val y0 = (y + my * module).toFloat()
                canvas.drawRect(x0, y0, x0 + module, y0 + module, ink)
            }
        }
        y += qrSize + 44
        keyLabel?.let { draw(it, 12) }
        draw(key, 40)
        draw(hint, 0)
        return bitmap
    }

    private fun font(context: Context, id: Int, fallback: Typeface): Typeface =
        runCatching { ResourcesCompat.getFont(context, id) }.getOrNull() ?: fallback

    private fun paint(face: Typeface, size: Float, color: Int, weight: Int, tracking: Float = 0f) =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = face
            textSize = size
            this.color = color
            letterSpacing = tracking
            setFontVariationSettings("'wght' $weight") // i18n-keep: font axis tag
        }

    /** Centred and wrapped, never hyphenated: a hyphen added to a password would read as part of it. */
    private fun block(text: String, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setIncludePad(false)
            .build()
}
