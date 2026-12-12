#!/usr/bin/env bash
# Compila el nodo de Tailscale (tailnet.go) como biblioteca de Android con gomobile y reúne las
# licencias de todo el código de Go que queda dentro de la app.
#
# Salidas (no se versionan):
#   relay/libs/tailnet.aar
#   relay/src/main/assets/licencias-go.txt
#
# Necesita Go (la versión de go.mod), el SDK de Android y el NDK: ANDROID_HOME y ANDROID_NDK_HOME.
# TAILNET_TARGETS elige las arquitecturas (por defecto, las de los celulares y la del emulador).
set -euo pipefail
cd "$(dirname "$0")"

targets="${TAILNET_TARGETS:-android/arm,android/arm64,android/amd64}"
tags="$(tr -d '\r\n' < build-tags.txt)"

go install golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
export PATH="$(go env GOPATH)/bin:$PATH"
gomobile init

mkdir -p ../relay/libs ../relay/src/main/assets
# -javapkg: la regla de ProGuard que genera gomobile conserva todo ese paquete; uno propio evita que
# conserve también el código del relay.
gomobile bind \
  -target="$targets" \
  -androidapi 21 \
  -javapkg com.fabrimena.wakeywakey.go \
  -trimpath \
  -ldflags "-s -w" \
  -tags "$tags" \
  -o ../relay/libs/tailnet.aar \
  .
rm -f ../relay/libs/tailnet-sources.jar

# Licencias: la biblioteca estándar de Go, gomobile y cada módulo que se compila para Android.
out=../relay/src/main/assets/licencias-go.txt
{
  echo "Código de Go incluido en Wakey Relay (nodo de Tailscale)"
  echo "========================================================"
  echo
  echo "--- Go (biblioteca estándar y runtime) $(go env GOVERSION)"
  cat "$(go env GOROOT)/LICENSE"
  echo
  modules="$(GOOS=android GOARCH=arm64 CGO_ENABLED=1 go list -deps -tags "$tags" \
      -f '{{with .Module}}{{if not .Main}}{{.Path}}@{{.Version}}|{{.Dir}}{{end}}{{end}}' . | sort -u)"
  mobile="$(go list -m -f '{{.Path}}@{{.Version}}|{{.Dir}}' golang.org/x/mobile)"
  printf '%s\n%s\n' "$modules" "$mobile" | sort -u | while IFS='|' read -r module dir; do
    [ -n "$module" ] || continue
    echo "--- $module"
    found=0
    for f in "$dir"/LICENSE* "$dir"/LICENCE* "$dir"/COPYING* "$dir"/NOTICE* "$dir"/PATENTS*; do
      [ -f "$f" ] || continue
      cat "$f"
      echo
      found=1
    done
    [ "$found" = 1 ] || echo "(el módulo no trae archivo de licencia en su raíz)"
    echo
  done
} > "$out"
echo "Listo: relay/libs/tailnet.aar y relay/src/main/assets/licencias-go.txt"
