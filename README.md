# Wakey-Wakey

[![CI](https://github.com/fabrimena/Wakey-Wakey/actions/workflows/ci.yml/badge.svg?branch=develop)](https://github.com/fabrimena/Wakey-Wakey/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/fabrimena/Wakey-Wakey)](https://github.com/fabrimena/Wakey-Wakey/releases/latest)

Encender una PC con Windows desde el celular (Wake-on-LAN) y controlarla de forma remota: la pantalla
táctil funciona como el touchpad de una laptop y el teclado del celular escribe en la PC. Todo es
inalámbrico y está pensado para tener la menor latencia posible.

El repositorio tiene dos aplicaciones:

| Carpeta | Aplicación |
|:---|:---|
| [`pc/`](pc/) | Programa de Windows: servicio, agente de captura, ícono de la bandeja e instalador |
| [`android/`](android/) | App de Android (Kotlin y Jetpack Compose) |

## Funcionalidades

- **Encendido por red**: envía el paquete mágico de Wake-on-LAN a la PC apagada. Funciona con el
  celular en el mismo Wi-Fi que la PC.
- **Control remoto**
  - Video H.264 por hardware (AMD AMF o NVIDIA NVENC). Si la red no da abasto se descartan
    fotogramas en lugar de acumular retraso.
  - Touchpad: tocar = clic, dos dedos = clic derecho, tocar dos veces y arrastrar = arrastrar,
    deslizar con dos dedos = rueda, pellizcar = zoom en el celular.
  - Teclado del celular, más una barra con Esc, Tab, flechas, Supr, Inicio, Fin y los modificadores
    Ctrl, Alt, Shift y Win.
  - Varias pantallas: se elige cuál transmitir.
  - Funciona también en la pantalla de bloqueo, el inicio de sesión y los avisos de UAC.
- **Varias PCs**: "Agregar PC" vincula otra, cada una con su propia llave.
- **Fuera de casa** con [Tailscale](https://tailscale.com/) (red privada cifrada, sin abrir puertos
  en el router).

## Seguridad

- La app se abre con la huella (o el PIN del celular como alternativa) y se bloquea a los 30 segundos
  en segundo plano.
- Para vincular, la PC muestra un PIN aleatorio de 6 dígitos. Vale 2 minutos y 5 intentos, y solo se
  acepta si el celular está en la misma red local.
- El PIN nunca viaja por la red: se usa SRP-6a (prueba de conocimiento de contraseña).
- Después de vincular, cada conexión usa TLS 1.3 con certificados fijados en ambos sentidos. La llave
  del celular vive en el chip seguro (Android Keystore / StrongBox) y exige la huella para usarse.
- La vinculación dura hasta que se elige "Desvincular" en el celular o en la PC.

El detalle está en [docs/seguridad.md](docs/seguridad.md).

## Instalación

### PC (Windows 10/11, 64 bits)

1. Descarga `wakey-wakey-pc-vX.Y.Z-win-x64.zip` desde
   [Releases](https://github.com/fabrimena/Wakey-Wakey/releases/latest) y descomprímelo.
2. Abre `WakeyWakey.exe` y acepta instalar (pide permisos de administrador).
3. Activa Wake-on-LAN en la BIOS y en Windows: [docs/instalacion-pc.md](docs/instalacion-pc.md).

### Celular (Android 11 o posterior)

1. Desde el celular, descarga `wakey-wakey-vX.Y.Z.apk` desde
   [Releases](https://github.com/fabrimena/Wakey-Wakey/releases/latest) e instálalo.
2. En la PC: clic derecho en el ícono de la bandeja → **Vincular un celular**.
3. En el celular, con el mismo Wi-Fi: **Agregar PC** → elige la PC → escribe el PIN.

## Tecnologías

| Área | PC | Android |
|:---|:---|:---|
| Lenguaje | C# / .NET 10 | Kotlin 2.0 |
| Interfaz | Windows Forms (bandeja) | Jetpack Compose con Material 3 |
| Video | FFmpeg: `ddagrab` + `h264_amf` / `h264_nvenc` | MediaCodec en modo de baja latencia |
| Entrada | `SendInput` | Gestos propios y un `InputConnection` |
| Criptografía | SChannel (TLS 1.3), DPAPI, BouncyCastle (SRP) | JSSE (TLS 1.3), Android Keystore, BouncyCastle (SRP) |
| CI/CD | GitHub Actions: pruebas en cada push; APK firmado y `.zip` de la PC en cada release | |

## Documentación

[docs/README.md](docs/README.md): arquitectura, protocolo, seguridad, instalación en la PC y flujo de
trabajo.

## Licencia

[MIT](LICENSE). El `.zip` de la PC incluye FFmpeg (GPLv3) como programa aparte; ver
[pc/THIRD-PARTY-NOTICES.md](pc/THIRD-PARTY-NOTICES.md).
