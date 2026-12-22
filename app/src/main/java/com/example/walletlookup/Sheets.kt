package com.example.walletlookup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.DialogProperties

// Short tasks and choices: a sheet from the bottom on phones, a small dialog on tablets. One look for all of them.

/**
 * A short task. On phones a bottom sheet with its main button at the bottom, above the keyboard; on tablets a dialog.
 * [typed]: something was typed, so a tap beside it or a swipe down doesn't throw it away (Close and Back still do).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BatSheet(
    title: String,
    onDismiss: () -> Unit,
    primary: String? = null,
    onPrimary: () -> Unit = {},
    enabled: Boolean = true,
    secondary: String? = null,
    onSecondary: () -> Unit = {},
    typed: Boolean = false,
    /** False for a title that is your own words (a wallet's name). */
    translateTitle: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    // The smallest side: turning the phone doesn't swap the sheet for a dialog halfway through.
    if (LocalConfiguration.current.smallestScreenWidthDp >= 600) {
        AlertDialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(dismissOnClickOutside = !typed),
            title = { Text(title, translate = translateTitle, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(Space.s), content = content) },
            confirmButton = { if (primary != null) TextButton(onClick = onPrimary, enabled = enabled) { Text(primary) } },
            dismissButton = {
                Row {
                    if (secondary != null) TextButton(onClick = onSecondary) { Text(secondary) }
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            },
        )
        return
    }
    val keep by rememberUpdatedState(typed)
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || !keep })
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(Modifier.fillMaxWidth().padding(bottom = Space.m)) {
            Row(Modifier.padding(start = Space.l, end = Space.s), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleLarge, translate = translateTitle, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).semantics { heading() })
                IconAction(R.drawable.ic_x, "Close", onDismiss, tint = Muted)
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = Space.l, vertical = Space.s),
                Arrangement.spacedBy(Space.s), content = content,
            )
            if (primary != null || secondary != null) Row(
                Modifier.fillMaxWidth().padding(horizontal = Space.l).padding(top = Space.s),
                horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (secondary != null) SecondaryButton(secondary, onSecondary, Modifier.weight(1f))
                if (primary != null) PrimaryButton(primary, onPrimary, Modifier.weight(1f), enabled = enabled)
            }
        }
    }
}

/** "Delete this?": the one question asked before something can't be brought back. */
@Composable
internal fun ConfirmDelete(title: String, text: String, onDismiss: () -> Unit, action: String = "Delete", onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, translate = false, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(action, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Opens the keyboard for this field at once: it's the only thing to fill in. */
internal fun Modifier.autoFocus(): Modifier = composed {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(350) // once the sheet has opened
        runCatching { focus.requestFocus() }
    }
    focusRequester(focus)
}

/** Addresses, transaction IDs and keys: no autocorrect, no capitals, nothing learned. */
internal val CodeKeys = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
    keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done)

/** Names and folders. */
internal val NameKeys = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done)

/** Passwords: the keyboard neither suggests nor remembers them. */
internal val PasswordKeys = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done)

// The longest a name, folder and note can be.
internal const val MAX_NAME = 60
internal const val MAX_FOLDER = 40
internal const val MAX_NOTE = 500
/** Longer than any address or transaction ID. */
internal const val MAX_ADDRESS = 200
