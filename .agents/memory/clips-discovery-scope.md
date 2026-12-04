---
name: Clips públicos de descubrimiento
description: Distinguir clips públicos de YouTube de la biblioteca y preservar la reproducción principal.
---

Clips es descubrimiento de vídeos cortos públicos asociados a títulos de TMDB,
no una función que extraiga fragmentos de los archivos privados del usuario.
No debe indicar que un título se posee o está disponible en el servidor.

**Why:** El alcance aprobado separó explícitamente estos clips de la biblioteca,
sin editor, descarga offline ni sustitución de pantallas propias de DIMODORI.

**How to apply:** Mantener el acceso desde Descubrir y el etiquetado público.
No convertir un resultado de búsqueda de YouTube en disponibilidad local.

La reproducción de Clips debe tener propiedad separada del player principal,
sin reportar progreso de películas/capítulos ni dejar audio al perder visibilidad.
El valor inicial de sonido es silenciado, con elección posterior persistente.

**Why:** Se eligió aislamiento y un solo clip activo para proteger PiP, foco de
audio y progreso existentes; no se portó la piscina de players del feed original.

**How to apply:** No compartir instancias con reproducción principal ni activar
players anticipados al ampliar el feed. Preservar el límite de visibilidad y
respetar los indicadores de foco TV sin extender el borde blanco a Clips.
