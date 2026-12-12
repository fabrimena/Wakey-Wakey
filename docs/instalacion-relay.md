# Relay: encender la PC desde fuera de casa

El paquete mágico de Wake-on-LAN no atraviesa internet: solo llega a la PC si sale desde su misma red.
El relay es un celular Android viejo que se queda en la casa, conectado al Wi-Fi y al cargador. Cuando
tocas **Encender** fuera de casa, la app le pide al relay (por Tailscale) que envíe el paquete mágico,
y el relay lo envía desde la red de la PC.

```
Celular (fuera de casa)                 Casa
┌──────────────────┐   Tailscale     ┌──────────────────┐  paquete mágico  ┌──────────────┐
│ App Wakey-Wakey  │ ──────────────► │ Relay (Wi-Fi)    │ ───────────────► │ PC apagada   │
│ (Tailscale)      │  TLS 1.3, 47802 │ Wakey Relay      │  UDP 9 y 7       │ (por cable)  │
└──────────────────┘                 └──────────────────┘                  └──────────────┘
```

En la casa, la app no usa el relay: envía el paquete mágico directo.

## Requisitos

- Un celular con **Android 7.1 o posterior**. No necesita chip SIM ni cuenta de Google.
- El Wi-Fi de la casa, en la **misma red que la PC**. Una red de invitados no sirve: suele estar
  aislada del resto.
- Una cuenta de [Tailscale](https://tailscale.com), la misma de la PC y del celular principal. El
  relay **no necesita la app de Tailscale**: trae su propia conexión a Tailscale (más abajo se
  explica por qué).
- La PC ya configurada para Wake-on-LAN: [instalacion-pc.md](instalacion-pc.md). Antes de seguir,
  comprueba que **Encender** funciona con el celular principal en el Wi-Fi de la casa.

## 1. Preparar el celular

1. Recomendado: restablécelo de fábrica para que solo tenga lo necesario.
2. Conéctalo al Wi-Fi de la casa.
3. Si es posible, configura en el router una IP fija (reserva DHCP) para el relay. No es obligatorio:
   el relay informa su IP cada vez que la app se conecta con él.
4. **Bloqueo de pantalla**: tras un reinicio, Android no deja arrancar la app hasta que el celular se
   desbloquea una vez. Si el relay tiene PIN o patrón, después de un corte de luz largo (cuando se
   acaba la batería) hay que desbloquearlo a mano. Sin bloqueo arranca solo.

## 2. Instalar Wakey Relay

1. En el relay, abre <https://github.com/fabrimena/Wakey-Wakey/releases/latest> y descarga
   `wakey-wakey-relay-vX.Y.Z.apk`. También puedes copiarlo desde la PC por USB.
2. Android 7 pide permitir **Orígenes desconocidos** (*Ajustes → Seguridad*) para instalarlo. Después
   de instalar puedes volver a desactivarlo.
3. Abre **Wakey Relay** y activa el interruptor. Aparece una notificación fija: es la señal de que el
   relay está escuchando.

## 3. Que nunca se duerma

En la sección **Para que funcione siempre** de la app:

- **Wi-Fi de la casa**: debe mostrar la IP del relay.
- **Déjalo conectado al cargador.**
- **Sin optimización de batería**: toca *Quitar la optimización de batería* y acepta.

Algunas marcas (Huawei, Xiaomi, Samsung, Oppo y otras) tienen además su propio ahorro de batería que
cierra apps en segundo plano. Busca en *Ajustes → Batería* o *Aplicaciones → Wakey Relay* opciones
como "Inicio automático", "Ejecutar en segundo plano" o "Sin restricciones" y actívalas.

> Un celular siempre cargando envejece la batería. Déjalo sin funda, en un lugar fresco y ventilado, y
> revísalo de vez en cuando: si la batería se hincha, desconéctalo y no lo sigas usando. Si el celular
> tiene una opción para limitar la carga (por ejemplo al 80 %), actívala.

## 4. Conectarlo a Tailscale

La tarjeta **Tailscale** de la app muestra un código QR.

1. Escanéalo con tu celular principal y abre el enlace (o toca *Abrir el enlace en este celular*).
2. Inicia sesión con tu cuenta de Tailscale y autoriza el equipo **wakey-relay**. La tarjeta del relay
   cambia a *Conectado*.
3. En la [consola de Tailscale](https://login.tailscale.com/admin/machines), abre el menú de
   **wakey-relay** y elige **Disable key expiry**. Si no, cada 180 días deja de estar disponible hasta
   que lo autorices de nuevo.
4. Si tu red de Tailscale exige aprobar equipos nuevos, apruébalo en la misma consola.

## 5. Vincular tu celular con el relay

Como con la PC, solo funciona con los dos celulares en el mismo Wi-Fi:

1. En el relay: **Vincular un celular**. Aparece un PIN de 6 dígitos válido por 2 minutos.
2. En tu celular, en Wakey-Wakey: **Agregar equipo** → elige el relay → escribe el PIN.

El relay aparece en la pantalla principal, en la sección **Relays**, con su estado. Un relay no se
puede controlar: solo enciende PCs.

## 6. Probar

1. Apaga la PC.
2. En tu celular, desconéctate del Wi-Fi (datos móviles) y enciende **Tailscale**.
3. Toca **Encender** en la PC. Debe aparecer "*(relay)* envió la señal de encendido…" y la PC debería
   encender en 10 a 30 segundos.

| Mensaje o problema | Qué revisar |
|:---|:---|
| "No se pudo llegar a *(relay)*" | El relay encendido, con el interruptor activo y la tarjeta de Tailscale en *Conectado*; Tailscale encendido en tu celular. |
| El relay envía la señal, pero la PC no enciende | Prueba **Encender** desde la casa: si tampoco funciona, el problema está en la PC (BIOS, tarjeta de red). Si en la casa funciona, el relay quizá está en otra red (de invitados) o el router bloquea la difusión entre Wi-Fi y cable. |
| "*(relay)* no reconoce este celular" | Lo desvincularon desde el relay. Vincúlalo de nuevo. |
| El relay deja de responder tras unos días | Ahorro de batería de la marca (paso 3), o la llave de Tailscale venció (paso 4.3). |

## Seguridad

- El relay solo envía paquetes mágicos. No tiene acceso a la PC ni la puede controlar.
- Solo acepta a celulares vinculados con PIN desde su misma red, con TLS 1.3 y certificados fijados,
  igual que la PC. Limita cuántas señales envía (la misma PC como máximo una vez cada 2 segundos y 30
  por minuto en total).
- Desde la red de Tailscale solo está abierto el puerto 47802 del relay. Con las
  [ACLs de Tailscale](https://tailscale.com/kb/1018/acls) puedes limitarlo a tu celular.

El detalle está en [seguridad.md](seguridad.md#relay).

### Por qué trae su propio Tailscale

Las versiones actuales de la app de Tailscale piden Android 8 o posterior. Por eso el relay
incluye el nodo de Tailscale como biblioteca ([tsnet](https://tailscale.com/kb/1244/tsnet)), dentro de
la app: no crea una VPN en el celular, solo expone el puerto 47802 del relay a tu red de Tailscale, y no
envía registros a Tailscale.
