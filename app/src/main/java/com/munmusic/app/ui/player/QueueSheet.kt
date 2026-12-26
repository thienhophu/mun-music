package com.munmusic.app.ui.player

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.munmusic.app.R
import com.munmusic.app.playback.QueueEntry
import com.munmusic.app.ui.AlbumArt
import com.munmusic.app.ui.MediaRow
import com.munmusic.app.ui.MunSheet
import com.munmusic.app.ui.SecondaryText
import com.munmusic.app.ui.library.formatDuration
import com.munmusic.app.ui.theme.MunColors

/** Hàng chờ theo đúng thứ tự sẽ phát, mở ra ở bài hiện tại ([currentIndex]). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(
    queue: List<QueueEntry>,
    currentIndex: Int,
    onPlay: (index: Int) -> Unit,
    onRemove: (index: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val list = rememberLazyListState(
        initialFirstVisibleItemIndex = queue.indexOfFirst { it.index == currentIndex }.coerceAtLeast(0),
    )
    MunSheet(onDismiss) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.queue),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            SecondaryText(stringResource(R.string.queue_count, queue.size))
        }
        HorizontalDivider()
        LazyColumn(state = list) {
            // Không dùng khóa: cùng một bài có thể xuất hiện hai lần.
            items(queue, contentType = { "entry" }) { entry ->
                val track = entry.track
                MediaRow(
                    title = track.title,
                    subtitle = stringResource(R.string.joined, track.artist, formatDuration(track.durationMs)),
                    isCurrent = entry.index == currentIndex,
                    onClick = { onPlay(entry.index) },
                    leading = { AlbumArt(track, Modifier.size(48.dp).clip(RoundedCornerShape(4.dp))) },
                    trailing = {
                        IconButton(onClick = { onRemove(entry.index) }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_close),
                                contentDescription = stringResource(R.string.queue_remove, track.title),
                                tint = MunColors.TextSecondary,
                            )
                        }
                    },
                )
            }
        }
    }
}
