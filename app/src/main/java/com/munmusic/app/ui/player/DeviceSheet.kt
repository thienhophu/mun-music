package com.munmusic.app.ui.player

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.munmusic.app.R
import com.munmusic.app.cast.Speaker
import com.munmusic.app.cast.SpeakerList
import com.munmusic.app.cast.Speakers
import com.munmusic.app.cast.openSystemOutputs
import com.munmusic.app.ui.MunSheet
import com.munmusic.app.ui.SecondaryText
import com.munmusic.app.ui.theme.MunColors

/** Nút chọn nơi phát, có tên loa khi đang phát ở loa. Bảng chọn mở từ đây. */
@Composable
fun DeviceButton(speakers: Speakers, modifier: Modifier = Modifier) {
    val connected by speakers.connected.collectAsStateWithLifecycle()
    // Không lưu lại qua lần mở app sau: bảng này chỉ được mở, và thư viện Cast chỉ được nạp, khi người nghe bấm nút.
    var open by remember { mutableStateOf(false) }
    val label = connected?.let { stringResource(R.string.devices_playing_on, it.name) } ?: stringResource(R.string.devices)
    val color = if (connected == null) MunColors.TextSecondary else MunColors.Accent

    TextButton(onClick = { open = true }, modifier = modifier.heightIn(min = 48.dp).semantics { contentDescription = label }) {
        Icon(painterResource(R.drawable.ic_devices), contentDescription = null, tint = color)
        connected?.let {
            Text(
                text = it.name,
                color = color,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp).clearAndSetSemantics {},
            )
        }
    }

    if (open) {
        val context = LocalContext.current
        // Chỉ tìm loa trong lúc bảng này mở: tìm liên tục rất tốn pin.
        val list by remember(speakers) { speakers.list() }.collectAsStateWithLifecycle(SpeakerList.Searching)
        DeviceSheet(
            list = list,
            connected = connected,
            onPhone = {
                open = false
                if (connected != null) speakers.usePhone()
            },
            onOutputs = {
                open = false
                openSystemOutputs(context)
            },
            onSpeaker = {
                open = false
                speakers.choose(it)
            },
            onDismiss = { open = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeviceSheet(
    list: SpeakerList,
    connected: Speaker?,
    onPhone: () -> Unit,
    onOutputs: () -> Unit,
    onSpeaker: (Speaker) -> Unit,
    onDismiss: () -> Unit,
) {
    MunSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                text = stringResource(R.string.devices),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).semantics { heading() },
            )
            HorizontalDivider()
            DeviceRow(R.drawable.ic_phone, stringResource(R.string.devices_phone), isCurrent = connected == null, onClick = onPhone)
            DeviceRow(R.drawable.ic_devices, stringResource(R.string.devices_outputs), onClick = onOutputs)
            HorizontalDivider()
            if (connected != null) DeviceRow(R.drawable.ic_speaker, connected.name, isCurrent = true, onClick = onDismiss)
            speakerRows(list, connected).forEach { speaker ->
                val detail = if (speaker.connecting) stringResource(R.string.devices_connecting) else null
                DeviceRow(R.drawable.ic_speaker, speaker.name, detail, onClick = { onSpeaker(speaker) })
            }
            Text(
                text = stringResource(speakerNote(list, connected)),
                style = MaterialTheme.typography.bodyMedium,
                color = MunColors.TextSecondary,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

/** Loa đang nối đã có hàng riêng. Bỏ đúng thiết bị đó, không bỏ loa khác trùng tên. */
internal fun speakerRows(list: SpeakerList, connected: Speaker?): List<Speaker> =
    (list as? SpeakerList.Found)?.speakers.orEmpty()
        .distinctBy { it.device ?: it.id }
        .filter { it.device == null || it.device != connected?.device }

/** Câu giải thích dưới danh sách loa; luôn có, để danh sách trống không gây khó hiểu. */
internal fun speakerNote(list: SpeakerList, connected: Speaker?): Int = when (list) {
    SpeakerList.Searching -> R.string.devices_searching
    SpeakerList.NoPlayServices -> R.string.devices_no_play_services
    SpeakerList.NoWifi -> R.string.devices_no_wifi
    is SpeakerList.Found -> if (list.speakers.isEmpty() && connected == null) R.string.devices_none else R.string.devices_warning
}

@Composable
private fun DeviceRow(@DrawableRes icon: Int, name: String, detail: String? = null, isCurrent: Boolean = false, onClick: () -> Unit) {
    val current = stringResource(R.string.devices_current)
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { if (isCurrent) stateDescription = current }
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val color = if (isCurrent) MunColors.Accent else MunColors.TextPrimary
        Icon(painterResource(icon), contentDescription = null, tint = color)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            (detail ?: current.takeIf { isCurrent })?.let { SecondaryText(it) }
        }
    }
}
