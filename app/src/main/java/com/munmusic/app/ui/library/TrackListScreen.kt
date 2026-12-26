package com.munmusic.app.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.munmusic.app.R
import com.munmusic.app.library.Track
import com.munmusic.app.ui.AlbumArt
import com.munmusic.app.ui.theme.MunColors

/** Một album, nghệ sĩ hoặc thư mục đang mở. */
data class TrackGroup(val title: String, val subtitle: String?, val tracks: List<Track>)

/** Các bài của [group]; null khi nhóm không còn trong thư viện. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackListScreen(
    group: TrackGroup?,
    loaded: Boolean,
    playingId: Long?,
    onPlay: (tracks: List<Track>, startIndex: Int) -> Unit,
    onMore: (Track) -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(title = {}, navigationIcon = { BackButton(onBack) }, windowInsets = topBarInsets())
        },
    ) { insets ->
        if (group == null) {
            if (loaded) EmptyState(stringResource(R.string.group_empty), modifier = Modifier.padding(insets))
            return@Scaffold
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth > maxHeight
            LazyColumn(Modifier.fillMaxSize(), contentPadding = insets) {
                item(key = "header", contentType = "header") { GroupHeader(group, wide) }
                trackItems(group.tracks, playingId, onPlay, onMore)
            }
        }
    }
}

@Composable
private fun GroupHeader(group: TrackGroup, wide: Boolean) {
    val padding = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
    val cover = Modifier.clip(RoundedCornerShape(4.dp))
    if (wide) {
        Row(padding, verticalAlignment = Alignment.CenterVertically) {
            AlbumArt(group.tracks.firstOrNull(), cover.size(160.dp))
            Column(Modifier.padding(start = 20.dp)) { GroupTitle(group) }
        }
    } else {
        Column(padding) {
            AlbumArt(group.tracks.firstOrNull(), cover.fillMaxWidth().aspectRatio(1f))
            Spacer(Modifier.height(16.dp))
            GroupTitle(group)
        }
    }
}

@Composable
private fun GroupTitle(group: TrackGroup) {
    Text(
        text = group.title,
        style = MaterialTheme.typography.headlineSmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { heading() },
    )
    val count = trackCount(group.tracks.size)
    SecondaryText(if (group.subtitle == null) count else stringResource(R.string.joined, group.subtitle, count))
}

/** Danh sách bài, dùng chung cho mọi màn hình. Chạm một bài thì phát cả [tracks] từ bài đó. */
fun LazyListScope.trackItems(
    tracks: List<Track>,
    playingId: Long?,
    onPlay: (tracks: List<Track>, startIndex: Int) -> Unit,
    onMore: (Track) -> Unit,
) {
    itemsIndexed(tracks, key = { _, track -> track.id }, contentType = { _, _ -> "track" }) { i, track ->
        TrackRow(
            track = track,
            isPlaying = track.id == playingId,
            onClick = { onPlay(tracks, i) },
            onMore = { onMore(track) },
        )
    }
}

@Composable
fun TrackRow(track: Track, isPlaying: Boolean, onClick: () -> Unit, onMore: () -> Unit) {
    MediaRow(
        title = track.title,
        subtitle = stringResource(R.string.joined, track.artist, formatDuration(track.durationMs)),
        isCurrent = isPlaying,
        onClick = onClick,
        leading = { AlbumArt(track, Modifier.size(52.dp).clip(RoundedCornerShape(4.dp))) },
        trailing = {
            IconButton(onClick = onMore) {
                Icon(
                    painter = painterResource(R.drawable.ic_more),
                    contentDescription = stringResource(R.string.track_more, track.title),
                    tint = MunColors.TextSecondary,
                )
            }
        },
    )
}

/** Một hàng gồm ảnh, tên và dòng phụ; cao tối thiểu 68 dp và tự cao thêm khi chữ to. [isCurrent]: bài hiện tại. */
@Composable
internal fun MediaRow(
    title: String,
    subtitle: String,
    onClick: (() -> Unit)?,
    leading: @Composable () -> Unit,
    isCurrent: Boolean = false,
    trailing: @Composable () -> Unit = {},
) {
    val currentLabel = stringResource(R.string.current_track)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) {
                if (isCurrent) stateDescription = currentLabel
            }
            .heightIn(min = 68.dp)
            .padding(PaddingValues(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 8.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading()
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isCurrent) {
                    Icon(
                        painter = painterResource(R.drawable.ic_playing),
                        contentDescription = null,
                        tint = MunColors.Accent,
                        modifier = Modifier.padding(end = 8.dp).size(16.dp),
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (isCurrent) MunColors.Accent else MunColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SecondaryText(subtitle)
        }
        trailing()
    }
}

/** "3:05", hoặc "1:02:09" khi dài hơn một tiếng. */
internal fun formatDuration(ms: Long): String {
    val seconds = ms / 1000
    val tail = "%02d".format(seconds % 60)
    val minutes = seconds / 60
    return if (minutes < 60) "$minutes:$tail" else "${minutes / 60}:${"%02d".format(minutes % 60)}:$tail"
}
