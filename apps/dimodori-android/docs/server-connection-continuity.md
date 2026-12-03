# Continuidad de sesión entre red local y pública

## Funcionamiento

La cuenta mantiene su identificador original y su token cifrado. La dirección
de transporte se resuelve por separado: cambiar de ruta no cambia de cuenta,
no borra accesos guardados, no mueve tokens entre claves ni desasocia Seerr.

Las siete parejas de direcciones de los presets mantienen sus puertos exactos.
Jellyfin conserva la diferencia entre el puerto público y el local. Una prueba
automática compara el registro de transporte con el selector para evitar divergencias.

Antes de utilizar una ruta se consulta `System/Info/Public` sin token ni
credenciales, sin redirecciones y sin caché HTTP. Se comprueban identificador
físico y protocolo. Cada prueba tiene un máximo de dos segundos; la respuesta
está limitada a 64 KiB. Las rutas se conservan en preferencias privadas sin tokens.

Las rutas candidatas son las direcciones conocidas del preset, la original y las
que el servidor original anuncia. No se hace descubrimiento UDP ni se prueban
equipos por tener nombres o usuarios parecidos. No se permite que una conexión
original HTTPS pase automáticamente a HTTP.

La última ruta válida tiene prioridad. Se comprueba nuevamente al cambiar la red,
incluido Wi-Fi a otra Wi-Fi o a datos móviles aunque ambas tengan Internet. También
se revalida después de 30 segundos de uso; los resultados fallidos se conservan
10 segundos para evitar una sucesión de pruebas. Hay como máximo ocho candidatos.
Si la red cambia durante la verificación, se descarta el resultado.

Los identificadores anunciados sobre HTTP no constituyen prueba criptográfica:
se mantiene el transporte configurado por el usuario. HTTPS con certificados
válidos sigue siendo necesario contra la suplantación de red. No se desactiva
la validación TLS.

## Accesos anteriores

Las versiones antiguas no guardaban el identificador físico. Se aprende
conservadoramente al poder consultar **la dirección original**. Hasta ese momento
no se envía el token a una alternativa: si el primer arranque actualizado ocurre
fuera de la LAN y sólo se había guardado la IP privada, habrá que volver una vez
a esa red, o iniciar sesión explícitamente por la dirección pública.

Una vez verificada esa primera vez, se puede salir y regresar sin volver a iniciar
sesión mientras el acceso siga siendo válido. No se puede inventar una dirección
pública para un servidor manual que no la anuncia y no corresponde a un preset.

Un nuevo acceso autenticado por otra dirección del mismo servidor/cuenta reutiliza
la identidad guardada cuando hay una prueba previa del identificador físico, o una
pareja de preset inequívoca confirmada por ese nuevo acceso. No se fusionan ni se
borran automáticamente cuentas antiguas duplicadas.

## Datos, imágenes y reproducción

- Las API y el progreso usan la ruta verificada; las claves de sesión y las
  instantáneas offline siguen ligadas a la dirección lógica original.
- Las imágenes conservan URLs lógicas estables para su caché. Cuando hace falta
  descargarlas, la petición se adapta a la ruta verificada, preservando la ruta
  escapada y los parámetros.
- Imágenes de TMDB/CDN ajenos no reciben los encabezados de autenticación del
  servidor multimedia. Las peticiones autenticadas no siguen redirecciones.
- Ambos reproductores observan la ruta mientras tienen una reproducción activa.
  Ante cambio de ruta o error de conexión admitido, capturan posición, pistas y
  estado de pausa **después** de verificar la ruta y reconstruyen la reproducción.
  En móvil se conserva el motor MPV/ExoPlayer elegido, incluido PiP.
- Una pausa o cierre durante una consulta tiene prioridad: la respuesta pendiente
  no debe reiniciar la reproducción ni afectar a una nueva cuenta.
- Se admite una reconexión pendiente y un máximo de tres reconstrucciones por
  minuto y contenido. Una caída puede causar una pausa; no se promete continuidad
  de los mismos sockets ni una transición sin interrupciones.
- La reproducción de descargas locales no inicia este proceso. Sus subtítulos y
  progreso offline mantienen el comportamiento existente.
- Un fallo de red no cierra sesión. Un HTTP 401 de la API autenticada solicita
  volver a acceder sólo si sigue correspondiendo a la cuenta y token actuales,
  con aviso visible. Un 403 de permisos no se interpreta como token caducado.

Este trabajo no cambia el selector remoto, los presets, la firma, las versiones,
las dependencias ni el instalador unificado. Tampoco añade clips o administración
de subtítulos del servidor.

## Qué no es

- **Descubrimiento LAN:** buscar servidores cercanos; no vincula sesiones LAN/WAN.
- **LAN sin Internet:** reconocer que un servidor local puede responder sin salida
  a Internet; no descubre por sí solo su dirección pública.
- **DNS alternativo de JellyCine:** un método para resolver TMDB; no hace accesible
  una IP privada desde datos móviles.
- No se vincula todo el proceso a una interfaz de red, ni se modifica el router,
  DNS del sistema, puertos externos o configuración del servidor.

## Verificación

- `python scripts/check-server-continuity.py`: ejecuta las políticas de rutas reales
  y el coordinador real de reconexión en JVM, con dobles para repositorio/coroutines;
  además comprueba la integración y las parejas de presets.
- Pruebas existentes de PiP, novedades, voz, selectores TV, contraseña TV, entrada
  TV, borde de enfoque, soporte y correcciones previas de JellyCine.
- Análisis sintáctico Kotlin y revisión de espacios con `git diff --check`.
- Consulta HTTP pública sin credenciales a un preset Emby y al preset Jellyfin:
  ambos respondieron 200 con identificador. Emby no incluyó ProductName; la
  clasificación también usa X-Application y el formato de versión existente.
  Esto no comprueba que LAN y WAN lleguen al mismo equipo desde un dispositivo local.

Se intentó `bash gradlew :phone:compileDebugKotlin --offline --console=plain`.
La configuración se detuvo con **SDK location not found** antes de la compilación
Android. No se generó APK ni se probó la UI nativa o reproducción real.

Antes de distribuir se debe compilar en el entorno Android habitual y ejecutar
la matriz siguiente en servidores/cuentas autorizados:

1. Acceso nuevo y acceso antiguo, migración en LAN, salida a datos y regreso.
2. Otra Wi-Fi con una IP privada igual pero identificador de servidor diferente.
3. Pública caída, LAN caída, pérdida completa de red y token realmente revocado.
4. Cambio de cuenta, pausa, cierre y PiP mientras hay una consulta pendiente.
5. MPV/ExoPlayer móvil y ExoPlayer TV, posición, audio, subtítulos y reporte final.
6. Conexiones manuales con/sin WAN anunciada e instantáneas/descargas sin conexión.
