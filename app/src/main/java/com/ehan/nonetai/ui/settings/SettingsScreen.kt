package com.ehan.nonetai.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ehan.nonetai.BuildConfig
import com.ehan.nonetai.data.model.ModelFormat
import com.ehan.nonetai.data.settings.DEFAULT_SYSTEM_PROMPT
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.Factory),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var prompt by rememberSaveable { mutableStateOf(state.settings.systemPrompt) }
    var promptEdited by rememberSaveable { mutableStateOf(false) }
    var temperature by remember { mutableFloatStateOf(state.settings.temperature) }

    // Do not lose an edited persona when the user goes back without tapping Simpan.
    val saveAndBack: () -> Unit = {
        if (promptEdited) {
            viewModel.savePrompt(prompt)
            promptEdited = false
        }
        onBack()
    }

    // Route both the system back gesture and the top-bar button through the safe pop.
    BackHandler(onBack = saveAndBack)

    LaunchedEffect(state.settings.systemPrompt) {
        if (!promptEdited) prompt = state.settings.systemPrompt
    }
    LaunchedEffect(state.settings.temperature) { temperature = state.settings.temperature }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Pengaturan") },
                navigationIcon = {
                    IconButton(onClick = saveAndBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard("Persona") {
                Text(
                    "Instruksi sistem yang dikirim ke model di setiap percakapan.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = {
                        prompt = it
                        promptEdited = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4,
                    maxLines = 8,
                    label = { Text("System prompt") },
                )
                Text(
                    "Perubahan persona otomatis disimpan saat keluar dari layar ini.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = {
                            prompt = DEFAULT_SYSTEM_PROMPT
                            promptEdited = false
                            viewModel.resetPrompt()
                            scope.launch { snackbarHostState.showSnackbar("Persona dikembalikan ke default") }
                        },
                    ) { Text("Reset") }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = {
                            viewModel.savePrompt(prompt)
                            promptEdited = false
                            scope.launch { snackbarHostState.showSnackbar("Persona disimpan") }
                        },
                    ) { Text("Simpan") }
                }
            }

            SectionCard("Kreativitas") {
                Text(
                    "Temperature: ${"%.1f".format(temperature)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Slider(
                    value = temperature,
                    onValueChange = { temperature = it },
                    valueRange = 0f..1.5f,
                    onValueChangeFinished = { viewModel.setTemperature(temperature) },
                )
                Text(
                    "Rendah = jawaban konsisten, tinggi = lebih kreatif. Default 0.8.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionCard("Performa") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Akselerasi GPU", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Eksperimental. Kalau GPU gagal dipakai, model otomatis dijalankan di CPU.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = state.settings.preferGpu,
                        onCheckedChange = viewModel::setPreferGpu,
                    )
                }
            }

            SectionCard("Suara") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Bacakan jawaban otomatis", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Jawaban dibacakan setelah selesai. Memakai mesin TTS Android; " +
                                "suara Bahasa Indonesia sebaiknya sudah terpasang. Kalau belum, " +
                                "dipakai suara default HP.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = state.settings.speakReplies,
                        onCheckedChange = viewModel::setSpeakReplies,
                    )
                }
                Text(
                    "Input suara memakai pengenalan suara on-device Android 12+. Audio tidak " +
                        "dikirim ke server. Di HP tanpa fitur itu, tombol mikrofon akan memberi tahu.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionCard("Tentang") {
                Text("NoNet AI ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelLarge)
                Text(
                    "Asisten AI yang berjalan sepenuhnya di HP. Tidak ada chat yang dikirim ke server. " +
                        "Satu-satunya koneksi internet adalah saat mengunduh model.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                Text(
                    "Model aktif: ${state.model?.displayName ?: "-"}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    if (state.model?.isCustom == true) {
                        "Lisensi: file model impor pengguna (di luar katalog NoNet AI)"
                    } else {
                        "Lisensi: Qwen3 (Apache 2.0) • Gemma 4 (Gemma Terms of Use)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    if (state.model?.format == ModelFormat.GGUF) {
                        "Runtime: llama.cpp (CPU)"
                    } else {
                        "Runtime: LiteRT-LM (Google AI Edge)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
