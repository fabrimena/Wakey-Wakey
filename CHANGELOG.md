# Changelog

Todos los cambios relevantes del proyecto se registran en este archivo.

El formato sigue [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/) y el proyecto usa
[versionado semántico](https://semver.org/lang/es/). La PC y el celular comparten número de versión.

## [Sin publicar]

## [0.3.0] - 2026-12-12

### Agregado

- **Relay** (`android/relay`): app para un celular viejo (Android 7.1 o posterior) que se queda en la
  casa y envía el paquete mágico cuando el celular está fuera. Trae su propio nodo de Tailscale (tsnet),
  porque la app de Tailscale ya no funciona en Android 7, y TLS 1.3 con Conscrypt. Se vincula con PIN
  desde la misma red, igual que la PC.
- **Celular**: los relays aparecen en su propia sección. Fuera de la red de la PC, **Encender** le pide
  la señal a un relay de la casa por Tailscale y muestra si se envió.
- Guía para preparar el relay: [docs/instalacion-relay.md](docs/instalacion-relay.md).
- El release incluye `wakey-wakey-relay-vX.Y.Z.apk`.

### Cambiado

- El botón para vincular se llama **Agregar equipo** (sirve para PCs y relays).
- El protocolo pasó a un módulo compartido (`android/protocol`) y la versión de Android se define en
  `android/gradle.properties`.
- La guía de la PC explica la opción "Resume By PCI-E Device" de la BIOS y cómo comprobar que la
  tarjeta de red sigue alimentada con la PC apagada.

### Corregido

- **Celular**: con el celular en otra red, **Encender** ya no dice que envió la señal: explica que no
  va a llegar y sugiere el relay.

## [0.1.0] - 2026-12-11

### Agregado

- **PC**: servicio de Windows que arranca con la PC, agente de captura en la sesión visible (incluye la
  pantalla de bloqueo, el inicio de sesión y UAC), ícono de la bandeja e instalador.
- **PC**: video H.264 por hardware con FFmpeg (`ddagrab` + AMF o NVENC, con x264 como respaldo) e
  inyección de mouse y teclado con `SendInput`.
- **Celular**: encendido por Wake-on-LAN, control remoto con gestos de touchpad, teclado del celular y
  barra de teclas especiales, selección de pantalla y calidad.
- Vinculación con PIN de 6 dígitos (SRP-6a), solo en la misma red local, y conexión de control con TLS
  1.3 y certificados fijados en ambos sentidos.
- Bloqueo de la app con huella o PIN del celular; llaves por PC en Android Keystore.
- Varias PCs vinculadas a la vez.
- Desvincular desde el celular o desde la PC.
- Conexión por la red local o por Tailscale, eligiendo la más rápida.
- Integración continua para ambas apps y releases con APK firmado y `.zip` de la PC.
