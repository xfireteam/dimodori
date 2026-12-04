---
name: Subtítulos del servidor
description: Alcance aprobado y límites de seguridad de la administración remota frente a las copias offline.
---

La administración de subtítulos de películas y capítulos se aprobó para móvil
y TV por separado de la primera actualización de sólo correcciones.
Los cambios se hacen en el servidor y pueden afectar a otros usuarios:
el borrado requiere confirmación explícita y sólo abarca pistas externas.
Las copias offline y su eliminación local son funciones separadas.

**Why:** El usuario pidió incorporar administración de subtítulos sin perder
las mejoras previas. El plan aceptado distingue expresamente los archivos del
servidor de las descargas locales.

**How to apply:** No reutilizar la selección de idioma como acción destructiva.
No cambiar descargas antiguas automáticamente. Respetar permisos reales y
verificar cambios observables: una respuesta HTTP exitosa no demuestra que un
proveedor haya incorporado una pista. No probar borrado sobre bibliotecas reales
sin contenido de prueba autorizado.
