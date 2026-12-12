package com.fabrimena.wakeywakey.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fabrimena.wakeywakey.WakeyApp
import com.fabrimena.wakeywakey.net.Reachability
import com.fabrimena.wakeywakey.ui.appViewModel
import com.fabrimena.wakeywakey.ui.components.ConfirmDialog
import com.fabrimena.wakeywakey.ui.components.MessageDialog
import com.fabrimena.wakeywakey.ui.components.ensureKeyAuth
import com.fabrimena.wakeywakey.ui.theme.Online
import com.fabrimena.wakeywakey.ui.theme.TextMuted
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(onAddPc: () -> Unit, onConnect: (String) -> Unit) {
    val viewModel = appViewModel { HomeViewModel(it) }
    val pcs by viewModel.pcs.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    var unpairTarget by remember { mutableStateOf<PcCard?>(null) }
    val context = LocalContext.current
    val lock = (context.applicationContext as WakeyApp).container.appLock
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        viewModel.startProbing()
        onDispose { viewModel.stopProbing() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
    ) {
        Column(Modifier.fillMaxSize()) {
            Text(
                text = "Wakey-Wakey",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(start = 24.dp, top = 24.dp, bottom = 8.dp),
            )
            val list = pcs
            when {
                list == null -> Unit
                list.isEmpty() -> EmptyState()
                else -> LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val (relays, computers) = list.partition { it.isRelay }
                    items(computers, key = { it.id }) { pc ->
                        PcCardView(
                            pc = pc,
                            onWake = { viewModel.wake(pc.id) { ensureKeyAuth(context, lock) } },
                            onConnect = { onConnect(pc.id) },
                            onUnpair = { unpairTarget = pc },
                        )
                    }
                    if (relays.isNotEmpty()) {
                        item(key = "relays-header") {
                            Column(Modifier.padding(start = 8.dp, top = 12.dp)) {
                                Text("Relays", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Encienden tus PCs cuando estás fuera de casa.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        items(relays, key = { it.id }) { relay ->
                            RelayCardView(relay = relay, onUnpair = { unpairTarget = relay })
                        }
                    }
                }
            }
        }

        ExtendedFloatingActionButton(
            onClick = onAddPc,
            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
            text = { Text("Agregar equipo") },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp),
        )
    }

    unpairTarget?.let { target ->
        ConfirmDialog(
            title = "Desvincular ${target.name}",
            message = if (target.isRelay) {
                "Se borrará la llave de este relay en el celular. Para volver a usarlo tendrás que " +
                    "vincularlo otra vez con un PIN, estando en la misma red."
            } else {
                "Se borrará la llave de esta PC en el celular. Para volver a usarla tendrás que " +
                    "vincularla otra vez con un PIN, estando en la misma red."
            },
            confirmLabel = "Desvincular",
            destructive = true,
            onConfirm = {
                unpairTarget = null
                scope.launch {
                    // La huella se pide para poder avisarle a la PC; si se cancela, igual se borra local.
                    ensureKeyAuth(context, lock)
                    viewModel.unpair(target.id)
                }
            },
            onDismiss = { unpairTarget = null },
        )
    }

    message?.let { MessageDialog(title = "Wakey-Wakey", message = it, onDismiss = viewModel::dismissMessage) }
}

@Composable
private fun PcCardView(pc: PcCard, onWake: () -> Unit, onConnect: () -> Unit, onUnpair: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(pc.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    StatusLine(pc.reachability, isRelay = false)
                }
                UnpairMenu(onUnpair)
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(end = 12.dp)) {
                OutlinedButton(onClick = onWake, enabled = pc.canWake && !pc.waking, modifier = Modifier.weight(1f)) {
                    if (pc.waking) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Encender")
                    }
                }
                Button(onClick = onConnect, modifier = Modifier.weight(1f)) {
                    Text("Conectar")
                }
            }
        }
    }
}

/** Un relay: no se controla ni se enciende, solo muestra si responde y se puede desvincular. */
@Composable
private fun RelayCardView(relay: PcCard, onUnpair: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(relay.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                StatusLine(relay.reachability, isRelay = true)
            }
            UnpairMenu(onUnpair)
        }
    }
}

@Composable
private fun UnpairMenu(onUnpair: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menuOpen = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Opciones")
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text("Desvincular", color = MaterialTheme.colorScheme.error) },
                onClick = {
                    menuOpen = false
                    onUnpair()
                },
            )
        }
    }
}

@Composable
private fun StatusLine(reachability: Reachability?, isRelay: Boolean) {
    val (color, text) = when (reachability) {
        Reachability.LAN -> Online to if (isRelay) "Activo · red local" else "Encendida · red local"
        Reachability.TAILSCALE -> Online to if (isRelay) "Activo · por Tailscale" else "Encendida · por Tailscale"
        Reachability.OFFLINE -> TextMuted to if (isRelay) "Sin respuesta" else "Apagada o fuera de alcance"
        null -> TextMuted to "Buscando…"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(8.dp)
                .background(if (reachability == null) Color.Transparent else color, CircleShape),
        )
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EmptyState() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Todavía no hay PCs", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Instala Wakey-Wakey en la PC, conecta el celular al mismo Wi-Fi y toca Agregar equipo.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
