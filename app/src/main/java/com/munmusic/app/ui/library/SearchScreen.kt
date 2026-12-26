package com.munmusic.app.ui.library

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import com.munmusic.app.R
import com.munmusic.app.library.LibraryIndex
import com.munmusic.app.library.Track
import com.munmusic.app.ui.BackButton
import com.munmusic.app.ui.EmptyState
import com.munmusic.app.ui.topBarInsets

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    index: LibraryIndex,
    playingId: Long?,
    onPlay: (tracks: List<Track>, startIndex: Int) -> Unit,
    onMore: (Track) -> Unit,
    onBack: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val results = remember(index, query) { index.search(query) }

    // Mở bàn phím khi vừa vào, không mở lại sau khi xoay máy.
    val focus = remember { FocusRequester() }
    var focused by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!focused) focus.requestFocus()
        focused = true
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { SearchField(query, { query = it }, Modifier.fillMaxWidth().focusRequester(focus)) },
                navigationIcon = { BackButton(onBack) },
                windowInsets = topBarInsets(),
            )
        },
    ) { insets ->
        if (query.isNotBlank() && results.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.search_empty),
                detail = stringResource(R.string.search_empty_detail),
                modifier = Modifier.padding(insets),
            )
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = insets) {
                trackItems(results, playingId, onPlay, onMore)
            }
        }
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier) {
    val focusManager = LocalFocusManager.current
    val label = stringResource(R.string.search)
    TextField(
        value = query,
        onValueChange = onQuery,
        // Ô không có nhãn nhìn thấy; chữ gợi ý mất ngay khi gõ nên trình đọc màn hình cần tên riêng.
        modifier = modifier.semantics { contentDescription = label },
        singleLine = true,
        placeholder = {
            Text(stringResource(R.string.search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQuery("") }) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.search_clear))
                }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}
