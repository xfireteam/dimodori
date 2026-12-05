---
name: Identificadores de bibliotecas Emby
description: Diferencia entre los identificadores de bibliotecas guardados en permisos y los devueltos por el catálogo.
---

No asumir que los identificadores de bibliotecas de la política del usuario
coinciden literalmente con los identificadores del catálogo.

**Why:** En los servidores del usuario, los permisos referencian bibliotecas con
GUID, mientras que sus fichas y antecesores devuelven identificadores numéricos.
La comparación literal no reconocía ninguna biblioteca aunque todas existían.
Emby pudo resolver los GUID a las mismas fichas de biblioteca del catálogo.

**How to apply:** Pedir a Emby la ficha del identificador original para establecer
su equivalencia y comprobarla contra las bibliotecas conocidas. No adivinar por
nombres, posiciones o rutas. Al modificar y restaurar permisos, conservar los
identificadores originales de la política, sin sustituirlos por los del catálogo.
