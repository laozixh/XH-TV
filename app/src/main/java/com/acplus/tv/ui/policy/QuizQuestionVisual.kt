package com.acplus.tv.ui.policy

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.planyourtv.policy.quiz.QuizItem
import com.planyourtv.quiz.QuizVisualAssetStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Renders a cached question figure. This is deliberately not focusable: the
 * remote's D-pad path must stay prompt -> options -> confirm/exit, and a
 * picture is information rather than an interactive control.
 *
 * A missing or undecodable file simply renders nothing; the text question
 * remains fully usable.
 */
@Composable
internal fun QuizQuestionVisual(
    item: QuizItem,
    modifier: Modifier = Modifier,
) {
    val rich = item.visual?.rich ?: return
    val file = remember(rich.assetId, rich.sha256) {
        QuizVisualAssetStore.fileFor(rich)
    }
    val bitmap by produceState<ImageBitmap?>(
        initialValue = null,
        rich.assetId,
        rich.sha256,
        file?.path,
    ) {
        value = if (file == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    BitmapFactory.decodeFile(file.path)?.asImageBitmap()
                }.getOrNull()
            }
        }
    }
    val image = bitmap ?: return
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = image,
            contentDescription = rich.altText.ifBlank { null },
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
        )
    }
}

/**
 * The card width that shows the cached PNG at its own aspect ratio inside
 * [height]. Portrait figures stay wide enough to read; very wide ones leave
 * the question text at least half of the row.
 */
internal fun quizVisualWidth(item: QuizItem, height: Dp, maxWidth: Dp = 380.dp): Dp {
    val rich = item.visual?.rich ?: return 0.dp
    val ratio = rich.width.toFloat() / rich.height.toFloat()
    return (height * ratio).coerceIn(160.dp, maxWidth)
}

/**
 * The answers keep at least this width beside the TV figure. A figure question
 * is answered by inspecting the picture, so the figure gets every dp the row
 * can spare and the options give way up to this line.
 */
private val QuizOptionsMinWidth = 300.dp

/**
 * TV exam layout: the figure fills the body height and grows its width with
 * it, instead of the old 190/200dp band that left most of the row empty. The
 * answers keep [QuizOptionsMinWidth]; a very wide figure stops at that line
 * and keeps its own aspect ratio rather than being stretched. Phones keep
 * their own sizing and never call this.
 */
internal fun quizVisualSize(
    item: QuizItem,
    availableHeight: Dp,
    availableWidth: Dp,
    gap: Dp = 16.dp,
): DpSize {
    val rich = item.visual?.rich ?: return DpSize(0.dp, 0.dp)
    val ratio = rich.width.toFloat() / rich.height.toFloat()
    if (ratio <= 0f) return DpSize(0.dp, 0.dp)
    val maxWidth = (availableWidth - QuizOptionsMinWidth - gap).coerceAtLeast(0.dp)
    val height = minOf(availableHeight, maxWidth / ratio)
    return DpSize(height * ratio, height)
}

/**
 * PHONE-SEAM: a portrait phone stacks the figure at the full content width instead of
 * beside the options, so the height follows the figure's own aspect ratio. The band keeps
 * a very tall or very wide picture from eating the whole page; TV never calls this.
 */
internal fun phoneVisualHeight(
    item: QuizItem,
    width: Dp,
    minHeight: Dp = 120.dp,
    maxHeight: Dp = 240.dp,
): Dp {
    val rich = item.visual?.rich ?: return minHeight
    val ratio = rich.width.toFloat() / rich.height.toFloat()
    if (ratio <= 0f) return minHeight
    return (width / ratio).coerceIn(minHeight, maxHeight)
}