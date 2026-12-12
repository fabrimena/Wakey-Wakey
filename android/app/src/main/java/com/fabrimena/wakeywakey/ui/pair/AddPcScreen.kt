package com.fabrimena.wakeywakey.ui.pair

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fabrimena.wakeywakey.net.DiscoveredPc
import com.fabrimena.wakeywakey.net.PeerKind
import com.fabrimena.wakeywakey.ui.appViewModel
import com.fabrimena.wakeywakey.ui.components.MessageDialog
import com.fabrimena.wakeywakey.ui.theme.Accent

@Composable
fun AddPcScreen(onDone: () -> Unit) {
    val viewModel = appViewModel { AddPcViewModel(it) }
    val state by viewModel.state.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            IconButton(onClick = { if (state.selected != null) viewModel.select(null) else onDone() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Atrás")
            }
            Text("Agregar equipo", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (state.selected == null) {
                IconButton(onClick = viewModel::search, enabled = !state.searching) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Buscar de nuevo")
                }
            }
        }

        val selected = state.selected
        if (selected == null) {
            DiscoveryStep(state, onSelect = viewModel::select)
        } else {
            PinStep(selected, state, onPair = viewModel::pair)
        }
    }

    state.pairedName?.let { name ->
        if (state.pairedRelay) {
            MessageDialog(
                title = "Relay vinculado",
                message = "$name quedó vinculado. Cuando estés fuera de casa, Encender le pedirá a este relay " +
                    "que despierte la PC. Para eso este celular necesita Tailscale encendido.",
                onDismiss = onDone,
            )
        } else {
            MessageDialog(
                title = "PC vinculada",
                message = "$name quedó vinculada. Desde ahora puedes encenderla y controlarla, también " +
                    "desde otras redes si ambos equipos tienen Tailscale.",
                onDismiss = onDone,
            )
        }
    }
}

@Composable
private fun DiscoveryStep(state: AddPcState, onSelect: (DiscoveredPc) -> Unit) {
    Spacer(Modifier.height(12.dp))
    Text(
        text = "1. En la PC, abre el ícono de Wakey-Wakey junto al reloj y elige Vincular un celular. En un " +
            "relay, toca Vincular un celular.\n" +
            "2. Elige el equipo aquí abajo y escribe el PIN que muestra.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(20.dp))

    when {
        !state.onLocalNetwork -> Notice(
            "Conecta el celular al mismo Wi-Fi que el equipo. Por seguridad, vincular solo se permite en la misma red.",
        )
        state.searching && state.found.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.size(12.dp))
            Text("Buscando equipos en la red…")
        }
        state.found.isEmpty() -> Notice(
            "No se encontró ningún equipo. Revisa que Wakey-Wakey esté instalada en la PC (o el relay " +
                "encendido) y que ambos estén en la misma red, y vuelve a buscar.",
        )
        else -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            state.found.forEach { pc ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(pc) },
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Text(pc.name, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        val kind = if (pc.kind == PeerKind.RELAY) "Relay · " else ""
                        Text(
                            text = kind + if (pc.pairing) "Mostrando PIN · ${pc.address}" else "Sin PIN activo · ${pc.address}",
                            color = if (pc.pairing) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PinStep(pc: DiscoveredPc, state: AddPcState, onPair: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Spacer(Modifier.height(16.dp))
    Text(pc.name, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(6.dp))
    Text(
        if (pc.kind == PeerKind.RELAY) "Escribe el PIN de 6 dígitos que aparece en el relay." else "Escribe el PIN de 6 dígitos que aparece en la PC.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(20.dp))
    OutlinedTextField(
        value = pin,
        onValueChange = { value -> pin = value.filter(Char::isDigit).take(6) },
        singleLine = true,
        enabled = !state.pairing,
        textStyle = TextStyle(fontSize = 32.sp, letterSpacing = 8.sp, textAlign = TextAlign.Center),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onPair(pin) }),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focus),
    )
    state.error?.let {
        Spacer(Modifier.height(10.dp))
        Text(it, color = MaterialTheme.colorScheme.error)
    }
    Spacer(Modifier.height(20.dp))
    Button(
        onClick = { onPair(pin) },
        enabled = pin.length == 6 && !state.pairing,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (state.pairing) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Text("Vincular")
        }
    }
}

@Composable
private fun Notice(text: String) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Text(text, modifier = Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
