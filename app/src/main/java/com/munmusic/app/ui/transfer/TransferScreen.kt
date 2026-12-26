package com.munmusic.app.ui.transfer

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.munmusic.app.R
import com.munmusic.app.transfer.TransferEvent
import com.munmusic.app.transfer.TransferLog
import com.munmusic.app.transfer.TransferState
import com.munmusic.app.ui.BackButton
import com.munmusic.app.ui.theme.MunColors
import com.munmusic.app.ui.topBarInsets

/** Bật nhận nhạc, xem địa chỉ, PIN và các file vừa nhận. Rời màn hình thì việc nhận vẫn tiếp tục. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferScreen(state: TransferState, onSwitch: (on: Boolean) -> Unit, onBack: () -> Unit) {
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(R.string.transfer_title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = { BackButton(onBack) },
                windowInsets = topBarInsets(),
            )
        },
    ) { insets ->
        // Cả màn hình là một danh sách, nên chữ to vẫn cuộn tới được mọi thứ.
        LazyColumn(Modifier.fillMaxSize(), contentPadding = insets) {
            item(key = "switch") { TransferSwitch(state, onSwitch) }
            when (state) {
                is TransferState.Running -> item(key = "connect") { ConnectDetails(state.url, state.pin) }
                is TransferState.Error -> item(key = "error") {
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                else -> item(key = "intro") { Note(stringResource(R.string.transfer_intro)) }
            }
            item(key = "warning") { Note(stringResource(R.string.transfer_warning)) }
            if (state.log.rows.isNotEmpty()) {
                item(key = "files") { FilesHeader(state.log) }
                items(state.log.rows, key = { it.id }, contentType = { "file" }) { FileRow(it.event) }
            }
        }
    }
}

@Composable
private fun Note(text: String) = Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium,
    color = MunColors.TextSecondary,
    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
)

@Composable
private fun TransferSwitch(state: TransferState, onSwitch: (Boolean) -> Unit) {
    val on = state is TransferState.Running || state is TransferState.Starting
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Cả hàng là một công tắc, cho dễ chạm và để trình đọc màn hình đọc một lần.
            .toggleable(value = on, role = Role.Switch, onValueChange = onSwitch)
            .heightIn(min = 72.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.transfer_switch), style = MaterialTheme.typography.titleLarge)
            Text(
                text = stringResource(
                    when (state) {
                        is TransferState.Running -> R.string.transfer_on
                        is TransferState.Starting -> R.string.transfer_starting
                        else -> R.string.transfer_off
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = if (state is TransferState.Running) MunColors.Accent else MunColors.TextSecondary,
            )
        }
        Switch(
            checked = on,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = MunColors.Accent,
                checkedThumbColor = MunColors.Background,
            ),
        )
    }
}

@Composable
private fun ConnectDetails(url: String, pin: String) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        AddressAndPin(url, pin)
        ScanCode(url, Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
private fun AddressAndPin(url: String, pin: String) {
    Column {
        Label(stringResource(R.string.transfer_address))
        // Không cắt bớt: thiếu một số là gõ sai địa chỉ.
        Text(url, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Label(stringResource(R.string.transfer_pin), Modifier.padding(top = 20.dp))
        // Đọc từng số, không đọc thành "bốn trăm nghìn".
        val spoken = stringResource(R.string.transfer_pin_spoken, pin.toList().joinToString(" "))
        Text(
            text = pin.chunked(3).joinToString(" "),
            style = MaterialTheme.typography.displaySmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
        )
    }
}

@Composable
private fun Label(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = MunColors.TextSecondary, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun ScanCode(url: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        QrCode(
            text = url,
            description = stringResource(R.string.transfer_qr, url),
            modifier = Modifier.size(200.dp).clip(RoundedCornerShape(8.dp)),
        )
        Label(stringResource(R.string.transfer_scan), Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun FilesHeader(log: TransferLog) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp)) {
        Text(
            stringResource(R.string.transfer_files),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        val saved = pluralStringResource(R.plurals.transfer_saved, log.saved, log.saved)
        val failed = pluralStringResource(R.plurals.transfer_failed_count, log.failed, log.failed)
        Text(
            text = if (log.failed == 0) saved else stringResource(R.string.joined, saved, failed),
            style = MaterialTheme.typography.bodyMedium,
            color = MunColors.TextSecondary,
        )
    }
}

@Composable
private fun FileRow(event: TransferEvent) {
    Column(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(event.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        when (event) {
            is TransferEvent.Progress -> {
                val part = if (event.total == 0L) 1f else event.received.toFloat() / event.total
                val size = Formatter.formatShortFileSize(LocalContext.current, event.total)
                Label(stringResource(R.string.transfer_progress, (part * 100).toInt(), size))
                LinearProgressIndicator(
                    progress = { part },
                    color = MunColors.Accent,
                    trackColor = MunColors.Raised,
                    drawStopIndicator = {},
                    modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                )
            }
            is TransferEvent.Done -> Label(stringResource(R.string.transfer_done))
            is TransferEvent.Failed ->
                Text(event.reason, style = MaterialTheme.typography.bodyMedium, color = MunColors.TextPrimary)
        }
    }
}
