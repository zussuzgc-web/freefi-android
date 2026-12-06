@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class
)

package com.freeturn.app.ui.screens.support

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.freeturn.app.R
import com.freeturn.app.domain.support.SupportAttachmentStore
import com.freeturn.app.ui.theme.Spacing
import com.freeturn.app.viewmodel.support.SupportChatViewModel
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Чат поддержки (сторона пользователя): сообщения поддержке через statusd
 * сервера, ответы приходят тем же чатом. Опрос включается навигацией
 * (startPolling/stopPolling вьюмодели), экрану остаётся ввод и вывод истории.
 */
@Composable
fun SupportChatScreen(
    state: SupportChatViewModel.State,
    onBack: () -> Unit,
    onSend: (String, (Boolean) -> Unit) -> Unit,
    onSendAttachment: (SupportAttachmentStore.CopyResult.Ok, String, (Boolean) -> Unit) -> Unit,
    onClearError: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val attachmentStore: SupportAttachmentStore = koinInject()
    val snackbarHostState = remember { SnackbarHostState() }
    var input by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf<SupportAttachmentStore.CopyResult.Ok?>(null) }
    val currentPending by rememberUpdatedState(pending)
    val currentSending by rememberUpdatedState(state.sending)
    val listState = rememberLazyListState()

    DisposableEffect(Unit) {
        onDispose {
            if (!currentSending) currentPending?.let { attachmentStore.delete(it.file) }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            when (val result = attachmentStore.copy(uri)) {
                is SupportAttachmentStore.CopyResult.Ok -> pending = result
                SupportAttachmentStore.CopyResult.TooLarge ->
                    snackbarHostState.showSnackbar(context.getString(R.string.support_attachment_too_large))
                SupportAttachmentStore.CopyResult.Unreadable ->
                    snackbarHostState.showSnackbar(context.getString(R.string.support_attachment_unreadable))
            }
        }
    }

    // Новое сообщение - показать его, а не дно истории.
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.size - 1)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.support_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painterResource(R.drawable.arrow_back_24px),
                            contentDescription = stringResource(R.string.back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            ChatInputRow(
                input = input,
                onInput = { input = it },
                sending = state.sending,
                onAttach = { filePicker.launch(arrayOf("*/*")) },
                onSend = {
                    val attachment = pending
                    if (attachment != null) {
                        onSendAttachment(attachment, input) { ok ->
                            if (ok) {
                                input = ""
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        context.getString(R.string.support_attachment_sent)
                                    )
                                }
                            }
                        }
                        pending = null
                    } else if (input.isNotBlank()) {
                        onSend(input) { ok -> if (ok) input = "" }
                    }
                },
                pendingName = pending?.name,
                sendingAttachmentName = state.sendingAttachmentName,
                onCancelPending = {
                    pending?.let { attachmentStore.delete(it.file) }
                    pending = null
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            state.error?.let { error ->
                ErrorBanner(text = supportErrorText(error), onDismiss = onClearError)
            }
            if (state.messages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(Spacing.lg),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        stringResource(R.string.support_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                    contentPadding = PaddingValues(
                        horizontal = Spacing.lg,
                        vertical = Spacing.md
                    )
                ) {
                    itemsIndexed(
                        state.messages,
                        // Индекс в ключе: два одинаковых сообщения в одну секунду
                        // без него дают дубликат ключа и крэш LazyColumn.
                        key = { idx, msg ->
                            "$idx-${msg.t}-${msg.from}-${msg.text.hashCode()}-${msg.attachment?.id.orEmpty()}"
                        }
                    ) { _, message ->
                        MessageBubble(message, own = message.from != "admin")
                    }
                }
            }
        }
    }
}

/** Текст ошибки по коду из вьюмодели. */
@Composable
private fun supportErrorText(error: String): String = when (error) {
    "rate_limited" -> stringResource(R.string.support_error_rate_limited)
    "too_long" -> stringResource(R.string.support_error_too_long)
    "too_large" -> stringResource(R.string.support_error_too_large)
    "bad_type" -> stringResource(R.string.support_error_bad_type)
    "quota_exceeded" -> stringResource(R.string.support_error_quota_exceeded)
    "bad_input" -> stringResource(R.string.support_error_bad_input)
    else -> stringResource(R.string.support_error_unreachable)
}

/** Плашка ошибки над чатом, исчезает по тапу. */
@Composable
private fun ErrorBanner(text: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
    ) {
        TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
            Text(text, textAlign = TextAlign.Center)
        }
    }
}
