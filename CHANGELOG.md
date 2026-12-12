# Changelog

Todos los cambios relevantes del proyecto se registran en este archivo.

El formato sigue [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/) y el proyecto usa
[versionado semántico](https://semver.org/lang/es/). La PC y el celular comparten número de versión.

## [Sin publicar]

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
