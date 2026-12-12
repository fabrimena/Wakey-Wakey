# Componentes de terceros de Wakey Relay

El APK del relay incluye estos componentes. Cada uno conserva su propia licencia. La app muestra los
textos completos en **Licencias**, al final de la pantalla principal; vienen de dos archivos:

- `src/main/assets/licencias.txt`: bibliotecas de Java y Kotlin. Está en el repositorio.
- `src/main/assets/licencias-go.txt`: código de Go. Lo genera `android/tailnet/build-aar.sh` al
  compilar, a partir de los archivos de licencia de cada módulo, así que siempre corresponde a las
  versiones que se compilaron.

## Nodo de Tailscale (código de Go)

- Uso: conecta el relay a tu red de Tailscale desde dentro de la app, sin instalar la app de
  Tailscale. Está compilado con `gomobile` desde `android/tailnet/` (ver su README).
- Componentes principales:

| Componente | Licencia |
| --- | --- |
| tailscale.com (tsnet) | BSD de 3 cláusulas |
| wireguard-go (fork de Tailscale) | MIT |
| gVisor (pila de red en espacio de usuario) | Apache 2.0; algunos archivos MIT o BSD |
| Biblioteca estándar y runtime de Go | BSD de 3 cláusulas |
| golang.org/x/* (crypto, net, sys, mobile y otros) | BSD de 3 cláusulas |

- El resto de las dependencias, con su versión exacta y su texto de licencia, está en
  `licencias-go.txt`. Las versiones las fija `android/tailnet/go.sum`.

## Bibliotecas de Java y Kotlin

| Biblioteca | Uso | Licencia |
| --- | --- | --- |
| Conscrypt (con BoringSSL) | TLS 1.3 en Android 7 | Apache 2.0; BoringSSL: Apache 2.0, ISC y OpenSSL |
| Bouncy Castle (bcprov, bcpkix) | Vinculación SRP-6a, certificado del relay, Base64 | MIT |
| ZXing core | Código QR del enlace de Tailscale | Apache 2.0 |
| AndroidX y Jetpack Compose | Interfaz | Apache 2.0 |
| Kotlin y kotlinx.coroutines | Lenguaje y concurrencia | Apache 2.0 |
