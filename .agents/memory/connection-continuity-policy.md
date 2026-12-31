---
name: Continuidad de sesión de DIMODORI
description: Identidad de cuenta independiente de LAN/WAN y límite conservador para accesos antiguos.
---

Conservar una sola cuenta al alternar entre las direcciones local y pública del
mismo servidor. Cambiar de transporte no debe equivaler a cerrar sesión.

**Why:** El usuario describió que al salir de casa tenía que cerrar sesión y elegir
otra vez el servidor para usar su IP pública, y pidió la continuidad que observa en Emby.

**How to apply:** Mantener estables las asociaciones de credenciales y preferencias.
Comprobar identidad física y protocolo antes de reutilizar el acceso en una ruta
alternativa; un nombre de servidor o usuario coincidente no basta.

No adivinar una identidad física para las sesiones antiguas que no la guardaron.
Su primera verificación requiere que responda la dirección original, o un nuevo
acceso explícito del usuario. Este límite es deliberado.

**Why:** Una IP privada puede pertenecer a otro equipo al cambiar de Wi-Fi; resolver
automáticamente esa ambigüedad podría enviar un acceso válido a otro servidor.

**How to apply:** Conservar la sesión durante fallos temporales y explicar el límite
de migración, en lugar de borrar tokens o relajar las comprobaciones para ocultarlo.

Los servidores Emby de DIMODORI anuncian el mismo identificador interno: la
identidad de un acceso necesita además el par autorizado de dominio/puerto.

**Why:** unir cuentas sólo por identificador y usuario podía guardar el acceso de
un servidor bajo otro (parecen clonados).

**How to apply:** nunca emparejar cuentas, rutas ni credenciales sólo por ServerId.
En diciembre de 2026 los puertos públicos sólo respondían por HTTP,
así que HTTPS es preferencia con respaldo HTTP heredado, no un requisito.

La ruta por red local de los servidores DIMODORI se retiró: se conecta sólo por
dominio (HTTPS y, durante la transición, HTTP).
**Why:** el usuario muda los servidores y puso delante un VPS con HTTPS; no quiso
ni el permiso de ubicación ni el botón para confirmar la red. **How to apply:** no
reintroducir rutas LAN; las sesiones antiguas guardadas con IP local pasan al
dominio. Un error de certificado nunca degrada a HTTP, así que el certificado
debe cubrir todos los dominios que usa la app.

El dominio con el que el usuario inicia sesión se usa primero, sin cambiar la
identidad de la cuenta. Un fallo de reproducción sólo en `em.dimodori.com`
(dic. 2026) no quedó explicado: ambos dominios se comportan igual sin sesión.
La cuenta de prueba guardada en secretos dejó de permitir el acceso (401).
MPV verifica certificados exportando las autoridades de Android; no desactivarlo.
