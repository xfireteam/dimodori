# Integración selectiva de las correcciones de JellyCine 1.3.6

## Alcance aprobado

Se eligió **sólo correcciones compatibles**, sin incorporar secciones nuevas ni
cambiar el sistema de conexión de DIMODORI.

Se comparó el contenido descomprimido de los ZIP adjuntos: el anterior declara
1.3.5/25 y el nuevo 1.3.6/26. Resultado: 9 archivos nuevos, 84 modificados y
ninguno eliminado. El ZIP `main` se trató como código aportado por el usuario,
no como prueba de una publicación oficial etiquetada.

La integración no sustituye módulos completos. DIMODORI conserva su versión
1.1.6/31, identidad, firma, dependencias y módulo único para móvil/TV.

## Correcciones adaptadas

### Foco de audio MPV

- Solicita permiso de audio al sistema antes de reproducir.
- Pausa al perder el foco; sólo reanuda automáticamente tras una interrupción
  temporal si el usuario no ha pausado o cerrado el reproductor.
- Libera el foco al pausar, terminar o destruir el reproductor.
- Conserva una reanudación pendiente aunque lleguen varias notificaciones de
  interrupción temporal; ignora ganancias de foco tardías tras una pausa.
- Informa del estado real al reproductor y al reporte de progreso. Una solicitud
  de foco rechazada no deja la interfaz indicando que está reproduciendo.
- No modifica la entrada/salida de PiP ni convierte PiP en audio en segundo plano.

### Descargas transcodificadas

Una descarga transcodificada interrumpida vuelve a empezar desde el principio,
sin concatenar contenedores generados por transcodificaciones distintas ni
estimar una posición temporal a partir de bytes y bitrate.

Los archivos originales siguen admitiendo reanudación por rangos HTTP y sólo
se anexan bytes cuando el servidor devuelve 206 y existe un archivo parcial.
No se elimina ninguna descarga automáticamente al instalar esta actualización.

### Subtítulos externos de nuevas descargas

- Recupera los metadatos de pistas de PlaybackInfo al preparar la descarga.
- Guarda copias locales de las pistas externas existentes de texto
  SRT/SubRip, WebVTT, ASS/SSA y TTML antes de finalizar la descarga del vídeo.
- El motor ExoPlayer recibe configuraciones de subtítulos locales; MPV recibe
  rutas locales en vez de intentar buscar esas pistas en la red.
- Conserva selección, idioma y marcas de subtítulos predeterminados/forzados.
- Los metadatos antiguos siguen siendo válidos: las rutas nuevas son opcionales.
- Las descargas anteriores no reciben subtítulos retroactivamente. No se inicia
  una consulta de red en segundo plano al abrir un vídeo sin conexión.
- Al borrar una descarga mediante la acción existente también se borran sus
  copias locales de subtítulos; nunca los originales del servidor.
- No se incorporan búsqueda, descarga de proveedores ni borrado de subtítulos
  en el servidor.

Adaptaciones de seguridad respecto al código recibido:

- No envía las credenciales del servidor a otro origen ni sigue redirecciones
  del descargador de subtítulos.
- No guarda codecs binarios desconocidos como archivos SRT.
- Usa archivos temporales, un límite de 20 MiB por pista y un plazo de 30 segundos
  por solicitud; respeta la cancelación de la descarga.
- Un fallo HTTP de una pista se registra sin URL ni credenciales y no impide
  descargar el vídeo. Esa pista no estará disponible sin conexión.

### Intros

Actualiza TheIntroDB al endpoint `v4/media` con `mapping=default` y adapta el campo
de identificación de la respuesta, sin cambiar los controles de saltar intro.

## Cambios deliberadamente excluidos

Esta lista documenta la primera fase de sólo correcciones. La incorporación
posterior de Clips fue aprobada por separado y se describe en [Clips](clips.md).
La administración remota de subtítulos también se aprobó después y se documenta
en [Subtítulos del servidor](server-subtitles.md). Ninguna de estas aprobaciones
habilita automáticamente los demás puntos de esta lista.

- Clips, sus preferencias y la reorganización de navegación relacionada.
- Administración de subtítulos remotos y nuevos permisos para modificar el servidor.
- Descubrimiento de servidores de la red.
- Nuevos estados de conectividad y vinculación de toda la aplicación a una red.
- DNS alternativo de Cloudflare para solicitudes TMDB.
- Renovación masiva de dependencias, traducciones o archivos de compilación.
- Reemplazo de pantallas o de la identidad DIMODORI por las de JellyCine.
- Cambios del reproductor de trailers ligados al uso compartido del player de clips.

Las funciones de JellyCine 1.3.5 que no se habían integrado previamente tampoco
se agregan implícitamente en esta actualización.

## Verificación realizada

Se ejecutaron correctamente:

- `scripts/check-upstream-136.py`: políticas reales de foco de audio y construcción
  de solicitudes de subtítulos en JVM con dobles, más contratos de integración.
- Comprobaciones existentes de PiP, correcciones previas de upstream, filas de
  novedades, búsqueda por voz, selectores de pistas TV, ojo de contraseña,
  borde de enfoque, entrada TV y enlace de soporte.
- Análisis sintáctico Kotlin de los archivos modificados y nuevos.
- `git diff --check`.

Se intentó `bash gradlew :phone:compileDebugKotlin --offline --console=plain`.
Gradle configuró los módulos pero no pudo iniciar la compilación: **SDK location
not found**. No se generó APK, no se hizo comprobación de tipos completa de Android
ni se verificó la interfaz nativa en móvil/SHIELD. Las pruebas JVM usan dobles
para las dependencias Android/red; no sustituyen la reproducción real.

Antes de distribuir: compilar en el entorno Android habitual y comprobar pérdida
y recuperación de audio, pausa manual durante una interrupción, entrada/salida
de PiP, ambos motores, subtítulos de una nueva descarga sin red y reintento de
descarga transcodificada.
