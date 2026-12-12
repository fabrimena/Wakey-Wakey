# Seguridad

Wakey-Wakey da control total de una PC, incluso antes de iniciar sesión. Esta página describe qué
protege cada capa y qué queda fuera de su alcance.

## Qué se protege y de quién

| Amenaza | Defensa |
|:---|:---|
| Alguien toma el celular desbloqueado | La app pide la huella (o el PIN del celular) al abrirse y tras 30 s en segundo plano. La llave de cada PC exige autenticación reciente (5 min) para firmar. |
| Alguien agrega una huella nueva al celular | La llave centinela se invalida con cualquier cambio de huellas; la app lo detecta y borra todas las vinculaciones. |
| Alguien en la misma red quiere vincularse | Necesita el PIN que solo se ve en la pantalla de la PC. 5 intentos, 2 minutos, un intento a la vez. |
| Alguien escucha la red durante la vinculación | SRP-6a: el PIN no viaja ni se puede probar sin conexión a partir de lo capturado. |
| Alguien se hace pasar por la PC (otra máquina en la misma IP) | El celular compara la huella del certificado de la PC con la que guardó al vincularse. Si no coincide, no envía nada. |
| Alguien desde internet | Los puertos solo aceptan la red local (y el de control también Tailscale). El router no abre ningún puerto. |
| Un celular desvinculado | Su certificado ya no está en la lista de la PC: el handshake TLS falla. |
| Un programa sin privilegios en la PC | La identidad y la lista de celulares están en `%ProgramData%\WakeyWakey` con permisos solo para SYSTEM y administradores. Las tuberías internas tienen listas de acceso propias. |
| Robo del archivo de identidad | La llave privada de la PC está cifrada con DPAPI ligada a la máquina. |

## Vinculación

- El PIN tiene 6 dígitos generados con `RandomNumberGenerator` y solo existe en la memoria del servicio
  y en la ventana de la bandeja. Nunca se escribe en el registro.
- El puerto 47801 solo escucha mientras la ventana de vinculación está abierta. La ventana se abre
  únicamente desde la PC (bandeja o consola), nunca desde la red.
- La PC rechaza conexiones de vinculación que no vengan de su misma subred: no se puede vincular por
  Tailscale ni desde internet, aunque se conozca el PIN.
- Cualquier prueba SRP inválida cuenta como intento fallido. Al quinto, el PIN deja de valer.
- Las identidades (certificados, nombres, direcciones, MAC) viajan cifradas con AES-256-GCM y llaves
  derivadas de la sesión SRP, que solo conocen ambos extremos si el PIN era correcto.

## Conexión de control

- TLS 1.3 únicamente, con autenticación mutua. No hay autoridades certificadoras: cada lado fija la
  huella SHA-256 exacta del otro.
- La PC no inicia TLS con direcciones que no sean de la red local ni de Tailscale (`100.64.0.0/10`).
  El firewall de Windows aplica la misma restricción antes de que el programa vea la conexión.
- El certificado del celular es de una llave EC P-256 creada dentro del Android Keystore (StrongBox si
  el celular lo tiene). La llave no se puede extraer y es distinta para cada PC.

## Datos guardados

| Dónde | Qué | Protección |
|:---|:---|:---|
| PC: `%ProgramData%\WakeyWakey\identidad.bin` | Certificado y llave privada de la PC | DPAPI (máquina) + permisos SYSTEM/Administradores |
| PC: `%ProgramData%\WakeyWakey\celulares.json` | Nombre, id y huella del certificado de cada celular | Permisos SYSTEM/Administradores. No contiene secretos. |
| PC: `%ProgramData%\WakeyWakey\logs` | Eventos y errores, 7 días | Sin PINs, llaves ni direcciones completas |
| Celular: base de datos de la app | Nombre, direcciones, MAC y huella del certificado de cada PC | Almacenamiento privado de la app; excluido de respaldos |
| Celular: Android Keystore | Llave privada para cada PC | Hardware; exige huella o PIN reciente |

La app no permite capturas de pantalla (`FLAG_SECURE`) y no participa en el respaldo de Android.

## Desvincular

- **Desde el celular**: la app avisa a la PC (si responde), que borra el certificado del celular, y en
  el celular se destruye la llave y se borra la PC. Si la PC no responde, el celular igual destruye la
  llave: ese celular ya no puede conectarse aunque la PC todavía lo muestre en su lista.
- **Desde la PC**: se borra el certificado de la lista y se cortan sus conexiones. Si el celular
  estaba conectado, recibe `Bye("unpaired")` y borra la PC y su llave. Si no, la próxima vez la PC
  rechaza el handshake y la app indica que hay que volver a vincularla (la PC se quita a mano, para no
  destruir una llave por un error de red).

## Fuera de casa: Tailscale

Tailscale crea una red privada (WireGuard) entre los dispositivos de la misma cuenta. Así la PC es
alcanzable desde cualquier red sin abrir puertos en el router y con una segunda capa de cifrado y
autenticación. Recomendaciones:

- Usa una cuenta con verificación en dos pasos.
- Con [ACLs de Tailscale](https://tailscale.com/kb/1018/acls) puedes limitar el puerto 47802 de la PC
  al celular.

Wake-on-LAN no atraviesa internet: con la PC apagada y el celular fuera de casa, el paquete mágico lo
envía un relay que se queda en la casa (ver la sección siguiente).

## Relay

El relay es un celular viejo que se queda en la casa y envía el paquete mágico cuando se lo pide un
celular vinculado. Usa las mismas defensas que la PC:

| Amenaza | Defensa |
|:---|:---|
| Alguien en la misma red quiere usar el relay | Necesita el PIN que solo se ve en la pantalla del relay (SRP-6a, 6 dígitos, 2 minutos, 5 intentos) y vincularse desde la misma subred. |
| Alguien desde Tailscale o internet | En la tailnet solo está abierto el puerto 47802, con TLS 1.3 y autenticación mutua: solo entran los certificados de celulares vinculados. El router no abre ningún puerto. |
| Alguien se hace pasar por el relay | La app fija la huella del certificado del relay al vincularse, igual que con la PC. |
| Un celular vinculado lo usa para molestar | Solo puede enviar paquetes mágicos, con límite: la misma MAC una vez cada 2 s y 30 por minuto en total. |
| Alguien toma el relay | Ve qué celulares están vinculados y puede encender las PCs de la casa, nada más: el relay no guarda llaves de las PCs ni puede controlarlas. Su identidad está cifrada con una llave del Android Keystore. |

Detalles:

- El nodo de Tailscale vive dentro de la app (tsnet) y reenvía el puerto 47802 a `127.0.0.1`. Por eso
  el servidor de control del relay acepta conexiones locales además de la red local. Cualquier app del
  mismo celular podría abrir esa conexión, pero sin un certificado vinculado el handshake TLS falla.
- El nodo se compila sin el envío de registros a Tailscale (`ts_omit_logtail`) y sin SSH, Taildrop ni
  nodo de salida.
- La sesión de Tailscale del relay (su llave de nodo) está en el almacenamiento privado de la app, que
  no participa en el respaldo de Android. Si se pierde el relay, bórralo en la consola de Tailscale y
  desvincúlalo en la app.
- Para limitar aún más, usa [ACLs de Tailscale](https://tailscale.com/kb/1018/acls) para que solo tu
  celular llegue al puerto 47802 de `wakey-relay`.

## Límites conocidos

- Quien tenga una sesión de control ve y maneja la PC como si estuviera frente a ella. En la pantalla de
  UAC puede aceptar avisos si el usuario es administrador sin contraseña. Para cambios sensibles, usa
  una cuenta estándar o exige contraseña en UAC.
- El video viaja cifrado por TLS, pero el tamaño y el ritmo de los paquetes revelan actividad.
- El paquete mágico de Wake-on-LAN no tiene autenticación (es un estándar): cualquier equipo de la
  red local puede encender la PC. Encenderla no da acceso a nada.
