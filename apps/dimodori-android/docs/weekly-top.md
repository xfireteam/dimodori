# Top 10 semanal de Emby

## Comportamiento

Dos filas sobre Bibliotecas en el Inicio móvil y Android TV:

1. Top 10 películas de la semana.
2. Top 10 series de la semana.

Tarjetas numeradas que abren las fichas existentes. No cambia el orden restante,
la identidad de la app, su versión, los motores, PiP, Clips ni las descargas.
En TV se conserva el borde blanco sólo para películas/capítulos; las series
tienen aumento de escala al enfocar, no un nuevo borde blanco.

El período es una ventana móvil de 168 horas UTC. Se cuentan todos los usuarios
presentes en Playback Reporting del servidor físico conectado, sin combinar
servidores. Una sesión cuenta cuando alcanza 120 segundos efectivos, descontando
PauseDuration. Las filas duplicadas del mismo usuario/título/inicio cuentan una
vez. Un nuevo inicio en otro momento sí puede contar de nuevo: no son
espectadores únicos ni necesariamente títulos terminados. Los capítulos se
agrupan por SeriesId real, sumando las reproducciones de la serie.

La fuente es exclusivamente el historial conservado por Playback Reporting.
No reconstruye períodos borrados ni reproducciones offline nunca reportadas.
La primera semana puede estar incompleta si no existe historial previo.
No utiliza TMDB, contadores acumulados personales, datos simulados ni nombres
de títulos como sustituto de identificadores del servidor.

## Servicio y privacidad

`POST /api/weekly-top` recibe serverId/serverAddress/userId y el token normal de la sesión
en la cabecera X-Emby-Token. El servicio debe ser de confianza: recibe temporalmente
la credencial de usuario para pedir a Emby los elementos que esa cuenta puede
ver. El token no se guarda ni se registra. No aceptar un servicio ajeno.

Antes de enviar credenciales se comprueba System/Info/Public contra la identidad
configurada. `serverAddress` identifica la instalación elegida: sólo selecciona
una entrada permitida en la configuración privada, nunca una URL a consultar
directamente. La APK convierte la ruta local en su pareja pública explícita del
selector, sin usar direcciones anunciadas por Emby ni adivinar destinos.
No se siguen redirecciones. Antes de consultar un perfil se solicita `Sessions`
con el token normal, sin filtros, identificadores de dispositivo ni cabeceras
de usuario del cliente. Se exige un único usuario en el ámbito devuelto por
Emby y que coincida con el solicitado. Las sesiones anónimas de descubrimiento
o anteriores al inicio de sesión no aportan identidad y se ignoran. Si no queda
ningún usuario autenticado, o el ámbito incluye varios usuarios, la consulta
falla sin devolver el Top.
Varias sesiones del mismo usuario sí se admiten. La comprobación se repite
en cada petición, incluso con el agregado en caché.

Esta condición es deliberadamente conservadora: cuentas con control remoto de
otros usuarios o sesiones compartidas pueden no disponer del Top cuando Emby
devuelve un ámbito multiusuario. No se escoge una sesión por conveniencia ni se
confía sólo en `Users/{id}`: la prueba real comprobó que ese perfil puede
consultarse usando un token de otra cuenta. No se modifica el permiso de
control remoto ni la sesión del usuario para evitar esa limitación.

Emby autentica también las consultas de su biblioteca; un rechazo no devuelve un ranking vacío
con éxito. La APK vuelve a cargar las fichas bajo su misma cuenta, descartando
respuestas si cambian usuario, servidor, token o autenticación.

Sólo el servidor intermedio conserva la credencial administrativa. Envía una
consulta SELECT fija a `user_usage_stats/submit_custom_query`; no recibe SQL
del cliente ni permite comandos de escritura. Los únicos datos del informe
solicitados son ItemId, ItemType y conteo agregado. La respuesta pública contiene
sólo IDs autorizados, posiciones y fechas, sin nombres de usuarios, dispositivos,
tokens o conteos individuales. Se devuelve la dirección normalizada de la
instalación seleccionada para que la APK compruebe también ese ámbito.

Instalaciones independientes pueden compartir un Id de Emby si se clonó su
configuración. No se agrupan por ese Id: se distinguen por la dirección configurada
y el Id esperado. Dos entradas de la misma dirección se rechazan, aunque cambie
el sufijo opcional `/emby`. Sin dirección, los clientes antiguos sólo pueden
consultar un Id no ambiguo; un Id compartido devuelve 409 antes de enviar tokens.
No cambia los Id de Emby, las cuentas, ni la política de continuidad LAN/WAN.

El agregado se comparte en memoria durante cinco minutos **por instalación y
generación de credencial**, mediante una clave hash; nunca sólo por Id. Tanto
la caché como los cálculos simultáneos están separados. Los permisos se
consultan de nuevo por petición. Los candidatos se filtran antes de limitar a
diez: no se publican las posiciones de títulos restringidos. Se muestran hasta
diez títulos, sin rellenar listas pequeñas. Límite de 2000 títulos históricos
distintos por ventana: si se supera, falla explícitamente en lugar de devolver
un Top incompleto. Consultas y respuestas tienen límites de tiempo y tamaño,
con concurrencia y frecuencia acotadas.

La app refresca al volver al primer plano, al cambiar cuenta/conectividad y
cada cinco minutos mientras Inicio está activo. No persiste rankings en disco.
Si falla la consulta aparece un mensaje y Reintentar, sin sustituirlo por otro
servidor ni modificar las demás filas.

## Configuración necesaria para activar datos reales

En los secretos del **servicio API**, añadir `DIMODORI_WEEKLY_TOP_SERVERS`, un
array JSON de entradas con estas claves:

- `serverId`: Id exacto de `System/Info/Public` de Emby.
- `url`: URL base de ese servidor, incluyendo `/emby` si corresponde.
- `apiKey`: credencial administrativa autorizada para Playback Reporting.

Usar en `url` la dirección pública del selector para cada instalación. La APK
normaliza las parejas LAN/WAN conocidas a esa dirección, conservando los puertos.
Para un servidor manual sin pareja conocida, configurar su misma dirección
normalizada. No agregar varias entradas local/pública para una misma instalación.
El orden del array no asigna BASIC/PREMIUM ni S1/S2: se compara la dirección.

No poner ese JSON ni la credencial en Git, Gradle, Codemagic, una variable pública
del frontend o la APK. Usar HTTPS hacia Emby siempre que esté disponible; una URL
HTTP explícita en este secreto envía credenciales por ese transporte y requiere
una red de confianza. Configurar cada servidor por separado. Reiniciar el
servicio después de actualizar los secretos y publicar sólo con autorización.

Android obtiene `/api/weekly-top` de la misma base HTTPS configurada mediante
`DIMODORI_CONFIG_URL` / `SERVER_SELECTOR_CONFIG_URL`. No se introduce una URL
de producción inventada ni una dirección de desarrollo en el código.
El servidor publicado debe incluir la nueva ruta antes de distribuir la APK.
Configurar sólo el servicio de desarrollo no actualiza el publicado.

## Verificación reproducible

Desde la raíz:

```sh
pnpm --filter @workspace/api-spec run codegen
pnpm --filter @workspace/api-server run typecheck
pnpm --filter @workspace/api-server exec esbuild src/lib/weekly-top.test.ts \
  --bundle --platform=node --format=esm --outfile=/tmp/dimodori-weekly-top-tests.mjs
node --test /tmp/dimodori-weekly-top-tests.mjs
pnpm --filter @workspace/api-server exec esbuild src/lib/weekly-top.ts \
  --bundle --platform=node --format=esm --outfile=/tmp/dimodori-weekly-top-logic.mjs
python apps/dimodori-android/scripts/check-weekly-top.py
```

Los dobles HTTP de prueba son inertes: no consultan servidores ni claves reales.
El script ejecuta el SELECT real en SQLite en memoria para comprobar fechas UTC,
límites, todos los usuarios, pausas, umbral y duplicados; comprueba además el
contrato de integración Android. No sustituye una compilación ni un ensayo
de la interfaz en dispositivo.

La compilación offline de `:phone:compileDebugKotlin` se intentó y quedó bloqueada
antes de compilar por la ausencia del complemento `com.android.application:9.2.1`
en la caché. El parser de los cinco archivos Kotlin modificados pasó; no prueba
resolución de tipos Android. No se generó APK ni se verificó la interfaz nativa.

Las pruebas incluyen aislamiento de caché y cálculos simultáneos con Id clonados,
rechazo de direcciones ajenas, ambigüedad y rotación de claves. El script también
compila y ejecuta la función Kotlin de selección con las parejas LAN/WAN reales
para comprobar que las seis instalaciones de Emby permanecen separadas.
Esto no equivale a compilar la app Android.

Tras añadir el aislamiento entre instalaciones con Id compartidos, pasaron 15
pruebas de servicio y 10 pruebas SQL/Kotlin/contratos, además del typecheck
TypeScript. El servicio de desarrollo respondió 200 al healthcheck, 409 a un
Id ambiguo sin dirección y 404 a una dirección fuera de configuración.

Tras reforzar la identidad de sesión pasaron 19 pruebas de servicio y el
typecheck. La comprobación real del API con una cuenta normal devolvió 200 para
su propio Top, 403 al intentar usar la misma sesión con otra cuenta y 401 con un
token inválido. Las 20 tarjetas devueltas se pudieron consultar individualmente
con esa cuenta y no había credenciales en la respuesta. La sesión temporal
se cerró con 204 y el API rechazó después su token revocado con 401.

La primera cuenta podía acceder a todos los candidatos del informe de ese
momento. Con autorización explícita del usuario se retiró temporalmente, sólo
a esa cuenta de prueba de BASIC S1, una biblioteca con cuatro candidatos.
El API no devolvió ninguno de esos cuatro, mantuvo posiciones consecutivas y
completó las listas con otros títulos permitidos hasta diez películas y diez
series. Se restauró la política de permisos y se comprobó que coincidía
exactamente con la original; la sesión temporal se cerró con 204. La copia
privada de recuperación se eliminó al confirmar la restauración.
No se modificaron bibliotecas, contenido ni otras cuentas. Esta prueba de
permisos corresponde a BASIC S1; no equivale a probar cuentas normales de las
otras cinco instalaciones ni la interfaz en un dispositivo.

Antes de distribuir, verificar con un Emby real y un usuario restringido: que
Emby rechace credenciales de otro usuario al consultar su biblioteca, que el
plugin conserve el esquema esperado, que no aparezcan títulos sin permisos y
que el ranking coincida con los informes. Comprobar apertura de fichas, foco y
regreso con mando SHIELD Android 11, móvil, cambio LAN/WAN, sin datos, menos de
diez títulos, errores de plugin y cambio de cuenta durante la carga.

Referencias de compatibilidad:
- https://github.com/faush01/playback_reporting/blob/develop/playback_reporting/Api/UserActivityAPI.cs
- https://github.com/faush01/playback_reporting/blob/develop/playback_reporting/Data/ActivityRepository.cs
- https://dev.emby.media/reference/RestAPI/UserService/getUsersById.html
- https://dev.emby.media/reference/RestAPI/SessionsService/getSessions.html
