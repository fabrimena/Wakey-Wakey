# Protocolo

Versión del protocolo: **1**. Las constantes están en `pc/src/WakeyWakey.Core/Protocol/` y en
`android/protocol/src/main/java/com/fabrimena/wakeywakey/net/Protocol.kt` (compartido por la app y el
relay), y deben coincidir.

El relay habla el mismo protocolo que la PC, con los mismos puertos: para la app es un equipo más, que
solo acepta el modo `command` y el mensaje `Wake`. Ver [Relay](#relay).

## Puertos

| Puerto | Transporte | Uso | Quién puede usarlo |
|:---|:---|:---|:---|
| 47800 | UDP | Descubrimiento | Red local |
| 47801 | TCP | Vinculación | Red local, solo mientras la PC (o el relay) muestra un PIN |
| 47802 | TCP + TLS 1.3 | Control | Red local y Tailscale, solo celulares vinculados |
| 9 y 7 | UDP | Wake-on-LAN (lo recibe la tarjeta de red) | Red local |

## Descubrimiento

El celular manda `WAKEY1?` por difusión al puerto 47800. Cada PC de la misma subred responde
`WAKEY1!` seguido de un JSON:

```json
{"version":1,"id":"3f9a…","name":"ESCRITORIO","pairing":true,"pairingPort":47801,"controlPort":47802}
```

`id` son los primeros 16 caracteres de la huella SHA-256 del certificado de la PC. La PC responde como
máximo 20 veces por segundo.

El relay agrega `"kind":"relay"`. Si el campo falta (como en la PC), el equipo es una PC. El mismo
campo va en `PairPcIdentity`.

## Formato de los mensajes (TCP)

```
┌──────────┬──────────────────────┬─────────────────┐
│ tipo: u8 │ longitud: u24 (BE)   │ cuerpo          │
└──────────┴──────────────────────┴─────────────────┘
```

Los cuerpos JSON van en UTF-8 con nombres en camelCase. Los binarios son big-endian.

### Tipos

| Tipo | Nombre | Dirección | Cuerpo |
|:---|:---|:---|:---|
| 0x01 | PairHello | C → PC | `{"version":1}` |
| 0x02 | PairChallenge | PC → C | `{"salt","b"}` (base64) |
| 0x03 | PairProof | C → PC | `{"a","m1"}` (base64) |
| 0x04 | PairAccept | PC → C | `{"m2"}` (base64) |
| 0x05 | PairReject | PC → C | `{"reason","attemptsLeft"}` |
| 0x06 | PairPhoneIdentity | C → PC | cifrado: `{"phoneId","phoneName","certificate"}` |
| 0x07 | PairPcIdentity | PC → C | cifrado: `{"pcId","pcName","certificate","lan":[…],"tailscaleAddress","controlPort","kind"}` (`kind` solo en el relay) |
| 0x08 | PairDone | C → PC | cifrado: `{"ok":true}` |
| 0x10 | Hello | C → PC | `{"version","mode","phoneName","screenWidth","screenHeight","bitrateKbps","fps"}` |
| 0x11 | Welcome | PC → C | `{"version","pcName","monitors":[…],"currentMonitor","lan":[…],"tailscaleAddress"}` |
| 0x20 | MouseMove | C → PC | `dx: i16, dy: i16` (relativo, píxeles de la PC) |
| 0x21 | MouseButton | C → PC | `botón: u8 (1 izq, 2 der, 3 medio), presionado: u8` |
| 0x22 | MouseWheel | C → PC | `vertical: i16, horizontal: i16` (120 = una muesca) |
| 0x23 | Key | C → PC | `vk: u16 (código virtual de Windows), presionada: u8` |
| 0x24 | Text | C → PC | UTF-8, máximo 1024 caracteres |
| 0x30 | SelectMonitor | C → PC | `índice: u8` |
| 0x31 | SetQuality | C → PC | `{"bitrateKbps","fps"}` |
| 0x32 | RequestKeyFrame | C → PC | vacío |
| 0x33 | Ping | C → PC | `marca: u64` (cada segundo) |
| 0x40 | Wake | C → relay | `{"mac"}`: el relay envía el paquete mágico a su red y responde con `Notice` |
| 0x41 | Unpair | C → PC | vacío |
| 0x42 | Bye | ambos | `{"reason"}` |
| 0x50 | VideoConfig | PC → C | `{"codec":"h264","width","height","monitor","fps","bitrateKbps"}` |
| 0x51 | VideoFrame | PC → C | `flags: u8 (bit 0 = clave), marca: u64 µs, H.264 Annex B` |
| 0x52 | Cursor | PC → C | `x: u16, y: u16, visible: u8` |
| 0x53 | Pong | PC → C | la misma marca del Ping |
| 0x54 | Monitors | PC → C | `[{"index","name","width","height","primary"}]` |
| 0x5F | Notice | PC/relay → C | `{"code","message"}` |

Motivos de `Bye`: `client`, `unpaired`, `replaced` (otro celular tomó el control), `kicked`
(terminada desde la PC), `shutdown`.

## Vinculación

```
Celular                                          PC (muestra el PIN)
   │ PairHello                                     │
   │──────────────────────────────────────────────►│ ¿ventana abierta, quedan intentos, misma red?
   │                         PairChallenge(s, B)   │
   │◄──────────────────────────────────────────────│
   │ PairProof(A, M1)                              │
   │──────────────────────────────────────────────►│ verifica M1 (si falla, cuenta un intento)
   │                               PairAccept(M2)  │
   │◄──────────────────────────────────────────────│
   │ verifica M2: la PC también conoce el PIN      │
   │ PairPhoneIdentity  (AES-GCM, llave c2s)       │
   │──────────────────────────────────────────────►│
   │              PairPcIdentity  (AES-GCM, s2c)   │
   │◄──────────────────────────────────────────────│
   │ PairDone           (AES-GCM, c2s)             │
   │──────────────────────────────────────────────►│ guarda la huella del celular
```

- SRP-6a con el grupo de 2048 bits del RFC 5054 y SHA-256. Identidad `wakey-wakey`, contraseña = PIN.
- Llaves: `K` = llave de sesión SRP (32 bytes sin signo). `llave = HMAC-SHA256(K, etiqueta || 0x01)`
  con las etiquetas `wakey/pair/c2s` y `wakey/pair/s2c`.
- Cifrado: AES-256-GCM, nonce aleatorio de 12 bytes, datos asociados = el byte del tipo de mensaje.
  Cuerpo = `nonce || cifrado || etiqueta`.
- Los certificados viajan en DER y base64; cada lado guarda la huella SHA-256 del otro.

## Sesión de control

1. TCP al puerto 47802, luego TLS 1.3. Ambos lados presentan su certificado y cada uno verifica que la
   huella sea la que guardó al vincularse.
2. El celular manda `Hello`. Con `mode = "session"` la PC responde `Welcome`, empieza el video
   (`VideoConfig` y luego `VideoFrame`) y acepta entrada. Con `mode = "command"` solo responde
   `Welcome` y acepta `Unpair`, `Wake` y `Ping`.
3. El celular manda `Ping` cada segundo. Cada lado corta la conexión tras 6 s (celular) o 10 s (PC)
   sin recibir nada.
4. `bitrateKbps = 0` significa automático: 20 Mbps en la red local y 6 Mbps por Tailscale. `fps = 0`
   significa 60.
5. Hay una sesión de control a la vez. Una nueva reemplaza a la anterior, que recibe `Bye("replaced")`.

## Relay

- Responde al descubrimiento y a la vinculación igual que la PC (con `kind = "relay"`), y solo desde
  su misma subred. En `PairPcIdentity`, `lan` trae las redes del relay sin MAC (`"mac":""`).
- En el puerto de control acepta `mode = "command"`. A `mode = "session"` responde `Bye` y cierra.
- Por cada `Wake` válido responde un `Notice`:

  | `code` | Significado |
  |:---|:---|
  | `wake-sent` | Envió el paquete mágico (3 veces, a los puertos 9 y 7, a la difusión de cada red y a `255.255.255.255`) |
  | `wake-throttled` | No lo envió: la misma MAC ya se envió hace menos de 2 s, o se llegó al límite de 30 por minuto |

  Una MAC inválida no recibe respuesta.
- La app decide la ruta: si alguna red del celular contiene una dirección de la PC, envía el paquete
  directo; si no, se conecta a los relays que están en la red de la PC (o a todos, si ninguno coincide)
  y usa el primero que confirma.
