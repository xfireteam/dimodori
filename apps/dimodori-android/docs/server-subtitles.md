# Administración de subtítulos del servidor

## Alcance y acceso

Adaptación selectiva de la administración de JellyCine 1.3.6. La ficha de una
película o un capítulo incorpora **Gestionar subtítulos** en móvil y
**Subtítulos** junto a Reproducir/Favorito en TV. No sustituye los selectores
existentes de audio/subtítulos ni los controles del reproductor.

La ventana consulta las pistas actuales y la política vigente de la cuenta.
Permite elegir entre 35 idiomas y buscar en los proveedores que el administrador
ya tenga configurados en Emby/Jellyfin; no configura claves ni consulta proveedores
directamente desde el teléfono. No requiere otra dependencia o una clave nueva.

- Consulta de pistas disponible aunque la cuenta no tenga permisos de escritura.
- Búsqueda/incorporación: `EnableSubtitleDownloading`, `EnableSubtitleManagement`
  o administrador explícitamente habilitado.
- Borrado: `EnableSubtitleManagement` o administrador explícitamente habilitado.
- Permisos ausentes, cuenta deshabilitada, protocolo desconocido, ficha virtual,
  fuente remota y varias fuentes de vídeo se tratan de manera conservadora:
  no se ofrecen las acciones de escritura afectadas.
- Un servidor que deniegue una operación sigue siendo la autoridad. HTTP 403,
  función no soportada, proveedor fallido/límite y problemas de conexión tienen
  mensajes diferentes. Una búsqueda vacía no afirma que el proveedor funcione:
  puede significar ausencia de coincidencias o de proveedores configurados.

## Identidad y seguridad

Cada ventana captura la cuenta lógica y el token actual. Cada solicitud vuelve
a resolver la ruta verificada de esa misma cuenta, comprueba la identidad de
cuenta/token antes de enviar y descarta respuestas que lleguen después de cambiar
de cuenta o de token. Cambiar LAN/WAN no cambia la cuenta de la operación.
No se transmiten credenciales a las URLs de metadatos de los proveedores.

Las nuevas llamadas codifican los segmentos de ruta, usan lectura sin caché y
un parámetro de frescura; el cliente de gestión no tiene caché de disco, no sigue
redirecciones autenticadas y no reintenta automáticamente fallos de conexión.
Esto evita repetir una escritura cuyo resultado se perdió.

Las operaciones son excluyentes, tienen un plazo global de 90 segundos y las
búsquedas muestran un máximo de 100 resultados únicos con identificador.
Una incorporación sólo acepta un identificador de la última búsqueda válida.
Consumir ese resultado no implica éxito ni permite repetirlo con doble clic.

## Incorporación y verificación

El servidor puede responder 204 aunque el proveedor no añada un archivo.
Después de solicitar la incorporación se vuelve a leer el estado del servidor:
se comprueba una nueva pista externa en el idioma solicitado que no estuviera
en la lectura previa. Se hacen hasta cinco lecturas, separadas por un segundo.
La interfaz informa **se detectó una nueva pista**, no asegura que su contenido
coincida perfectamente con el proveedor cuando hay cambios concurrentes.

Si no se observa una nueva pista verificable, no se marca el resultado como
descargado. Se conserva el estado real, se permite actualizar las pistas y no se
repite la escritura automáticamente. Un timeout o resultado incierto bloquea
otras escrituras de esa ventana; después de revisar el estado, cerrarla y abrirla
otra vez es una decisión explícita del usuario, no un reintento en segundo plano.

La nueva lectura alimenta los metadatos de pistas de la ficha. No cambia
automáticamente el idioma de reproducción ni borra preferencias existentes.

## Borrado

Sólo se ofrece en una pista externa con índice válido y único, ruta de archivo
identificable (no URL remota) y una única fuente de vídeo no remota.
Las pistas integradas no tienen botón de eliminación. La advertencia indica
que el archivo se borra **del servidor para todos los usuarios**, no sólo del
dispositivo, y Cancelar recibe el foco inicial en TV.

Antes de enviar se vuelven a consultar los permisos y las pistas. Un índice,
archivo o inventario cambiado invalida la confirmación y exige revisar de nuevo.
Después se verifica la ausencia de la identidad del archivo, no sólo del índice
ni del HTTP 204. No hay borrados en lote ni eliminación del vídeo.

La API de borrado del servidor usa índices y no ofrece una precondición atómica
de identidad del archivo. La segunda lectura reduce la ventana de carrera, pero
no puede impedir que un administrador externo cambie índices exactamente entre
esa lectura y el DELETE; evitar cambios simultáneos durante una eliminación.

## TV y descargas locales

La activación del mando usa el mismo control de pulsación completa ya corregido:
consume bajada/subida, ignora repeticiones heredadas y cancelaciones. Abrir una
confirmación no elimina nada; hay que activar explícitamente la segunda acción.
Volver/cerrar permanece local a la ventana y restaura el foco al botón de origen.
Los controles nuevos destacan en azul, sin extender el borde blanco de tarjetas.
La fila TV admite desplazamiento horizontal si no caben las acciones.

No se modifica DownloadRepository, los descargadores ni las copias offline.
Añadir o borrar una pista del servidor no altera descargas anteriores. La
eliminación local de una descarga sigue siendo una función separada.

## Verificación y límites del entorno

- `python scripts/check-server-subtitles.py`: lógica de producción de gestión,
  método real de vinculación del repositorio extraído y compilado, modelos de
  política/proveedor reales y pulsaciones TV; DTO/red sustituidos por dobles.
  Cubre permisos ausentes/revocados, fuentes ambiguas/remotas, índice movido,
  proveedor fallido, 204 sin cambios, respuesta perdida, exclusión de operaciones,
  cambio de cuenta/token, respuesta tardía y cambio LAN/WAN.
- Contratos de integración: endpoints escapados, frescura/sin caché, cuenta
  capturada, ausencia de reintento y confirmación/foco/aislamiento offline.
- Regresiones de continuidad de red, PiP, Clips, selectores y borde TV,
  subtítulos offline y correcciones selectivas previas.
- Análisis sintáctico Kotlin y `git diff --check`.

Se intentó `:phone:compileDebugKotlin --offline`. El complemento Android
`com.android.application:9.2.1` no está disponible en la caché de este entorno.
No se generó APK ni hubo comprobación de tipos Android completa. Los dobles no
verifican la interfaz nativa, el protocolo real de proveedores ni el mando físico.
No se contactó un servidor real ni se borró contenido de una biblioteca real.

Antes de distribuir, compilar en el entorno Android habitual y recorrer en móvil
y SHIELD: permisos administrador/descarga/lectura, búsqueda real sin proveedor,
incorporación, actualización de pistas, Cancelar/Volver, pulsación larga/doble
del mando, cambio LAN/WAN y cambio de cuenta. Para probar borrado real, usar
únicamente un vídeo y subtítulos de prueba expresamente autorizados.
