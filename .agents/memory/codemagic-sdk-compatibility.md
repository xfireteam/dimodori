---
name: Compatibilidad del SDK en Codemagic
description: Nombres de paquetes Android, herramientas antiguas en imágenes CI y límites de las pruebas simuladas.
---

No construir el identificador de una plataforma Android concatenando únicamente
el entero de `compileSdk`: las plataformas recientes pueden publicar una versión
menor explícita `.0` aunque Gradle admita configurar sólo la versión mayor.

**Why:** Una preparación de Codemagic pasó pruebas con herramientas simuladas,
pero falló contra Google porque solicitaba un identificador inexistente. La
imagen también exponía un `sdkmanager` antiguo, incapaz de interpretar la versión
actual de los metadatos XML. Bajar el SDK o las dependencias no era necesario.

**How to apply:** Consultar el catálogo oficial de Google y comprobar la
resolución con herramientas reales antes de afirmar que la preparación funciona.
Confirmar también cómo la biblioteca Android del propio Gradle convierte
`compileSdk` en un identificador de plataforma. No asumir que el primer
`sdkmanager` del `PATH`, ni una carpeta llamada `latest`, contiene la herramienta
adecuada; no renombrar ni eliminar instalaciones compartidas de la imagen CI.

Las herramientas recientes pueden delegar `sdkmanager` a Android CLI y mostrar
los paquetes con `/` en vez de `;`. Esto no significa que el paquete no exista.

**Why:** El ejecutable oficial consultado descargó su componente Android CLI y
normalizó así los nombres al listar el catálogo.

**How to apply:** Distinguir el archivo de herramientas fijado de los componentes
que éste inicia o descarga. No seguir sugerencias de inicialización o aceptar
licencias automáticamente sólo porque aparezcan en la salida de la herramienta.
