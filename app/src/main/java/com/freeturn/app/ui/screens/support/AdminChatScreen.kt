@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class
)

package com.freeturn.app.ui.screens.support

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeturn.app.R
import com.freeturn.app.domain.share.SupportAttachment
import com.freeturn.app.domain.support.SupportAttachmentStore
import com.freeturn.app.ui.theme.Spacing
import com.freeturn.app.viewmodel.support.AdminChatViewModel
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.io.File

/** cid коротко: первые 8 символов + «…», чтобы карточку не распирало. */
private fun shortCid(cid: String): String =
    if (cid.length <= 8) cid.ifBlank { "—" } else cid.take(8) + "…"

/**
 * Консоль чата поддержки (админ): список обращений со всех серверов и сам
 * разговор. Состояние экрана живёт в [AdminChatViewModel]; список и разговор -
 * два состояния одного экрана, «назад» из разговора возвращает к списку.
 */
@Composable
fun AdminChatScreen(
    viewModel: AdminChatViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val conversation = state.conversation

    // Разговор на экране: «назад» возвращает к списку, а не к настройкам.
    BackHandler(enabled = conversation != null) { viewModel.closeConversation() }

    if (conversation == null) {
        ChatListScreen(
            state = state,
            onBack = onBack,
            onOpenChat = viewModel::openChat,
            onRefresh = viewModel::refreshList,
            onClearError = viewModel::clearError
        )
    } else {
        ConversationScreen(
            conversation = conversation,
            onBack = viewModel::closeConversation,
            onSend = { text, onDone -> viewModel.reply(text, onDone) },
            onSendAttachment = { att, caption, onDone ->
                viewModel.sendAttachment(att.file, att.name, att.mime, caption, onDone)
            },
            onDownload = { att, onResult -> viewModel.downloadAttachment(att, onResult) },
            onDelete = { viewModel.deleteChat() }
        )
    }
}

/** Список обращений: карточка = сервер + cid + превью + кол-во сообщений. */
@Composable
private fun ChatListScreen(
    state: AdminChatViewModel.State,
    onBack: () -> Unit,
    onOpenChat: (AdminChatViewModel.ChatEntry) -> Unit,
    onRefresh: () -> Unit,
    onClearError: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.admin_chat_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painterResource(R.drawable.arrow_back_24px),
                            contentDescription = stringResource(R.string.back)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(
                            painterResource(R.drawable.refresh_24px),
                            contentDescription = stringResource(R.string.share_users_refresh)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (state.chats.isEmpty() && !state.loading) {
                Text(
                    stringResource(R.string.admin_chat_list_empty),
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                    contentPadding = PaddingValues(
                        horizontal = Spacing.lg,
                        vertical = Spacing.md
                    )
                ) {
                    items(state.chats, key = { it.serverId + "/" + it.installId }) { entry ->
                        ChatEntryCard(entry, onClick = { onOpenChat(entry) })
                    }
                }
            }
            if (state.loading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(Spacing.lg)
                )
            }
        }
    }
    state.error?.let { error ->
        AlertDialog(
            onDismissRequest = onClearError,
            title = { Text(stringResource(R.string.error_ssh_generic)) },
            text = { Text(error) },
            confirmButton = {
                TextButton(onClick = onClearError) { Text("OK") }
            }
        )
    }
}

@Composable
private fun ChatEntryCard(
    entry: AdminChatViewModel.ChatEntry,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(
                entry.serverName.ifBlank { "Сервер" },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                "cid: ${shortCid(entry.cid)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (entry.preview.isNotBlank()) {
                Text(
                    entry.preview,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    stringResource(R.string.admin_chat_messages_format, entry.count),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    formatMessageTime(entry.updated),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Разговор с пользователем: сообщения юзера слева, свои (админ) справа. */
@Composable
private fun ConversationScreen(
    conversation: AdminChatViewModel.Conversation,
    onBack: () -> Unit,
    onSend: (String, (Boolean) -> Unit) -> Unit,
    onSendAttachment: (SupportAttachmentStore.CopyResult.Ok, String, (Boolean) -> Unit) -> Unit,
    onDownload: (SupportAttachment, (File?) -> Unit) -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val attachmentStore: SupportAttachmentStore = koinInject()
    var input by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf<SupportAttachmentStore.CopyResult.Ok?>(null) }
    val currentPending by rememberUpdatedState(pending)
    val currentSending by rememberUpdatedState(conversation.sending)
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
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

    LaunchedEffect(conversation.messages.size) {
        if (conversation.messages.isNotEmpty()) {
            listState.animateScrollToItem(conversation.messages.size - 1)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.admin_chat_title))
                        Text(
                            "cid: ${shortCid(conversation.cid)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painterResource(R.drawable.arrow_back_24px),
                            contentDescription = stringResource(R.string.back)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showDeleteConfirm = true }) {
                        Icon(
                            painterResource(R.drawable.delete_24px),
                            contentDescription = stringResource(R.string.admin_chat_delete)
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
                sending = conversation.sending,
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
                            } else {
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        context.getString(R.string.admin_chat_send_failed)
                                    )
                                }
                            }
                        }
                        pending = null
                    } else if (input.isNotBlank()) {
                        onSend(input) { ok ->
                            if (!ok) {
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        context.getString(R.string.admin_chat_send_failed)
                                    )
                                }
                            }
                        }
                    }
                },
                pendingName = pending?.name,
                sendingAttachmentName = conversation.sendingAttachmentName,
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
            if (conversation.loading && conversation.messages.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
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
                        conversation.messages,
                        // Индекс в ключе: дубликат ключа (одно и то же сообщение в
                        // одну секунду) крэшит LazyColumn.
                        key = { idx, msg ->
                            "$idx-${msg.t}-${msg.from}-${msg.text.hashCode()}-${msg.attachment?.id.orEmpty()}"
                        }
                    ) { _, message ->
                        MessageBubble(
                            message = message,
                            own = message.from == "admin",
                            onAttachmentClick = { att ->
                                onDownload(att) { file ->
                                    if (file == null) return@onDownload
                                    runCatching {
                                        val uri = FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            file
                                        )
                                        val intent = Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(uri, att.mime.ifBlank { "*/*" })
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(intent, null))
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.admin_chat_delete_title)) },
            text = { Text(stringResource(R.string.admin_chat_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    onDelete()
                }) {
                    Text(stringResource(R.string.admin_chat_delete_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}
