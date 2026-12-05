---
name: Top semanal del servidor
description: Alcance solicitado para evaluar un ranking semanal antes de integrarlo.
---

El usuario pidió evaluar un Top 10 de los más reproducidos de la semana encima
de Bibliotecas. Eligió contar a todos los usuarios del servidor, no sólo al usuario
conectado. Primero pidió evaluar la posibilidad; después autorizó desarrollar
la integración.
El usuario confirmó que Playback Reporting está instalado en Emby y eligió
dos Top 10 separados: películas y series.
El Top corresponde al servidor seleccionado en la app: al cambiar de servidor,
cambia el ranking. No se suman reproducciones de distintos servidores.

**Why:** El usuario definió ese alcance y autorizó la integración tras la evaluación.

**How to apply:** No presentar contadores personales o popularidad externa como
un ranking semanal del servidor. Evaluar disponibilidad de historial con fechas
y permisos para activar los datos reales.

Las instalaciones Emby de BASIC y PREMIUM son independientes aunque sus
respuestas públicas comparten un mismo Id. El usuario confirmó que no son
direcciones alternativas de una sola instalación.

**Why:** La comprobación de las seis direcciones del selector encontró Id
coincidentes; usar sólo ese Id mezclaría historiales de instalaciones distintas.

**How to apply:** En el Top, mantener separados selección, caché y consultas por
instalación configurada, además de comprobar el Id esperado. Respetar las parejas
local/pública explícitas del selector. No cambiar los Id de Emby ni reinterpretar
automáticamente cuentas o rutas de conexión por esta coincidencia.
