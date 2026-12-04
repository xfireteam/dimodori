# Clips de descubrimiento

## Alcance

Adaptación selectiva del feed aportado en el ZIP de JellyCine 1.3.6. Se toma su
concepto de tendencias TMDB, búsqueda de vídeos cortos públicos en YouTube y
preferencias. No se reemplaza Descubrir ni la navegación propia de DIMODORI.
No son cortes de vídeos privados, contenido descargable ni prueba de que el
título esté disponible en una biblioteca del servidor.

## Acceso y controles

- **Descubrir → Clips**, disponible también si fallan las recomendaciones del
  servidor. Las filas de novedades del inicio y la búsqueda por voz no se cambian.
- Móvil: deslizar verticalmente o usar Anterior/Siguiente; tocar el vídeo o el
  botón de reproducción para pausar. El control de sonido es independiente del
  reproductor principal.
- TV: flechas arriba/abajo sobre el vídeo cambian de clip; OK/Enter o Play/Pause
  pausan; izquierda lleva al control Volver y derecha a Reproducir/Pausar.
  También hay botones visibles y un botón para devolver el foco al vídeo.
  Repeticiones, pulsaciones canceladas y liberaciones heredadas no activan acciones.
- Volver regresa a Descubrir, no al inicio. En TV se restaura el foco en el acceso
  a Clips. El foco de Clips usa azul; no extiende el borde blanco reservado a
  tarjetas de películas y capítulos.
- Ajustes abre preferencias de películas/series/ambas, tendencias de hoy/semana,
  calidad automática/480p/720p/1080p, sonido y ocho exclusiones de género.
  Los controles y mensajes nuevos están en español, también como fallback.

Las preferencias son del dispositivo, no de una biblioteca. Se guardan en un
archivo separado, sin sobrescribir opciones antiguas. El sonido comienza
silenciado; puede activarse y esa elección se conserva. La calidad automática
limita la selección a 720p en móvil y 1080p en TV. Las exclusiones dependen de los
géneros que informa TMDB, **no son un control parental**.

## Carga y errores

- TMDB se consulta por páginas explícitas, sin caché de páginas aleatorias global.
  Se filtran personas, identificadores/títulos inválidos, contenido marcado como
  adulto y los géneros excluidos.
- Se consultan como máximo seis títulos por página, dos búsquedas simultáneas,
  dos claves por título y diez páginas; la lista conserva como máximo 60 vídeos
  únicos por sesión de feed.
- El feed se reinicia al cambiar cuenta, filtros o idioma. La calidad y el sonido
  no obligan a volver a buscar títulos. Actualizar inicia una selección nueva.
- Se asocian resultados de búsqueda con el título normalizado, duración de 1 a
  180 segundos y URL/clave de YouTube válidas. Esa asociación no certifica que
  sean clips oficiales, estén autorizados por TMDB o pertenezcan al servidor.
- No hay resolución anticipada de todos los streams: sólo se resuelve el vídeo
  que se está viendo. Un resultado de búsqueda puede no ser reproducible; se
  muestra un error con Reintentar y se puede pasar a otro.
- Las solicitudes TMDB de Clips tienen un plazo de 20 segundos. Para las
  solicitudes síncronas del extractor se aplican presupuestos de 15 segundos
  por búsqueda y 20 por resolución, con un máximo de 10 por solicitud dentro
  de ese presupuesto. La finalización de una operación bloqueante depende
  también del extractor; una respuesta tardía no puede reactivar un player cerrado.
- Sin Internet o ante errores de TMDB/YouTube se informa explícitamente y queda
  disponible Volver. Un error al cargar otra página no descarta los clips previos.
  Cargar más/Reintentar son manuales si no hubo resultados nuevos: no hay un bucle
  ilimitado de solicitudes.

Las peticiones públicas reutilizan el cliente TMDB existente y el extractor
NewPipe existente. No usan rutas o credenciales del servidor multimedia, ni
añaden DNS alternativo, permisos, bibliotecas o actualizaciones masivas.

## Reproducción y ciclo de vida

El feed **no comparte el player principal ni crea una piscina de players**.
Sólo la página asentada tiene una instancia ExoPlayer. Durante el gesto se retira
la reproducción; las páginas vecinas sólo tienen imagen.

Al abrir ajustes, salir, cambiar de cuenta, perder el estado RESUMED o entrar
en PiP se detiene y libera la instancia de Clips. La liberación es idempotente
y sucede también directamente en los eventos de ciclo de vida, sin esperar a que
termine una extracción. Una comprobación posterior a la resolución impide usar
un resultado tardío. Un regreso rápido pausa/reanuda con una instancia nueva,
sin reutilizar una ya liberada. La pausa elegida por el usuario permanece al
volver a la misma página; no se guarda progreso de clips en el servidor.

El clip silenciado no solicita foco de audio. El sonido activado utiliza el foco
normal de ExoPlayer. No se modifican los enlaces PiP, MPV, ExoPlayer principal,
reportes de progreso, selección de pistas ni la continuidad LAN/WAN.
Clips no se convierte en reproducción de audio oculta ni en un nuevo modo PiP.

## Verificación y límites

Se ejecutaron:

- `python scripts/check-clips.py`: 62 comprobaciones JVM de producción para
  búsqueda/URLs, metadatos, método TMDB, preferencias, carga/cancelación/límites,
  pulsaciones y propiedad de reproducción, con dobles HTTP/Android; cuatro
  contratos de integración/lifecycle/recursos/foco.
- Pruebas existentes de PiP, voz, novedades, pistas TV, ojo de contraseña, borde,
  entrada TV, soporte, continuidad LAN/WAN y correcciones anteriores.
- Análisis sintáctico Kotlin de los archivos nuevos/modificados y
  `git diff --check`.

Se actualizó la comprobación antigua de alcance que prohibía Clips: esa
prohibición correspondía a la primera integración de sólo correcciones y fue
reemplazada por la aprobación posterior de esta función. Se mantienen las
comprobaciones de intros y de funciones de red todavía no aprobadas.

Se intentó `bash gradlew :phone:compileDebugKotlin --offline --console=plain`.
La ejecución se detuvo porque el plugin Android `com.android.application:9.2.1`
no estaba disponible en la caché de repositorios. No se llegó a compilar Android,
no se generó APK y no se verificó UI, audio, PiP o reproducción real de YouTube
en móvil/SHIELD. Las pruebas con dobles no acreditan esos comportamientos nativos.
No se cambió el plugin para ocultar esta limitación.

Antes de distribuir, compilar en el entorno Android habitual y verificar:

1. Gestos, textos, tamaños y mandos completos con pulsaciones mantenidas/canceladas.
2. Sonido, pausa, calidad y retorno desde ajustes/segundo plano; un único audio.
3. Salir/cambiar cuenta durante búsqueda o resolución lenta y entrar/salir de PiP.
4. Errores de Internet, TMDB y vídeos bloqueados/retirados de YouTube.
5. Volver a reproducción normal: MPV/ExoPlayer, posición, pistas y PiP conservados.
