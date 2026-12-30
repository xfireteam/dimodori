---
name: Compilar Android en este entorno
description: Es posible compilar DIMODORI aquí; requisitos y límites.
---
Se puede compilar (incluido release con R8) instalando el SDK de Android en una
carpeta ignorada de `.cache`, con las mismas versiones que usa Codemagic.
El usuario aceptó la licencia del SDK.

**Why:** se dio por imposible y varios cambios quedaron sin compilar.

**How to apply:** el entorno tiene 8 GB; el release necesita pocos workers, Kotlin
en proceso y un heap de unos 3,5 GB o Gradle muere. Firmar solo con una clave
desechable y borrar los artefactos; publicar es tarea de Codemagic.
