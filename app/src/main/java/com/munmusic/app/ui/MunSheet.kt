package com.munmusic.app.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import com.munmusic.app.ui.theme.MunColors

/** Tấm trượt từ đáy. Nằm ở cửa sổ riêng nên phải tự báo là nền tối, nếu không icon thanh trạng thái thành màu đen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MunSheet(
    onDismiss: () -> Unit,
    state: SheetState = rememberModalBottomSheetState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = MunColors.Surface,
        contentColor = MunColors.TextPrimary,
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = false,
            isAppearanceLightNavigationBars = false,
        ),
        content = content,
    )
}
