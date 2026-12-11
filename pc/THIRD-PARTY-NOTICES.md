# Componentes de terceros

El programa de la PC se distribuye junto con estos componentes. Cada uno conserva su propia licencia.

## FFmpeg

- Uso: captura de la pantalla (`ddagrab`) y codificación H.264 (`h264_amf`, `h264_nvenc` o `libx264`).
- Se incluye como programa aparte (`ffmpeg\ffmpeg.exe`), sin modificaciones. Wakey-Wakey lo ejecuta
  como un proceso independiente.
- Compilación: "essentials" de Gyan Doshi, <https://github.com/GyanD/codexffmpeg> (versión indicada en
  `.github/workflows/release.yml`, verificada con SHA-256).
- Licencia: GNU GPL versión 3 (incluye libx264). El texto está en `ffmpeg\LICENSE`.
- Código fuente: <https://ffmpeg.org/download.html> y las fuentes de cada biblioteca enlazadas desde
  <https://www.gyan.dev/ffmpeg/builds/>.

## Paquetes de .NET incluidos en el ejecutable

| Paquete | Licencia |
| --- | --- |
| BouncyCastle.Cryptography | MIT |
| Vortice.DXGI / Vortice.DirectX | MIT |
| System.ServiceProcess.ServiceController | MIT |
| Entorno de ejecución de .NET y Windows Forms | MIT |
