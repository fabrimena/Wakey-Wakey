# tailnet

Nodo de Tailscale para el relay, escrito en Go con [tsnet](https://pkg.go.dev/tailscale.com/tsnet) y
compilado como biblioteca de Android con [gomobile](https://pkg.go.dev/golang.org/x/mobile/cmd/gomobile).

La app de Tailscale ya no se instala en Android 7, que es lo que suele tener un celular viejo. Con este
módulo el relay entra a la tailnet por su cuenta: el nodo vive dentro del proceso de la app, sin VPN
del sistema, y abre en la tailnet **solo** el puerto de control (47802), que reenvía a `127.0.0.1`.

## Compilar

Necesita Go (la versión de `go.mod`), el SDK de Android y el NDK:

```bash
export ANDROID_HOME=…            # SDK de Android
export ANDROID_NDK_HOME=…        # NDK, por ejemplo $ANDROID_HOME/ndk/29.0.14206865
./build-aar.sh
```

Genera, sin versionarlos:

- `../relay/libs/tailnet.aar`: la biblioteca (armeabi-v7a, arm64-v8a y x86_64 para el emulador).
  `TAILNET_TARGETS=android/arm,android/arm64` compila solo las de los celulares.
- `../relay/src/main/assets/licencias-go.txt`: las licencias de todo el código de Go incluido.

## Etiquetas de compilación

`build-tags.txt` quita funciones de Tailscale que el relay no usa (SSH, Taildrop, nodo de salida,
servidor web, etc.). Entre ellas `ts_omit_logtail`: el nodo **no envía registros** a los servidores de
Tailscale.

## API (desde Kotlin)

`com.fabrimena.wakeywakey.go.tailnet.Tailnet`:

| Función | Qué hace |
|:---|:---|
| `start(dir, hostname, port, forwardPort)` | Levanta el nodo y abre `port` en la tailnet, reenviado a `127.0.0.1:forwardPort` |
| `status()` | JSON con `state` (`NeedsLogin`, `Running`…), `authUrl`, `ips`, `dnsName`, `error` |
| `login()` | Pide un enlace nuevo para autorizar el nodo |
| `logout()` | Cierra la sesión del nodo y borra su llave |
| `stop()` | Cierra el nodo (conserva la sesión) |

Se usa desde `relay/src/main/java/com/fabrimena/wakeywakey/relay/tailnet/TailnetNode.kt`.
