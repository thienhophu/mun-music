package com.munmusic.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.munmusic.app.R
import com.munmusic.app.ui.theme.MunColors

// Phần giao diện nhỏ mà nhiều màn hình dùng chung.

@Composable
internal fun SecondaryText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MunColors.TextSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
    }
}

/** Thanh trên tránh cả tai thỏ khi xoay ngang. */
@Composable
internal fun topBarInsets(): WindowInsets =
    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)

/** Thông báo ngắn giữa màn hình; cuộn được để không bị cắt khi chữ to hoặc màn hình thấp. */
@Composable
internal fun EmptyState(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_note),
            contentDescription = null,
            tint = MunColors.TextSecondary,
            modifier = Modifier.size(48.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp),
        )
        if (detail != null) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MunColors.TextSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (action != null) Box(Modifier.padding(top = 16.dp)) { action() }
    }
}

/** Đang chờ dữ liệu, khác với [EmptyState]: chưa biết là có hay không. */
@Composable
internal fun LoadingState(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.loading)
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.semantics { contentDescription = label })
    }
}

/** Một hàng gồm ảnh, tên và dòng phụ; cao tối thiểu 68 dp và tự cao thêm khi chữ to. [isCurrent]: bài hiện tại. */
@Composable
internal fun MediaRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
    isCurrent: Boolean = false,
    trailing: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val currentLabel = stringResource(R.string.current_track)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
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
            if (subtitle != null) SecondaryText(subtitle)
        }
        trailing()
    }
}

/** Lời giải thích dưới một công tắc. */
@Composable
internal fun Note(text: String) = Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium,
    color = MunColors.TextSecondary,
    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
)

/** Cả hàng là một công tắc, cho dễ chạm và để trình đọc màn hình đọc một lần. */
@Composable
internal fun SwitchRow(
    title: String,
    detail: String,
    on: Boolean,
    onSwitch: (Boolean) -> Unit,
    detailColor: Color = MunColors.TextSecondary,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = on, role = Role.Switch, onValueChange = onSwitch)
            .heightIn(min = 72.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = detailColor)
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

/** "3:05", hoặc "1:02:09" khi dài hơn một tiếng. */
internal fun formatDuration(ms: Long): String {
    val seconds = ms / 1000
    val tail = "%02d".format(seconds % 60)
    val minutes = seconds / 60
    return if (minutes < 60) "$minutes:$tail" else "${minutes / 60}:${"%02d".format(minutes % 60)}:$tail"
}
