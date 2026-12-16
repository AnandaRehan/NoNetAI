package com.ehan.nonetai.ui.models

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ehan.nonetai.data.model.AiModel
import com.ehan.nonetai.data.model.DownloadState
import com.ehan.nonetai.data.model.formatBytes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(
    onBack: () -> Unit,
    viewModel: ModelsViewModel = viewModel(factory = ModelsViewModel.Factory),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var deleteTarget by remember { mutableStateOf<AiModel?>(null) }
    var importTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    var exportTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val target = importTargetId?.let { id -> state.models.firstOrNull { it.id == id } }
        importTargetId = null
        if (uri != null && target != null) viewModel.importModel(target, uri)
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val target = exportTargetId?.let { id -> state.models.firstOrNull { it.id == id } }
        exportTargetId = null
        if (uri != null && target != null) viewModel.exportModel(target, uri)
    }
    val customImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.importCustomModel(uri)
    }

    // Route both the system back gesture and the top-bar button through the safe pop.
    BackHandler(onBack = onBack)

    LaunchedEffect(Unit) { viewModel.refreshFromDisk() }
    LaunchedEffect(state.message) {
        state.message?.let { message ->
            snackbarHostState.showSnackbar(message, duration = SnackbarDuration.Long)
            viewModel.dismissMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Model AI") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { DownloadInfoCard(state) }
            item {
                OutlinedButton(
                    onClick = { customImportLauncher.launch(arrayOf("*/*")) },
                    enabled = !state.anyDownloading,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Impor model lain (.litertlm / .gguf)")
                }
            }
            items(state.models, key = { it.id }) { model ->
                ModelCard(
                    state = state,
                    model = model,
                    onDownload = { viewModel.download(model) },
                    onCancel = viewModel::cancelDownload,
                    onSelect = { viewModel.selectModel(model) },
                    onDelete = { deleteTarget = model },
                    onImport = {
                        importTargetId = model.id
                        importLauncher.launch(arrayOf("*/*"))
                    },
                    onExport = {
                        exportTargetId = model.id
                        exportLauncher.launch(model.fileName)
                    },
                )
            }
            item {
                Text(
                    text = "Ruang kosong: ${if (state.freeSpaceBytes >= 0) formatBytes(state.freeSpaceBytes) else "?"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                )
            }
        }
    }

    state.transfer?.let { transfer ->
        TransferDialog(
            transfer = transfer,
            modelName = (transfer as? ModelTransfer.Importing)?.label
                ?: state.models.firstOrNull { it.id == transfer.modelId }?.displayName
                ?: transfer.modelId,
            onCancel = viewModel::cancelTransfer,
        )
    }

    deleteTarget?.let { model ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Hapus model?") },
            text = {
                Text(
                    if (model.isCustom) {
                        "File ${model.displayName} (${formatBytes(model.sizeBytes)}) akan dihapus " +
                            "dari HP dan dari daftar model impor. Chat tetap tersimpan. Kalau " +
                            "belum dibackup, file ini tidak bisa diunduh ulang dari internet."
                    } else {
                        "File ${model.displayName} (${formatBytes(model.sizeBytes)}) akan dihapus " +
                            "dari HP. Chat tetap tersimpan, tapi model harus diunduh ulang untuk " +
                            "dipakai lagi."
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(model)
                    deleteTarget = null
                }) { Text("Hapus") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Batal") }
            },
        )
    }
}

@Composable
private fun TransferDialog(
    transfer: ModelTransfer,
    modelName: String,
    onCancel: () -> Unit,
) {
    val importing = transfer is ModelTransfer.Importing
    val knownTotal = transfer.total > 0
    val fraction = if (knownTotal) {
        (transfer.bytes.toFloat() / transfer.total).coerceIn(0f, 1f)
    } else {
        0f
    }
    val finishing = knownTotal && transfer.bytes >= transfer.total

    AlertDialog(
        onDismissRequest = {},
        title = {
            Text(if (importing) "Mengimpor model" else "Menyimpan backup")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(modelName, style = MaterialTheme.typography.titleSmall)
                if (finishing) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (importing) {
                                "Memeriksa keutuhan file model…"
                            } else {
                                "Menyelesaikan backup…"
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                } else {
                    if (knownTotal) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        if (knownTotal) {
                            "${formatBytes(transfer.bytes)} / ${formatBytes(transfer.total)} • " +
                                "${(fraction * 100).toInt()}%"
                        } else {
                            "${formatBytes(transfer.bytes)} disalin…"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    if (importing) {
                        "File disalin ke penyimpanan aplikasi. Jangan tutup aplikasi selama " +
                            "proses ini; kalau dibatalkan, file setengah jadi akan dihapus."
                    } else {
                        "File model ditulis ke lokasi yang lu pilih. Jangan tutup aplikasi " +
                            "selama proses ini."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onCancel) { Text("Batal") }
        },
    )
}

@Composable
private fun DownloadInfoCard(state: ModelsUiState) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Unduh sekali, offline selamanya", style = MaterialTheme.typography.titleSmall)
            Text(
                "Model disimpan di penyimpanan aplikasi. Setelah unduhan selesai, semua chat " +
                    "diproses di HP tanpa internet. Kalau layar ini ditutup, unduhan berhenti " +
                    "sementara dan bisa dilanjutkan nanti.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Sudah punya file model, misalnya hasil backup? Pakai tombol Impor di kartu " +
                    "model—nggak perlu unduh ulang. Model yang sudah terpasang bisa dibackup " +
                    "lewat ikon simpan.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Mau model lain yang nggak ada di daftar? Pakai tombol Impor model lain. " +
                    "Format yang didukung: .litertlm (LiteRT-LM) dan .gguf (llama.cpp). " +
                    "Untuk GGUF, pilih model chat dengan kuantisasi Q4/Q5 supaya RAM cukup.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!state.deviceSupported) {
                Text(
                    "HP ini belum mendukung mesin AI lokal. Dibutuhkan Android 64-bit (arm64).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Text(
                    "RAM terdeteksi: ${"%.1f".format(state.ramGb)} GB",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun ModelCard(
    state: ModelsUiState,
    model: AiModel,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
) {
    val download = state.downloads[model.id] ?: DownloadState.Idle
    val selected = state.selectedId == model.id

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        model.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        model.tagline,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (model.id == state.recommendedId) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        shape = RoundedCornerShape(50),
                    ) {
                        Text(
                            "Cocok untuk HP ini",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            Text(
                model.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetaText(formatBytes(model.sizeBytes))
                if (model.isCustom) {
                    MetaText("Model impor")
                } else {
                    MetaText("RAM ≥ ${model.minRamGb} GB")
                    MetaText(model.license)
                }
            }

            if (state.ramGb > 0 && state.ramGb < model.minRamGb - 0.7) {
                Text(
                    "RAM HP ini kemungkinan tidak cukup untuk model ini. Bisa dicoba, " +
                        "tapi kalau gagal, pakai model yang lebih kecil.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            when (download) {
                is DownloadState.Downloading -> {
                    val fraction = if (download.total > 0) {
                        (download.bytes.toFloat() / download.total).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${(fraction * 100).toInt()}% • ${formatBytes(download.bytes)} / ${formatBytes(download.total)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onCancel) { Text("Jeda") }
                    }
                }

                DownloadState.Verifying -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Memeriksa file model…", style = MaterialTheme.typography.bodySmall)
                    }
                }

                is DownloadState.Failed -> {
                    Text(
                        download.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Button(onClick = onDownload) { Text("Coba lagi") }
                        TextButton(
                            onClick = onImport,
                            enabled = !state.anyDownloading,
                        ) {
                            Icon(Icons.Filled.FolderOpen, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Impor file")
                        }
                    }
                }

                DownloadState.Ready -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (selected) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                shape = RoundedCornerShape(50),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Filled.Check, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Sedang dipakai", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        } else {
                            FilledTonalButton(onClick = onSelect) { Text("Pakai model ini") }
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton(
                            onClick = onExport,
                            enabled = !state.anyDownloading,
                        ) {
                            Icon(
                                Icons.Filled.SaveAlt,
                                contentDescription = "Ekspor/backup model ke penyimpanan",
                            )
                        }
                        IconButton(
                            onClick = onDelete,
                            enabled = !state.anyDownloading,
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = "Hapus model")
                        }
                    }
                }

                DownloadState.Idle -> {
                    if (model.isCustom) {
                        Text(
                            "File model ini sudah tidak ada di penyimpanan aplikasi. " +
                                "Impor ulang lewat tombol Impor model lain di atas.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(
                            onClick = onDelete,
                            enabled = !state.anyDownloading,
                        ) { Text("Hapus dari daftar") }
                    } else {
                        Button(
                            onClick = onDownload,
                            enabled = !state.anyDownloading,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Filled.Download, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Unduh ${formatBytes(model.sizeBytes)}")
                        }
                        TextButton(
                            onClick = onImport,
                            enabled = !state.anyDownloading,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Filled.FolderOpen, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Sudah punya file? Impor dari penyimpanan")
                        }
                        if (state.anyDownloading) {
                            Text(
                                "Selesaikan atau batalkan proses lain dulu.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetaText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
