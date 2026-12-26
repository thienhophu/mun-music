package com.munmusic.app.ui.player

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import com.munmusic.app.R
import com.munmusic.app.cast.Speakers
import com.munmusic.app.library.Track
import com.munmusic.app.playback.PlayerConnection
import com.munmusic.app.playback.PlayerState
import com.munmusic.app.ui.AlbumArt
import com.munmusic.app.ui.SecondaryText
import com.munmusic.app.ui.formatDuration
import com.munmusic.app.ui.theme.MunColors
import kotlinx.coroutines.delay

private const val POSITION_STEP_MS = 500L

@Composable
fun NowPlayingScreen(
    track: Track,
    state: PlayerState,
    player: PlayerConnection,
    speakers: Speakers,
    favorite: Boolean?,
    onToggleFavorite: () -> Unit,
    onClose: () -> Unit,
) {
    val heart: @Composable () -> Unit = { FavoriteButton(favorite, onToggleFavorite) }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.now_playing)

    // Surface chặn chạm lọt xuống danh sách bên dưới.
    Surface(Modifier.fillMaxSize().semantics { paneTitle = title }, color = MunColors.Background) {
        val background = Brush.verticalGradient(0f to artBackground(track), 0.7f to MunColors.Background)
        BoxWithConstraints(Modifier.background(background).windowInsetsPadding(WindowInsets.safeDrawing)) {
            val wide = maxWidth > maxHeight
            Column {
                TopRow(title, onClose, onQueue = { showQueue = true })
                if (wide) {
                    Row(
                        Modifier.weight(1f).padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(32.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Cover(track, Modifier.fillMaxHeight())
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                            Details(track, state, player, heart)
                            DeviceButton(speakers)
                        }
                    }
                } else {
                    Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        Cover(track)
                    }
                    Column(Modifier.padding(horizontal = 24.dp)) {
                        Details(track, state, player, heart)
                        DeviceButton(speakers, Modifier.padding(vertical = 4.dp))
                    }
                }
            }
        }
    }

    if (showQueue) {
        QueueSheet(
            queue = state.queue,
            currentIndex = state.currentIndex,
            onPlay = player::playAt,
            onRemove = player::removeFromQueue,
            onDismiss = { showQueue = false },
        )
    }
}

@Composable
private fun TopRow(title: String, onClose: () -> Unit, onQueue: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) {
            Icon(painterResource(R.drawable.ic_collapse), stringResource(R.string.now_playing_close))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        IconButton(onClick = onQueue) {
            Icon(painterResource(R.drawable.ic_queue), stringResource(R.string.queue))
        }
    }
}

@Composable
private fun Cover(track: Track, modifier: Modifier = Modifier) {
    AlbumArt(track, modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)))
}

@Composable
private fun ColumnScope.Details(
    track: Track,
    state: PlayerState,
    player: PlayerConnection,
    heart: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            SecondaryText(track.artist)
        }
        heart()
    }
    // Luôn giữ chỗ một dòng để các nút không nhảy khi nhãn hiện ra.
    Text(
        text = state.quality.orEmpty(),
        style = MaterialTheme.typography.labelMedium,
        color = MunColors.TextSecondary,
        maxLines = 1,
        modifier = Modifier.padding(top = 8.dp),
    )
    Spacer(Modifier.height(8.dp))
    SeekBar(state, player)
    Spacer(Modifier.height(8.dp))
    Controls(state, player)
}

/** Vị trí phát, chỉ đọc lại đều đặn khi đang phát và màn hình đang hiện. */
@Composable
private fun rememberPosition(state: PlayerState, player: PlayerConnection): MutableLongState {
    val position = remember { mutableLongStateOf(player.positionMs()) }
    val jumps by player.jumps.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(player, lifecycle, state.isPlaying, state.currentIndex, jumps) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            position.longValue = player.positionMs()
            while (state.isPlaying) {
                delay(POSITION_STEP_MS)
                position.longValue = player.positionMs()
            }
        }
    }
    return position
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(state: PlayerState, player: PlayerConnection) {
    var position by rememberPosition(state, player)
    // Khác null khi đang kéo. Đổi bài giữa chừng thì bỏ, để không tua nhầm bài mới.
    var dragged by remember(state.currentIndex, state.current?.id) { mutableStateOf<Float?>(null) }
    val duration = state.durationMs.coerceAtLeast(0)
    val shown = (dragged?.toLong() ?: position).coerceIn(0, duration)

    val label = stringResource(R.string.seek)
    val spoken = stringResource(R.string.seek_state, formatDuration(shown), formatDuration(duration))
    Slider(
        value = shown.toFloat(),
        onValueChange = { dragged = it },
        onValueChangeFinished = {
            dragged?.let {
                position = it.toLong()
                player.seekTo(position)
            }
            dragged = null
        },
        valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
        enabled = duration > 0,
        // Nút tròn nhỏ nhưng vùng chạm cao đủ 48 dp.
        thumb = {
            Box(Modifier.size(16.dp, 48.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(16.dp).background(MunColors.TextPrimary, CircleShape))
            }
        },
        track = { slider ->
            SliderDefaults.Track(
                sliderState = slider,
                modifier = Modifier.height(4.dp),
                colors = SliderDefaults.colors(
                    activeTrackColor = MunColors.TextPrimary,
                    inactiveTrackColor = MunColors.SeekTrack,
                ),
                drawStopIndicator = null,
                thumbTrackGapSize = 0.dp,
            )
        },
        modifier = Modifier.semantics {
            contentDescription = label
            stateDescription = spoken
        },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TimeText(shown)
        TimeText(duration)
    }
}

@Composable
private fun TimeText(ms: Long) {
    Text(formatDuration(ms), style = MaterialTheme.typography.labelMedium, color = MunColors.TextSecondary)
}

@Composable
private fun Controls(state: PlayerState, player: PlayerConnection) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModeButton(
            icon = R.drawable.ic_shuffle,
            label = stringResource(R.string.shuffle),
            mode = stringResource(if (state.shuffle) R.string.mode_on else R.string.mode_off),
            active = state.shuffle,
            onClick = player::toggleShuffle,
        )
        IconButton(onClick = player::previous, modifier = Modifier.size(56.dp)) {
            Icon(painterResource(R.drawable.ic_previous), stringResource(R.string.previous), Modifier.size(32.dp))
        }
        FilledIconButton(onClick = player::togglePlay, modifier = Modifier.size(72.dp), shape = CircleShape) {
            PlayPauseIcon(state.isPlaying, Modifier.size(36.dp))
        }
        IconButton(onClick = player::next, modifier = Modifier.size(56.dp)) {
            Icon(painterResource(R.drawable.ic_next), stringResource(R.string.next), Modifier.size(32.dp))
        }
        ModeButton(
            icon = if (state.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat,
            label = stringResource(R.string.repeat),
            mode = stringResource(
                when (state.repeatMode) {
                    Player.REPEAT_MODE_ALL -> R.string.repeat_all
                    Player.REPEAT_MODE_ONE -> R.string.repeat_one
                    else -> R.string.mode_off
                },
            ),
            active = state.repeatMode != Player.REPEAT_MODE_OFF,
            onClick = player::cycleRepeat,
        )
    }
}

/** Nút bật tắt: khi bật có cả màu lẫn chấm tròn, để không chỉ phân biệt bằng màu. */
@Composable
private fun ModeButton(@DrawableRes icon: Int, label: String, mode: String, active: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp).semantics { stateDescription = mode }) {
        Icon(
            painter = painterResource(icon),
            contentDescription = label,
            tint = if (active) MunColors.Accent else MunColors.TextSecondary,
        )
        if (active) Box(Modifier.offset(y = 17.dp).size(4.dp).background(MunColors.Accent, CircleShape))
    }
}

/**
 * Tim đặc và màu nhấn là "đã đánh dấu"; hình khác nhau nên không chỉ phân biệt bằng màu. Chưa biết ([favorite] là null) thì
 * để trống chỗ của nó: bấm vào một trái tim nói sai là bỏ mất bài yêu thích.
 */
@Composable
private fun FavoriteButton(favorite: Boolean?, onToggle: () -> Unit) {
    if (favorite == null) return Spacer(Modifier.size(48.dp))
    val label = stringResource(R.string.favorite)
    val mode = stringResource(if (favorite) R.string.favorite_on else R.string.favorite_off)
    IconButton(onClick = onToggle, modifier = Modifier.semantics { stateDescription = mode }) {
        Icon(
            painter = painterResource(if (favorite) R.drawable.ic_heart_filled else R.drawable.ic_heart),
            contentDescription = label,
            tint = if (favorite) MunColors.Accent else MunColors.TextSecondary,
        )
    }
}
