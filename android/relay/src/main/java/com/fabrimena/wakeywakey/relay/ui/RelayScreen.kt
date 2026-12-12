package com.fabrimena.wakeywakey.relay.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fabrimena.wakeywakey.relay.core.PairedPhone
import com.fabrimena.wakeywakey.relay.core.PairingStatus
import com.fabrimena.wakeywakey.relay.relay
import com.fabrimena.wakeywakey.relay.service.RelayService
import com.fabrimena.wakeywakey.relay.tailnet.TailnetNode
import com.fabrimena.wakeywakey.relay.tailnet.TailnetStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun RelayScreen() {
    val context = LocalContext.current
    val c = context.relay
    val scope = rememberCoroutineScope()
    val running by c.running.collectAsStateWithLifecycle()
    val tailnet by c.tailnet.collectAsStateWithLifecycle()
    val phones by c.phones.phones.collectAsStateWithLifecycle()
    val pairing by c.window.status.collectAsStateWithLifecycle()
    val serverError by c.serverError.collectAsStateWithLifecycle()
    var health by remember { mutableStateOf(DeviceHealth.read(context)) }
    var unpairTarget by remember { mutableStateOf<PairedPhone?>(null) }
    var confirmLogout by remember { mutableStateOf(false) }
    var showLicenses by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            c.window.refresh()
            health = DeviceHealth.read(context)
            delay(1_000)
        }
    }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        startRelay(context)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Wakey Relay", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
        Text(
            "Este celular se queda en la casa y enciende tus PCs cuando se lo pides desde fuera.",
            color = TextSecondary,
        )

        Section {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (running) "Relay encendido" else "Relay apagado", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (running) "Atiende aunque la pantalla esté apagada." else "Enciéndelo para que funcione.",
                        color = TextSecondary,
                    )
                }
                Switch(
                    checked = running,
                    onCheckedChange = { on ->
                        if (on) {
                            val needsPermission = Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) != PackageManager.PERMISSION_GRANTED
                            if (needsPermission) {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                startRelay(context)
                            }
                        } else {
                            c.enabled = false
                            RelayService.stop(context)
                        }
                    },
                )
            }
            serverError?.let { Text(it, color = Danger) }
        }

        if (running) {
            TailscaleSection(
                status = tailnet,
                onOpenLink = { url -> openUrl(context, url) },
                onRequestLink = { scope.launch(Dispatchers.IO) { runCatching { TailnetNode.login() } } },
                onLogout = { confirmLogout = true },
            )
        }

        PhonesSection(
            phones = phones,
            pairing = pairing,
            running = running,
            onPair = { c.window.open() },
            onCancel = { c.window.close("Vinculación cancelada.") },
            onUnpair = { unpairTarget = it },
        )

        HealthSection(health = health, onBattery = {
            runCatching { context.startActivity(DeviceHealth.batteryOptimizationIntent(context)) }
        })

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Versión ${appVersion(context)}", color = TextMuted, modifier = Modifier.weight(1f))
            TextButton(onClick = { showLicenses = true }) { Text("Licencias") }
        }
    }

    unpairTarget?.let { phone ->
        AlertDialog(
            onDismissRequest = { unpairTarget = null },
            title = { Text("¿Desvincular ${phone.name}?") },
            text = { Text("Ese celular ya no podrá encender tus PCs a través de este relay hasta que lo vincules otra vez.") },
            confirmButton = {
                TextButton(onClick = {
                    c.phones.remove(phone.id)
                    unpairTarget = null
                }) { Text("Desvincular", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { unpairTarget = null }) { Text("Cancelar") } },
        )
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("¿Cerrar la sesión de Tailscale?") },
            text = { Text("El relay saldrá de tu red de Tailscale y tendrás que autorizarlo otra vez para usarlo desde fuera de casa.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    scope.launch(Dispatchers.IO) { runCatching { TailnetNode.logout() } }
                }) { Text("Cerrar sesión", color = Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Cancelar") } },
        )
    }

    if (showLicenses) {
        AlertDialog(
            onDismissRequest = { showLicenses = false },
            title = { Text("Licencias") },
            text = {
                Box(Modifier.height(420.dp).verticalScroll(rememberScrollState())) {
                    Text(licenses(context), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TextSecondary)
                }
            },
            confirmButton = { TextButton(onClick = { showLicenses = false }) { Text("Cerrar") } },
        )
    }
}

@Composable
private fun TailscaleSection(
    status: TailnetStatus,
    onOpenLink: (String) -> Unit,
    onRequestLink: () -> Unit,
    onLogout: () -> Unit,
) {
    Section {
        Text("Tailscale", style = MaterialTheme.typography.titleMedium)
        when {
            status.running -> {
                Text("Conectado: tus celulares pueden usar este relay desde fuera de casa.", color = Online)
                Mono("${status.dnsName ?: TailnetNode.HOSTNAME}  ·  ${status.address ?: "sin dirección"}")
                Text(
                    "En la consola de Tailscale desactiva «Key expiry» para este equipo; si no, deja de " +
                        "funcionar cada 180 días hasta autorizarlo otra vez.",
                    color = TextSecondary,
                )
                TextButton(onClick = onLogout, modifier = Modifier.padding(top = 4.dp)) {
                    Text("Cerrar sesión de Tailscale", color = Danger)
                }
            }
            status.needsLogin && status.authUrl != null -> {
                Text(
                    "Autoriza este relay en tu cuenta de Tailscale: escanea el código con tu celular " +
                        "principal y entra con la misma cuenta.",
                    color = TextSecondary,
                )
                val bitmap = remember(status.authUrl) { qrBitmap(status.authUrl) }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "Código QR para autorizar el relay en Tailscale",
                        modifier = Modifier
                            .size(240.dp)
                            .background(androidx.compose.ui.graphics.Color.White, RoundedCornerShape(8.dp))
                            .padding(8.dp),
                    )
                }
                Mono(status.authUrl)
                OutlinedButton(onClick = { onOpenLink(status.authUrl) }) { Text("Abrir el enlace en este celular") }
            }
            status.needsLogin -> {
                Text("Falta autorizar este relay en Tailscale.", color = TextSecondary)
                Button(onClick = onRequestLink) { Text("Obtener enlace") }
            }
            status.needsApproval -> Text(
                "Tu red de Tailscale exige aprobar los equipos nuevos: apruébalo en la consola de Tailscale.",
                color = TextSecondary,
            )
            else -> Text("Conectando con Tailscale…", color = TextSecondary)
        }
        status.error?.let { Text(it, color = Danger) }
    }
}

@Composable
private fun PhonesSection(
    phones: List<PairedPhone>,
    pairing: PairingStatus,
    running: Boolean,
    onPair: () -> Unit,
    onCancel: () -> Unit,
    onUnpair: (PairedPhone) -> Unit,
) {
    Section {
        Text("Celulares vinculados", style = MaterialTheme.typography.titleMedium)
        if (phones.isEmpty()) {
            Text("Ninguno todavía.", color = TextSecondary)
        }
        phones.forEach { phone ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(phone.name, color = TextPrimary)
                    Text(
                        phone.lastSeenAt?.let { "Último pedido: ${formatDate(it)}" } ?: "Vinculado: ${formatDate(phone.pairedAt)}",
                        color = TextMuted,
                        fontSize = 13.sp,
                    )
                }
                TextButton(onClick = { onUnpair(phone) }) { Text("Desvincular", color = Danger) }
            }
        }

        if (pairing.open && pairing.pin != null) {
            Spacer(Modifier.height(8.dp))
            Text("En la app de Wakey-Wakey, conectada a este mismo Wi-Fi: Agregar equipo → elige este relay → escribe el PIN.", color = TextSecondary)
            Text(
                pairing.pin.chunked(3).joinToString(" "),
                fontSize = 44.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                color = Accent,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            val seconds = ((pairing.expiresAt ?: 0L) - System.currentTimeMillis()).coerceAtLeast(0) / 1000
            Text("Vence en ${seconds / 60}:${"%02d".format(seconds % 60)} · ${pairing.attemptsLeft} intentos", color = TextMuted)
            TextButton(onClick = onCancel) { Text("Cancelar") }
        } else {
            pairing.lastEvent?.let { Text(it, color = TextSecondary) }
            Button(onClick = onPair, enabled = running, modifier = Modifier.padding(top = 4.dp)) {
                Text("Vincular un celular")
            }
            if (!running) Text("Enciende el relay para vincular.", color = TextMuted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun HealthSection(health: DeviceHealth, onBattery: () -> Unit) {
    Section {
        Text("Para que funcione siempre", style = MaterialTheme.typography.titleMedium)
        Check(health.wifiAddresses.isNotEmpty(), if (health.wifiAddresses.isNotEmpty()) {
            "Wi-Fi de la casa (${health.wifiAddresses.joinToString()})"
        } else {
            "Conéctalo al Wi-Fi de la casa, el mismo de tus PCs"
        })
        Check(health.charging, if (health.charging) "Conectado al cargador" else "Déjalo conectado al cargador")
        Check(health.batteryOptimizationOff, "Sin optimización de batería")
        if (!health.batteryOptimizationOff) {
            OutlinedButton(onClick = onBattery) { Text("Quitar la optimización de batería") }
        }
        Text(
            "Revisa la batería de vez en cuando: si se hincha, desconéctalo. Mejor en un lugar fresco y ventilado.",
            color = TextMuted,
            fontSize = 13.sp,
        )
    }
}

@Composable
private fun Check(ok: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✓" else "!", color = if (ok) Online else Accent, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp))
        Text(text, color = if (ok) TextPrimary else TextSecondary)
    }
}

@Composable
private fun Section(content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
}

@Composable
private fun Mono(text: String) {
    Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TextSecondary)
}

private fun startRelay(context: Context) {
    context.relay.enabled = true
    RelayService.start(context)
}

private fun openUrl(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: ActivityNotFoundException) {
        // Sin navegador: queda el código QR.
    }
}

private fun formatDate(millis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(millis))

private fun appVersion(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"

/** Avisos de licencia de lo que se incluye en la app (ver relay/THIRD-PARTY-NOTICES.md). */
private fun licenses(context: Context): String = listOf("licencias.txt", "licencias-go.txt").mapNotNull { name ->
    runCatching { context.assets.open(name).bufferedReader().use { it.readText() } }.getOrNull()
}.joinToString("\n\n").ifEmpty { "No se encontraron los avisos de licencia." }
