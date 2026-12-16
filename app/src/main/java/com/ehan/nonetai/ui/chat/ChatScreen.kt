package com.ehan.nonetai.ui.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ehan.nonetai.data.db.ConversationEntity
import com.ehan.nonetai.data.db.DocumentEntity
import com.ehan.nonetai.data.model.formatBytes
import com.ehan.nonetai.speech.rememberSpeechInput
import com.ehan.nonetai.speech.rememberTextSpeaker
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    onOpenModels: () -> Unit,
    onOpenDocuments: () -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: ChatViewModel = viewModel(factory = ChatViewModel.Factory),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val documentSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var deleteTarget by remember { mutableStateOf<ConversationEntity?>(null) }
    var showDocumentPicker by remember { mutableStateOf(false) }
    var isListening by remember { mutableStateOf(false) }
    var voiceBase by remember { mutableStateOf("") }

    val speaker = rememberTextSpeaker(onError = viewModel::showError)
    val speech = rememberSpeechInput(
        onPartialText = { spoken ->
            viewModel.updateInput(
                if (voiceBase.isBlank()) spoken else "$voiceBase $spoken",
            )
        },
        onFinalText = { spoken ->
            viewModel.updateInput(
                if (voiceBase.isBlank()) spoken else "$voiceBase $spoken",
            )
        },
        onError = viewModel::showError,
        onListeningChanged = { isListening = it },
    )

    val recordAudioPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            voiceBase = state.input.trim()
            speech.start()
        } else {
            viewModel.showError(
                "Izin mikrofon ditolak. Input suara butuh izin mikrofon, tapi chat teks tetap bisa dipakai.",
            )
        }
    }

    // Shown while the AI answers so the user can stop it from outside the app.
    // The permission is optional: chat keeps working if it is denied.
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    LaunchedEffect(Unit) { viewModel.refreshModelState() }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            val prefs = context.getSharedPreferences("permissions", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("notification_permission_asked", false)) {
                prefs.edit().putBoolean("notification_permission_asked", true).apply()
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // One-shot TTS event emitted by the ViewModel when a reply finishes.
    LaunchedEffect(state.speakText) {
        state.speakText?.let { answer ->
            speaker.speak(answer)
            viewModel.consumeSpeakText()
        }
    }

    fun startNewChat() {
        speaker.stop()
        speech.cancel()
        viewModel.newChat()
    }

    fun startVoiceInput() {
        if (isListening) {
            speech.stop()
            return
        }
        speaker.stop()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            voiceBase = state.input.trim()
            speech.start()
        } else {
            recordAudioPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            DrawerContent(
                state = state,
                onNewChat = {
                    startNewChat()
                    scope.launch { drawerState.close() }
                },
                onSelectConversation = { id ->
                    speaker.stop()
                    speech.cancel()
                    viewModel.selectConversation(id)
                    scope.launch { drawerState.close() }
                },
                onDeleteConversation = { deleteTarget = it },
                onOpenModels = {
                    onOpenModels()
                    scope.launch { drawerState.close() }
                },
                onOpenDocuments = {
                    onOpenDocuments()
                    scope.launch { drawerState.close() }
                },
                onOpenSettings = {
                    onOpenSettings()
                    scope.launch { drawerState.close() }
                },
            )
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                state.activeTitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = state.model?.displayName ?: "Belum ada model",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Filled.Menu, contentDescription = "Daftar chat")
                        }
                    },
                    actions = {
                        IconButton(onClick = ::startNewChat) {
                            Icon(Icons.Filled.Add, contentDescription = "Chat baru")
                        }
                        IconButton(
                            onClick = { showDocumentPicker = true },
                            enabled = !state.generating,
                        ) {
                            Icon(Icons.Filled.AttachFile, contentDescription = "Pilih dokumen")
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Filled.Settings, contentDescription = "Pengaturan")
                        }
                    },
                )
            },
            bottomBar = {
                Column {
                    if (state.documentId != null) {
                        AttachedDocumentBar(
                            name = state.documentName
                                ?: state.documents.firstOrNull { it.id == state.documentId }?.name
                                ?: "Dokumen",
                            onOpen = { showDocumentPicker = true },
                            onRemove = { viewModel.attachDocument(null) },
                        )
                    }
                    ChatInputBar(
                        value = state.input,
                        onValueChange = viewModel::updateInput,
                        generating = state.generating,
                        ready = state.modelReady && state.deviceSupported,
                        listening = isListening,
                        onMicClick = ::startVoiceInput,
                        onSend = {
                            speaker.stop()
                            if (isListening) speech.stop()
                            viewModel.send()
                        },
                        onStop = {
                            speaker.stop()
                            viewModel.stopGenerating()
                        },
                    )
                }
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                state.error?.let { message ->
                    ErrorBanner(message = message, onDismiss = viewModel::dismissError)
                }
                when {
                    !state.deviceSupported -> UnsupportedCard()
                    !state.modelReady -> ModelMissingCard(
                        modelName = state.model?.displayName,
                        onOpenModels = onOpenModels,
                    )
                    else -> ChatContent(
                        state = state,
                        onSuggestion = viewModel::updateInput,
                        onSpeak = speaker::speak,
                    )
                }
            }
        }
    }

    deleteTarget?.let { conversation ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Hapus chat?") },
            text = { Text("\"${conversation.title}\" dan semua pesannya akan dihapus.") },
            confirmButton = {
                TextButton(onClick = {
                    speaker.stop()
                    speech.cancel()
                    viewModel.deleteConversation(conversation.id)
                    deleteTarget = null
                }) { Text("Hapus") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Batal") }
            },
        )
    }

    if (showDocumentPicker) {
        ModalBottomSheet(
            onDismissRequest = { showDocumentPicker = false },
            sheetState = documentSheetState,
        ) {
            DocumentPickerSheet(
                documents = state.documents,
                selectedId = state.documentId,
                onSelect = { id ->
                    viewModel.attachDocument(id)
                    showDocumentPicker = false
                },
                onManage = {
                    showDocumentPicker = false
                    onOpenDocuments()
                },
            )
        }
    }
}

@Composable
private fun DocumentPickerSheet(
    documents: List<DocumentEntity>,
    selectedId: Long?,
    onSelect: (Long?) -> Unit,
    onManage: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            Text("Dokumen untuk chat ini", style = MaterialTheme.typography.titleMedium)
            Text(
                "Model mencari jawaban di dokumen yang dipilih. Kutipan yang relevan " +
                    "dikirim ke model secara lokal.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))

        ListItem(
            headlineContent = { Text("Tanpa dokumen") },
            supportingContent = { Text("Jawab dari pengetahuan model") },
            leadingContent = { Icon(Icons.Filled.Close, contentDescription = null) },
            trailingContent = {
                if (selectedId == null) Icon(Icons.Filled.Check, contentDescription = "Dipilih")
            },
            modifier = Modifier.clickable { onSelect(null) },
        )

        documents.forEach { document ->
            ListItem(
                headlineContent = {
                    Text(document.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = {
                    Text("${document.chunkCount} potongan • ${formatBytes(document.sizeBytes)}")
                },
                leadingContent = { Icon(Icons.Filled.Description, contentDescription = null) },
                trailingContent = {
                    if (selectedId == document.id) {
                        Icon(Icons.Filled.Check, contentDescription = "Dipilih")
                    }
                },
                modifier = Modifier.clickable { onSelect(document.id) },
            )
        }

        if (documents.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "Belum ada dokumen. Tambahkan PDF atau TXT dulu.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(onClick = onManage) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Tambah dokumen")
                }
            }
        }

        HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
        TextButton(
            onClick = onManage,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Kelola dokumen")
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun AttachedDocumentBar(
    name: String,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(tonalElevation = 2.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Description,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                name,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onOpen) { Text("Ganti") }
            IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Lepas dokumen",
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun ChatContent(
    state: ChatUiState,
    onSuggestion: (String) -> Unit,
    onSpeak: (String) -> Unit,
) {
    val streaming = state.streamingText

    if (state.messages.isEmpty() && streaming == null && !state.generating) {
        WelcomeState(onSuggestion = onSuggestion)
        return
    }

    val listState = rememberLazyListState()
    val itemCount = state.messages.size + if (state.generating) 1 else 0

    LaunchedEffect(itemCount, streaming?.length?.div(160)) {
        if (itemCount > 0) listState.scrollToItem(itemCount - 1)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(state.messages, key = { it.id }) { message ->
            MessageBubble(message = message, onSpeak = { onSpeak(message.content) })
        }
        if (state.generating) {
            item(key = "pending") {
                if (streaming != null) {
                    StreamingBubble(
                        text = streaming,
                        modelName = state.model?.displayName ?: "NoNet AI",
                    )
                } else {
                    PreparingRow(
                        modelName = state.model?.displayName,
                        detail = state.preparingDetail,
                    )
                }
            }
        }
    }
}

@Composable
private fun WelcomeState(onSuggestion: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Filled.AutoAwesome,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "Halo, gua NoNet AI",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Semua chat diproses di HP lu. Nggak ada data yang keluar dari perangkat.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        listOf(
            "Jelaskan cara kerja AI offline",
            "Buat rencana makan sehat seminggu",
            "Tulis pantun receh buat teman",
        ).forEach { prompt ->
            SuggestionChip(
                onClick = { onSuggestion(prompt) },
                label = { Text(prompt) },
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun MessageBubble(message: UiMessage, onSpeak: () -> Unit) {
    val isUser = message.role == ChatRole.USER
    val clipboard = LocalClipboardManager.current

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        Bubble(
            text = message.content,
            isUser = isUser,
            modelName = "NoNet AI",
            // Leave room for the speak/copy buttons next to long answers.
            modifier = if (isUser) Modifier else Modifier.weight(1f, fill = false),
        )
        if (!isUser) {
            IconButton(
                onClick = onSpeak,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = "Bacakan jawaban",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = { clipboard.setText(AnnotatedString(message.content)) },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    Icons.Filled.ContentCopy,
                    contentDescription = "Salin jawaban",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StreamingBubble(text: String, modelName: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
    ) {
        Bubble(text = "$text▍", isUser = false, modelName = modelName)
    }
}

@Composable
private fun Bubble(
    text: String,
    isUser: Boolean,
    modelName: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (isUser) colors.primary else colors.surfaceVariant,
        contentColor = if (isUser) colors.onPrimary else colors.onSurface,
        shape = RoundedCornerShape(
            topStart = 20.dp,
            topEnd = 20.dp,
            bottomStart = if (isUser) 20.dp else 4.dp,
            bottomEnd = if (isUser) 4.dp else 20.dp,
        ),
        modifier = modifier.widthIn(max = 340.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            if (!isUser) {
                Text(
                    modelName,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }
            SelectionContainer {
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun PreparingRow(modelName: String?, detail: String?) {
    var seconds by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            seconds += 1
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                detail ?: "Menyiapkan ${modelName ?: "model"}…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            buildString {
                if (seconds > 0) append("Sudah ${seconds} detik. ")
                append(
                    "Ini bukan unduhan—model dibaca dari penyimpanan HP. Pertama kali " +
                        "bisa 10–60 detik tergantung HP; pesan berikutnya lebih cepat.",
                )
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.ErrorOutline, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("Tutup") }
        }
    }
}

@Composable
private fun ModelMissingCard(modelName: String?, onOpenModels: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ElevatedSuggestionCard(
            icon = { Icon(Icons.Filled.Download, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary) },
            title = "Model AI belum diunduh",
            body = if (modelName != null) {
                "\"$modelName\" belum tersedia di HP ini. Unduh sekali lewat internet, " +
                    "setelah itu semua chat jalan 100% offline."
            } else {
                "Unduh model AI sekali lewat internet. Setelah itu semua chat jalan 100% offline."
            },
            actionLabel = "Buka Model AI",
            onAction = onOpenModels,
        )
    }
}

@Composable
private fun UnsupportedCard() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ElevatedSuggestionCard(
            icon = { Icon(Icons.Filled.ErrorOutline, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.error) },
            title = "HP ini belum didukung",
            body = "Mesin AI lokal membutuhkan perangkat Android 64-bit (arm64). " +
                "Coba pasang aplikasi ini di HP lain.",
            actionLabel = null,
            onAction = {},
        )
    }
}

@Composable
private fun ElevatedSuggestionCard(
    icon: @Composable () -> Unit,
    title: String,
    body: String,
    actionLabel: String?,
    onAction: () -> Unit,
) {
    Surface(
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            icon()
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null) {
                Spacer(Modifier.height(4.dp))
                FilledTonalButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@Composable
private fun ChatInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    generating: Boolean,
    ready: Boolean,
    listening: Boolean,
    onMicClick: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(if (listening) "Mendengarkan…" else "Tanya apa aja…")
                },
                maxLines = 5,
                shape = RoundedCornerShape(24.dp),
                enabled = !generating,
                trailingIcon = {
                    IconButton(
                        onClick = onMicClick,
                        enabled = ready && !generating,
                    ) {
                        Icon(
                            imageVector = if (listening) Icons.Filled.Stop else Icons.Filled.Mic,
                            contentDescription = if (listening) {
                                "Berhenti mendengarkan"
                            } else {
                                "Input suara"
                            },
                            tint = if (listening) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                },
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = if (generating) onStop else onSend,
                enabled = generating || (ready && value.isNotBlank()),
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (generating) Icons.Filled.Stop else Icons.AutoMirrored.Filled.Send,
                    contentDescription = if (generating) "Stop" else "Kirim",
                )
            }
        }
    }
}

@Composable
private fun DrawerContent(
    state: ChatUiState,
    onNewChat: () -> Unit,
    onSelectConversation: (Long) -> Unit,
    onDeleteConversation: (ConversationEntity) -> Unit,
    onOpenModels: () -> Unit,
    onOpenDocuments: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    ModalDrawerSheet {
        Column(modifier = Modifier.fillMaxHeight()) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp)) {
                Text(
                    "NoNet AI",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "AI offline di HP lu",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FilledTonalButton(
                onClick = onNewChat,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Chat baru")
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider()

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) {
                if (state.conversations.isEmpty()) {
                    item {
                        Text(
                            "Belum ada chat tersimpan.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                items(state.conversations, key = { it.id }) { conversation ->
                    NavigationDrawerItem(
                        label = {
                            Text(
                                conversation.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        selected = conversation.id == state.activeConversationId,
                        onClick = { onSelectConversation(conversation.id) },
                        badge = {
                            IconButton(
                                onClick = { onDeleteConversation(conversation) },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = "Hapus chat",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
            }

            HorizontalDivider()
            NavigationDrawerItem(
                label = { Text("Model AI") },
                icon = { Icon(Icons.Filled.Download, null) },
                selected = false,
                onClick = onOpenModels,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            NavigationDrawerItem(
                label = { Text("Dokumen") },
                icon = { Icon(Icons.Filled.Description, null) },
                selected = false,
                onClick = onOpenDocuments,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            NavigationDrawerItem(
                label = { Text("Pengaturan") },
                icon = { Icon(Icons.Filled.Settings, null) },
                selected = false,
                onClick = onOpenSettings,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            Column(modifier = Modifier.padding(20.dp)) {
                Text("Model: ${state.model?.displayName ?: "-"}", style = MaterialTheme.typography.labelMedium)
                Text(
                    if (state.modelReady) "Siap dipakai offline" else "Belum diunduh",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (state.modelReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
