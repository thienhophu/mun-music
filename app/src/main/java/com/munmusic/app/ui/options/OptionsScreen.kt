package com.munmusic.app.ui.options

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.munmusic.app.R
import com.munmusic.app.loudness.LoudnessProgress
import com.munmusic.app.ui.BackButton
import com.munmusic.app.ui.Note
import com.munmusic.app.ui.SwitchRow
import com.munmusic.app.ui.topBarInsets

/** Các lựa chọn của app. [progress] là việc đo độ to của các bài, chỉ hiện khi công tắc đang bật. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionsScreen(balanced: Boolean, progress: LoudnessProgress?, onBalance: (Boolean) -> Unit, onBack: () -> Unit) {
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.options), maxLines = 1) },
                navigationIcon = { BackButton(onBack) },
                windowInsets = topBarInsets(),
            )
        },
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = insets) {
            item(key = "balance") {
                SwitchRow(
                    title = stringResource(R.string.balance_volume),
                    detail = stringResource(R.string.balance_volume_detail),
                    on = balanced,
                    onSwitch = onBalance,
                )
            }
            if (balanced && progress != null) item(key = "progress") { Note(progressText(progress)) }
            item(key = "note") { Note(stringResource(R.string.balance_volume_note)) }
        }
    }
}

@Composable
private fun progressText(progress: LoudnessProgress): String = when {
    progress.done < progress.total -> stringResource(R.string.balance_volume_checking, progress.done, progress.total)
    progress.failed > 0 -> pluralStringResource(R.plurals.balance_volume_failed, progress.failed, progress.failed)
    else -> stringResource(R.string.balance_volume_checked)
}
