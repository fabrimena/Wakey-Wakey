# Flujo de trabajo

## Ramas

```
main      ●────────────────────────────────●──────────►   versiones publicadas (tags vX.Y.Z)
           \                              /
develop     ●───●───────●───────●───────●───────────►   integración
                 \     / \     / \     /
feat/…            ●───●   ●───●   ●───●                   una rama por cambio
```

| Rama | Uso |
|:---|:---|
| `main` | Solo recibe merges de `develop` cuando hay una versión lista. Cada merge lleva un tag. |
| `develop` | Rama de integración. La CI debe estar en verde antes de pasar a `main`. |
| `feat/<tema>` | Funcionalidades nuevas. |
| `fix/<tema>` | Correcciones. |
| `docs/<tema>` | Solo documentación. |
| `release/<versión>` | Preparar una versión: subir las versiones de ambas apps y cerrar el changelog. |

Las ramas se integran con `--no-ff` para que el historial muestre qué commits pertenecen a cada cambio.

## Commits

Formato: `tipo: descripción en minúscula que termina en punto.`

| Tipo | Uso |
|:---|:---|
| `new` | Algo que no existía: archivos, pantallas, workflows |
| `edit` | Cambios a algo que ya existía, sin corregir un error |
| `fix` | Corrección de un error |

Ejemplo: `fix: el cursor ya no salta al cambiar de pantalla.`

## Compilar en local

### PC (Windows, .NET SDK 10)

```bash
cd pc
dotnet test --solution WakeyWakey.slnx
dotnet run --project src/WakeyWakey.Host -- console   # modo de desarrollo
```

El modo `console` necesita `ffmpeg.exe` en el `PATH` o en la variable `WAKEY_FFMPEG`, usa su propia
identidad y sus propias vinculaciones (en `%LOCALAPPDATA%\WakeyWakey\dev`) y no captura la pantalla de
inicio de sesión. Comandos: `p` vincular, `c` cancelar, `l` celulares, `u N` desvincular, `k` terminar
la sesión, `q` salir.

### Android (JDK 17, Android SDK 35)

El relay necesita antes su nodo de Tailscale, que se compila con Go y gomobile (requiere Go, la versión
de `android/tailnet/go.mod`, y el NDK de Android). Ver [android/tailnet/README.md](../android/tailnet/README.md).

```bash
cd android/tailnet
ANDROID_NDK_HOME="$ANDROID_HOME/ndk/<versión>" ./build-aar.sh   # genera relay/libs/tailnet.aar

cd ..
./gradlew lintDebug testDebugUnitTest assembleDebug
```

Sin el `.aar` solo compila la app principal: `./gradlew :app:assembleDebug`.

## Integración continua

`.github/workflows/ci.yml` corre en cada push o pull request a `main` y `develop`, con dos trabajos:

- **Android** (Ubuntu): valida el Gradle wrapper, compila el nodo de Tailscale del relay con Go y
  gomobile, y corre `lintDebug`, `testDebugUnitTest` y `assembleDebug` para la app, el relay y el
  protocolo. Sube los APKs de debug y los reportes como artefactos (14 días).
- **PC** (Windows): `dotnet build`, `dotnet test` y `dotnet publish` (win-x64, autocontenido, un solo
  archivo). Sube el programa (sin FFmpeg) como artefacto.

## Publicar una versión

Todas las apps comparten número de versión.

1. Desde `develop`, crea la rama `release/<versión>`. Ahí sube:
   - `wakey.versionCode` (+1) y `wakey.versionName` en `android/gradle.properties` (los usan la app y
     el relay).
   - `<Version>` en `pc/Directory.Build.props`.
   - Mueve lo de *Sin publicar* a una sección nueva en `CHANGELOG.md`.
2. Integra la rama en `develop` y espera la CI en verde.
3. Integra `develop` en `main` (`git merge --no-ff develop`) y sube `main`.
4. Publica el release en GitHub con un tag igual a la versión, por ejemplo `v0.2.0`, apuntando a
   `main` (*Releases → Draft a new release*).
5. `.github/workflows/release.yml` se ejecuta al publicarse el release:
   - Verifica que el tag coincida con las dos versiones.
   - **Android**: pruebas, nodo de Tailscale del relay, APKs firmados de la app y del relay, y
     verificación de que ninguno quedó firmado con la llave de debug.
   - **PC**: pruebas, publicación, descarga de FFmpeg verificada con SHA-256, `.zip` con el programa,
     FFmpeg y sus licencias.
   - Adjunta los dos APKs y el `.zip` con sus SHA-256, y reemplaza la descripción del release por la
     sección correspondiente del changelog.

Si algún paso del release falla, corrige el workflow en una rama `fix/...`, intégrala en `develop` y
en `main`, y vuelve a ejecutarlo a mano: *Actions → Release → Run workflow*, desde `main`, con el tag
del release ya publicado (por ejemplo `v0.2.0`). Siempre compila el código del tag y reemplaza los
archivos adjuntos que ya existían.

Para actualizar FFmpeg, cambia `FFMPEG_VERSION` y `FFMPEG_SHA256` en `release.yml`. El hash está en
la página del release de [GyanD/codexffmpeg](https://github.com/GyanD/codexffmpeg/releases) (campo
*sha256* de cada archivo) o se calcula con `sha256sum` tras descargarlo.

## Firma del APK

Android solo instala una actualización si está firmada con la misma llave que la versión instalada.
Por eso todas las versiones se firman con una única llave de release.

La llave está en el repositorio, pero cifrada: `signing/release.jks.enc` es el keystore PKCS12
cifrado con AES-256 y una clave derivada con PBKDF2 (200 000 iteraciones). Sin la contraseña es
inservible. La contraseña vive solo en el secreto `SIGNING_PASSWORD` del repositorio
(*Settings → Secrets and variables → Actions*) y cumple dos funciones:

1. Descifra `release.jks.enc` en el runner, en un directorio temporal que se descarta al terminar.
2. Es la contraseña del keystore y de la llave (alias `wakeywakey`).

Al pegar el secreto en GitHub hay que evitar espacios o saltos de línea al final: cambiarían la
contraseña y el descifrado fallaría.

Para compilar un release firmado en local:

```bash
openssl enc -d -aes-256-cbc -pbkdf2 -iter 200000 \
  -in signing/release.jks.enc -out /tmp/release.jks -pass env:SIGNING_PASSWORD

cd android
export SIGNING_KEYSTORE_PATH=/tmp/release.jks
export SIGNING_STORE_PASSWORD="$SIGNING_PASSWORD" SIGNING_KEY_PASSWORD="$SIGNING_PASSWORD"
export SIGNING_KEY_ALIAS=wakeywakey
./gradlew assembleRelease
```

Sin esas variables, `assembleRelease` firma con la llave de debug. Los `.jks` sin cifrar están en
`.gitignore` para que nunca se suban por accidente.

> Si se pierde la contraseña no se pueden publicar actualizaciones compatibles: habría que desinstalar
> la app (y volver a vincular las PCs) para instalar una versión firmada con una llave nueva. Guarda
> una copia de la contraseña en un lugar seguro.
