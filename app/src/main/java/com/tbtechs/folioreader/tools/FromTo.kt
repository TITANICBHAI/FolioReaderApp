package com.tbtechs.folioreader.tools

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.data.formatSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.roundToInt

/** One side of the top of a tool: what goes in, or what comes out. */
internal class Side(
    val label: String,
    /** Shown when there is no picture. */
    @param:DrawableRes val icon: Int,
    /** The first page, only where it is what this side will look like. */
    val picture: Bitmap? = null,
    val name: String? = null,
    val details: List<String> = emptyList(),
)

/** The kinds of file a tool goes between. */
internal class Ends(
    val from: String,
    @param:DrawableRes val fromIcon: Int,
    val to: String,
    @param:DrawableRes val toIcon: Int,
) {
    fun from(picture: Bitmap? = null, name: String? = null, details: List<String> = emptyList()) =
        Side(from, fromIcon, picture, name, details)

    fun to(picture: Bitmap? = null, details: List<String> = emptyList()) = Side(to, toIcon, picture, null, details)
}

private val TILE_HEIGHT = 128.dp

/**
 * What goes in on the left and what comes out on the right. With [onSwap] the arrow between them is a
 * button that turns the conversion round; [onPick] is what tapping the left picture does.
 */
@Composable
internal fun FromTo(
    from: Side,
    to: Side,
    onSwap: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onPick: (() -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SideColumn(from, Modifier.weight(1f), onPick)
        Box(Modifier.size(width = 48.dp, height = TILE_HEIGHT), contentAlignment = Alignment.Center) {
            if (onSwap != null) {
                FilledTonalIconButton(onClick = onSwap) {
                    Icon(painterResource(R.drawable.ic_swap), "Convert the other way")
                }
            } else {
                Icon(painterResource(R.drawable.ic_forward), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SideColumn(to, Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun SideColumn(side: Side, modifier: Modifier, onClick: (() -> Unit)? = null) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        var tile = Modifier.widthIn(max = 128.dp).fillMaxWidth().height(TILE_HEIGHT)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        if (onClick != null) tile = tile.clickable(onClickLabel = "Choose a file", onClick = onClick)
        Box(tile, contentAlignment = Alignment.Center) {
            if (side.picture != null) {
                Image(
                    side.picture.asImageBitmap(), null,
                    Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit,
                )
            } else {
                Icon(
                    painterResource(side.icon), null, Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Text(side.label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        side.name?.let {
            Text(
                it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        for (line in side.details) {
            Text(
                line, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A tool's first screen: its two sides, and the button that chooses a file. */
@Composable
internal fun ChooseFirst(
    from: Side,
    to: Side,
    onSwap: (() -> Unit)?,
    title: String,
    body: String,
    button: String,
    modifier: Modifier = Modifier,
    /** Another way to start: its label and what it does. */
    second: Pair<String, () -> Unit>? = null,
    onClick: () -> Unit,
) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FromTo(from, to, onSwap, onPick = onClick)
        Text(
            title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 32.dp),
        )
        Text(
            body, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
        )
        Button(onClick = onClick) { Text(button) }
        if (second != null) {
            OutlinedButton(onClick = second.second, modifier = Modifier.padding(top = 8.dp)) { Text(second.first) }
        }
    }
}

/** What the right side says about the size the settings would give. */
internal fun sizeLines(estimate: Estimate): List<String> = when (estimate) {
    Estimate.None -> emptyList()
    Estimate.Working -> listOf("Working out the size…")
    is Estimate.Impossible -> emptyList()
    is Estimate.Size -> listOfNotNull(
        (if (estimate.approximate) "about " else "") + formatSize(estimate.bytes),
        if (estimate.width > 0) "${estimate.width} × ${estimate.height} pixels" else null,
    )
}

/** A picture from storage made small, upright; null while it is read and if it can't be. */
@Composable
internal fun rememberPicture(uri: Uri?): Bitmap? {
    val resolver = LocalContext.current.contentResolver
    val picture by produceState<Bitmap?>(null, uri) {
        value = null
        if (uri != null) value = withContext(Dispatchers.IO) { smallPicture(resolver, uri, 384) }
    }
    return picture
}

private fun smallPicture(resolver: ContentResolver, uri: Uri, side: Int): Bitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longest = maxOf(info.size.width, info.size.height)
        if (longest > side) {
            val scale = side.toFloat() / longest
            decoder.setTargetSize(
                maxOf(1, (info.size.width * scale).roundToInt()),
                maxOf(1, (info.size.height * scale).roundToInt()),
            )
        }
    }
} catch (e: IOException) {
    null
} catch (e: RuntimeException) {
    null
} catch (e: OutOfMemoryError) {
    null
}
