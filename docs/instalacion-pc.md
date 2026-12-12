# Instalación en la PC

## 1. Programa

1. Descarga `wakey-wakey-pc-vX.Y.Z-win-x64.zip` desde
   [Releases](https://github.com/fabrimena/Wakey-Wakey/releases/latest) y descomprímelo completo.
2. Abre `WakeyWakey.exe` y acepta instalar. Windows pide permisos de administrador.
3. El instalador:
   - Copia el programa a `C:\Program Files\Wakey-Wakey`.
   - Registra el servicio **Wakey-Wakey** (inicio automático; se reinicia solo si falla).
   - Crea tres reglas de entrada en el firewall: `WakeyWakey-Descubrimiento` (UDP 47800) y
     `WakeyWakey-Vinculacion` (TCP 47801) solo para la red local, y `WakeyWakey-Control` (TCP 47802)
     para la red local y Tailscale.
   - Agrega el ícono de la bandeja al inicio de sesión.
   - Ofrece desactivar el inicio rápido de Windows (ver el punto 3).

Para desinstalar: `"C:\Program Files\Wakey-Wakey\WakeyWakey.exe" uninstall`. Borra el servicio, las
reglas del firewall y las vinculaciones.

## 2. BIOS: Wake-on-LAN

Los nombres cambian según la placa. En placas MSI entra con **Supr** al
encender y en modo avanzado (F7):

| Opción | Valor | Dónde (MSI) |
|:---|:---|:---|
| ErP Ready | **Disabled** | Settings → Advanced → Power Management Setup |
| Wake Up Event By | **BIOS** | Settings → Advanced → Wake Up Event Setup |
| Resume By PCI-E Device (o "PCIE/LAN") | **Enabled** | Settings → Advanced → Wake Up Event Setup |

ErP apaga por completo la alimentación de la tarjeta de red al apagar la PC; con ErP activado
Wake-on-LAN no funciona. La tarjeta de red integrada de la placa está conectada por PCI Express, así
que "Resume By PCI-E Device" es la opción que permite que la despierte; con "Disabled" la PC ignora el
paquete mágico aunque todo lo demás esté bien. Guarda con **F10**.

Para comprobarlo: con la PC apagada, las luces del puerto de red deben seguir encendidas. Si se apagan,
la tarjeta no está recibiendo energía (ErP o la opción de PCI-E).

## 3. Windows

### Tarjeta de red

En **Administrador de dispositivos → Adaptadores de red → (tu tarjeta Ethernet) → Propiedades**:

- **Opciones avanzadas**: `Wake on Magic Packet` = Habilitado, `Shutdown Wake-On-Lan` = Habilitado
  (en tarjetas Realtek). Si existe `Energy Efficient Ethernet` o `Green Ethernet`, desactívalo.
- **Administración de energía**: marca "Permitir que este dispositivo reactive el equipo" y "Permitir
  solo un paquete mágico para reactivar el equipo".

Wake-on-LAN funciona por cable. Por Wi-Fi casi ninguna PC de escritorio lo admite.

### Inicio rápido

Con el inicio rápido activado, "Apagar" deja el sistema medio hibernado y muchas tarjetas no quedan
listas para el paquete mágico. El instalador ofrece desactivarlo; también se puede hacer en **Panel de
control → Opciones de energía → Elegir el comportamiento de los botones de inicio/apagado →
desmarcar "Activar inicio rápido"**.

### IP fija (recomendado)

La app recuerda la IP y la MAC de la PC y vuelve a buscarla por difusión si cambia, pero una reserva
DHCP en el router evita demoras. Busca "reserva DHCP" o "IP estática" en la configuración del router
y asigna una IP fija a la MAC de la PC.

## 4. Fuera de casa: Tailscale

1. Crea una cuenta en <https://tailscale.com> (con verificación en dos pasos).
2. Instala Tailscale en la PC (<https://tailscale.com/download/windows>) e inicia sesión. En la
   configuración de Tailscale de la PC activa **Run unattended** para que funcione antes de iniciar
   sesión en Windows.
3. Instala Tailscale en el celular (Play Store) con la misma cuenta.
4. En la consola de Tailscale, desactiva **Key expiry** para la PC: si no, deja de ser alcanzable cada
   180 días hasta volver a iniciar sesión.
5. Vincula el celular con la PC **en la red de la casa** (o vuelve a abrir la sesión una vez en casa):
   la PC le pasa su dirección de Tailscale y la app la usa cuando está fuera.

Encender la PC desde fuera de casa necesita un equipo encendido en la red de la casa que reenvíe el
paquete mágico: un celular viejo con Wakey Relay. Ver [instalacion-relay.md](instalacion-relay.md).

## 5. Vincular el celular

1. Clic derecho en el ícono de Wakey-Wakey en la bandeja → **Vincular un celular**. Aparece un PIN de
   6 dígitos válido por 2 minutos.
2. En el celular, conectado al mismo Wi-Fi: **Agregar equipo** → elige la PC → escribe el PIN.

Para ver o quitar celulares: doble clic en el ícono → **Celulares vinculados** → **Desvincular**.

## Solución de problemas

| Problema | Qué revisar |
|:---|:---|
| El celular no encuentra la PC | Mismo Wi-Fi que la PC; el servicio Wakey-Wakey corriendo (`services.msc`); que el router no tenga "aislamiento de clientes" o "AP isolation" activado en el Wi-Fi. |
| La PC no enciende | ErP y "Resume By PCI-E Device" en la BIOS, inicio rápido, opciones de la tarjeta de red. Prueba primero con la PC suspendida y luego apagada. Algunos routers bloquean la difusión entre Wi-Fi y cable. |
| Pantalla negra en el celular | Revisa `C:\ProgramData\WakeyWakey\logs`. Si dice que falta un codificador por hardware, actualiza el controlador de video. |
| Se ve con retraso | Usa Wi-Fi de 5 GHz en el celular; baja la calidad desde el menú de la sesión. |
| Fuera de casa no conecta | Tailscale activo en ambos y la PC con "Run unattended"; la dirección de Tailscale se actualiza al conectarse una vez en casa. |
| Fuera de casa no enciende | Hace falta un relay: [instalacion-relay.md](instalacion-relay.md). |

Los registros están en `C:\ProgramData\WakeyWakey\logs` (se necesita ser administrador para abrirlos).
