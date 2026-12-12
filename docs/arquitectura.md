# Arquitectura

## Visión general

```
 Celular (Android)                                  PC (Windows)
┌────────────────────┐   UDP 47800 descubrimiento   ┌──────────────────────────────────────────┐
│ App Wakey-Wakey    │ ───────────────────────────► │ Servicio "WakeyWakey" (LocalSystem,       │
│                    │   TCP 47801 vinculación      │ sesión 0)                                │
│  Compose (UI)      │ ───────────────────────────► │  · DiscoveryResponder                    │
│  ViewModels        │   TCP 47802 control (TLS 1.3)│  · PairingListener (solo con PIN activo) │
│  PcConnector       │ ◄─────────────────────────►  │  · ControlServer                         │
│  MediaCodec        │                              │  · Tubería de la bandeja                 │
│  Android Keystore  │   UDP 9 / 7 Wake-on-LAN      │          │ tubería (solo SYSTEM)         │
│                    │ ───────────────────────────► │          ▼                               │
└────────────────────┘     (tarjeta de red)         │ Agente (SYSTEM, sesión visible)          │
                                                    │  · FFmpeg: ddagrab → h264_amf → FLV      │
                                                    │  · SendInput y posición del cursor       │
                                                    │                                          │
                                                    │ Bandeja (usuario): PIN, celulares        │
                                                    └──────────────────────────────────────────┘
```

## PC

Un solo ejecutable, `WakeyWakey.exe`, con varios modos (`pc/src/WakeyWakey.Host/Program.cs`):

| Modo | Quién lo inicia | Para qué |
|:---|:---|:---|
| `service` | Windows, al arrancar | Red, vinculación, celulares vinculados, identidad de la PC |
| `agent` | El servicio, en la sesión de consola | Captura de pantalla e inyección de entrada |
| `tray` | El inicio de sesión del usuario | Mostrar el PIN, desvincular, avisar de sesiones |
| `install` / `uninstall` | El usuario (con UAC) | Copiar a Archivos de programa, servicio, firewall |
| `console` | Desarrollo | Todo en un proceso con el usuario actual |

### Por qué servicio + agente

Un servicio arranca antes de iniciar sesión, pero vive en la sesión 0, que no tiene pantalla. Por eso
el servicio lanza el agente con su propio token de SYSTEM dentro de la sesión que se ve en el
monitor (`AgentLauncher`). Como SYSTEM, el agente puede cambiar al escritorio `Winlogon`, así que
captura y controla también la pantalla de bloqueo, el inicio de sesión y los avisos de UAC. El agente
vigila qué escritorio recibe la entrada y reinicia FFmpeg en el escritorio correcto cuando cambia.

Si el usuario cambia de sesión, el agente termina y el servicio lo vuelve a lanzar en la nueva sesión
de consola, retomando el video con los mismos parámetros.

### Proyectos

| Proyecto | Contenido |
|:---|:---|
| `WakeyWakey.Core` | Protocolo, vinculación (SRP, AES-GCM), registro de celulares, Wake-on-LAN, política de direcciones, lector FLV. Sin dependencias de Windows. |
| `WakeyWakey.Host` | Servicio, agente, captura, entrada, servidores, bandeja e instalador. |
| `WakeyWakey.Core.Tests` | Pruebas de `Core` (xUnit). |

## Android

MVVM con dependencias manuales (`AppContainer`), igual que shopping-list.

| Paquete | Contenido |
|:---|:---|
| `net` | Protocolo, cliente de vinculación (SRP), conexión de control, descubrimiento y Wake-on-LAN |
| `security` | Llaves en Android Keystore, TLS con certificados fijados, bloqueo con huella |
| `video` | Decodificador MediaCodec ligado a la `Surface` |
| `domain` | Gestos del touchpad y mapeo de teclas (lógica pura, con pruebas) |
| `data` | Room: PCs vinculadas (nombre, direcciones, MAC, huella del certificado) |
| `ui` | Pantallas en Compose: bloqueo, inicio, agregar equipo, sesión |

El protocolo (mensajes, SRP, cliente de vinculación) está en el módulo `android/protocol`, que
comparten la app y el relay. `domain/WakePlanner` decide si el paquete mágico sale directo o por un
relay, y `net/RelayWaker` se lo pide al relay.

## Camino del video

1. **Captura**: `ddagrab` (Desktop Duplication) entrega cada fotograma como textura en la GPU.
2. **Codificación**: con AMD, `vpp_amf` convierte la textura a NV12 en la GPU (`h264_amf` no acepta
   directamente las texturas de `ddagrab`) y `h264_amf` la codifica; con NVIDIA, `h264_nvenc` toma la
   textura directamente. En ningún caso la imagen pasa por la memoria del sistema. Sin GPU compatible
   se usa `libx264` con `zerolatency`.
   - Las pantallas giradas en Windows (por ejemplo, un monitor vertical) llegan sin girar desde
     Desktop Duplication: se copian a memoria y se giran con `transpose` antes de codificar.
3. **Salida**: FFmpeg escribe FLV por su salida estándar. Cada etiqueta FLV trae su longitud, así que
   cada fotograma se reenvía apenas llega, sin esperar al siguiente para saber dónde termina.
4. **Red**: el servicio lo manda por TLS en un solo registro. Si se acumulan más de 3 fotogramas
   (unos 50 ms), se descartan y se pide un fotograma clave.
5. **Decodificación**: MediaCodec con `KEY_LOW_LATENCY` (y las claves equivalentes de Qualcomm). Solo
   se muestra el fotograma más reciente.

### Decisiones para bajar la latencia

| Decisión | Efecto |
|:---|:---|
| Sin fotogramas B, GOP de 3 s, búfer del codificador de 2 fotogramas | El codificador no retiene fotogramas |
| Fotograma clave = reiniciar FFmpeg (máx. 1 por segundo) | Recuperación inmediata tras pérdidas sin forzar claves periódicas grandes |
| `TCP_NODELAY` y búfer de envío de 256 KB | Sin espera de Nagle; el sistema no acumula segundos de video |
| Movimiento del mouse en coordenadas absolutas | Sin la aceleración del puntero de Windows: el touchpad se siente igual siempre |
| Movimientos acumulados en el celular | Si la red se atrasa, varios movimientos viajan como uno solo |
| Cursor como mensaje aparte (5 bytes) | Se puede mostrar antes de que llegue el siguiente fotograma |
| Primero red local, luego Tailscale (150 ms después) | En casa nunca se pasa por Tailscale |

## Relay

```
Wakey Relay (Android 7.1+)
┌─────────────────────────────────────────────────────────┐
│ RelayService (servicio en primer plano, wake lock y     │
│ bloqueo de Wi-Fi)                                       │
│  · DiscoveryResponder   UDP 47800 (red local)           │
│  · PairingServer        TCP 47801 (red local, con PIN)  │
│  · ControlServer        TCP 47802 (TLS 1.3, Conscrypt)  │
│  · WakeSender           paquete mágico a la red local   │
│                                                         │
│ Nodo de Tailscale (tsnet, Go)                           │
│  · tailnet:47802 ──► 127.0.0.1:47802 (ControlServer)    │
└─────────────────────────────────────────────────────────┘
```

- Es una app aparte (`android/relay`) para celulares viejos: `minSdk` 25. Android 7 no trae TLS 1.3, así
  que el relay incluye Conscrypt (BoringSSL).
- La app de Tailscale ya no funciona en Android 7, así que el relay trae su propio nodo de Tailscale
  ([tsnet](https://tailscale.com/kb/1244/tsnet)) compilado con gomobile desde `android/tailnet`. Vive
  dentro del proceso, sin VPN del sistema, y en la tailnet solo abre el puerto 47802, que reenvía al
  `ControlServer` por `127.0.0.1`.
- Su identidad (certificado EC P-256 propio) está cifrada con una llave AES-GCM del Android Keystore.
- Un `BootReceiver` lo vuelve a encender después de reiniciar el celular, si estaba encendido.

## Conexión desde el celular

`PcConnector` prueba todas las direcciones conocidas de la PC a la vez: primero las de la red local
y, 150 ms después, la de Tailscale. Usa la primera que responde. Si ninguna responde y el celular está
en un Wi-Fi, vuelve a buscar la PC por difusión (puede haber cambiado de IP) y actualiza sus datos.
