package com.dslrsync.app.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.dslrsync.app.camera.SessionState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(vm: MainViewModel, state: SessionState) {
    val busy = state is SessionState.Connecting
    Scaffold(topBar = { TopAppBar(title = { Text("DSLR Sync") }) }) { padding ->
        Column(
            Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Antes de conectar", style = MaterialTheme.typography.titleMedium)
                    Text("1. Na câmera: MENU → Configuração (chave) → Wi-Fi → Conexão de rede → Ativar.")
                    Text("2. Toque em \"Conectar à câmera\" e escolha a rede dela (ex.: D5300_1234567) no aviso do Android.")
                    Text("3. Escolha as fotos e vídeos; o download continua com a tela bloqueada ou o app fechado.")
                }
            }

            OutlinedTextField(
                value = vm.ssidPrefix,
                onValueChange = { vm.ssidPrefix = it },
                label = { Text("Nome da rede começa com") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = vm.password,
                onValueChange = { vm.password = it },
                label = { Text("Senha do Wi-Fi (vazio se a rede for aberta)") },
                singleLine = true,
                enabled = !busy,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = { vm.connect(useCurrentWifi = false) },
                enabled = !busy && vm.ssidPrefix.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Conectar à câmera") }

            OutlinedButton(
                onClick = { vm.connect(useCurrentWifi = true) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Já conectei pelo Wi-Fi do Android") }

            when (state) {
                is SessionState.Connecting -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        if (state.step == SessionState.Step.WIFI) "Conectando ao Wi-Fi da câmera…" else "Abrindo sessão com a câmera…",
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = vm::disconnect) { Text("Cancelar") }
                }
                is SessionState.Failed -> Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        state.message,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                else -> Unit
            }

            var advanced by rememberSaveable { mutableStateOf(vm.cameraIp.isNotBlank()) }
            TextButton(onClick = { advanced = !advanced }) {
                Text(if (advanced) "Ocultar opções avançadas" else "Opções avançadas")
            }
            if (advanced) {
                OutlinedTextField(
                    value = vm.cameraIp,
                    onValueChange = { vm.cameraIp = it },
                    label = { Text("IP da câmera (vazio = automático)") },
                    placeholder = { Text("192.168.1.1") },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            BatteryOptimizationCard()
        }
    }
}

/** Sugere liberar o app da otimização de bateria (fabricantes que matam apps em segundo plano). */
@SuppressLint("BatteryLife")
@Composable
private fun BatteryOptimizationCard() {
    val context = LocalContext.current
    val pm = remember { context.getSystemService(PowerManager::class.java) }
    var ignoring by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName)) }
    LifecycleResumeEffect(Unit) {
        ignoring = pm.isIgnoringBatteryOptimizations(context.packageName)
        onPauseOrDispose { }
    }
    if (ignoring) return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Downloads longos com a tela bloqueada", style = MaterialTheme.typography.titleSmall)
            Text(
                "Alguns celulares (Samsung, Xiaomi, Motorola…) encerram apps em segundo plano. " +
                    "Libere o DSLR Sync da otimização de bateria para o download não ser interrompido.",
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri()),
                )
            }) { Text("Liberar") }
        }
    }
}
