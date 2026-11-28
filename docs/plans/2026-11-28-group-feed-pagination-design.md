# Diseño: paginación segura del feed privado

## Objetivo y estado actual

El feed de grupo ya filtra por `groupId` y `groupGenerationId`, pero `observeGroupPosts` escucha y descarga toda la colección coincidente y luego ordena los documentos en memoria usando solo los segundos de `createdAt`. El coste de lectura, transferencia y memoria aumenta con todo el historial, y dos publicaciones con el mismo segundo no tienen un desempate explícito en el cliente. Esta mejora deja el esquema de `GroupPost` intacto y limita el trabajo por pantalla.

## Alternativas

1. **Mantener la escucha sin límite y recortar solo la UI.** Se descarta: el límite visual no reduce lecturas ni datos descargados y tampoco controla la consulta.
2. **Usar solo páginas puntuales y quitar la escucha en vivo.** Se descarta por ahora: resuelve la escala, pero regresiona la actualización en tiempo real que ya ofrece el prototipo.
3. **Página reciente en vivo + páginas históricas con cursor (elegida).** La primera consulta usa ambos filtros obligatorios, orden descendente por `createdAt` y un máximo de 21 documentos: 20 visibles más uno para determinar si hay otra página. El cursor se construye desde el snapshot del vigésimo documento; Firestore usa `__name__` como desempate de índice, por lo que snapshots iguales al orden de la consulta conservan una frontera precisa. Las páginas anteriores son lecturas puntuales con los mismos filtros, orden, límite y cursor.

## Flujo y estados

El ViewModel conserva la página reciente observada y las páginas históricas ya cargadas, fusiona por ID y ordena por `createdAt` (segundos y nanosegundos) y después por ID descendente. Una carga incremental tiene estado y error propios, no reemplaza el feed visible y se puede reintentar. La primera página sigue en vivo mientras el usuario está en la cabecera. Solo se crea un cursor desde un snapshot confirmado por el servidor y sin escrituras locales pendientes; se escuchan también cambios de metadatos y las páginas históricas se consultan en servidor. Si ya está cargando o mostrando historia y la escucha detecta que cambió la frontera reciente, congela la secuencia actual y muestra «Hay cambios en el feed · Actualizar». Esto evita huecos/duplicados cuando nuevas publicaciones desplazan la frontera de paginación; al actualizar se reinicia el cursor y se vuelve a la página reciente. Logout, cambio de grupo, pérdida de membresía o cambio de generación cancela cargas y vacía cursores y contenido de ámbito anterior.

## Seguridad, datos y migración

Las reglas de `list` mantienen membresía v2 y generación vigente y además exigen `request.query.limit <= 21`; las consultas sin límite o con más resultados quedan denegadas. La UI no es una frontera de seguridad. Ningún post legacy recibe una generación nueva ni se reescribe: los documentos sin generación vigente continúan fuera del feed. El trabajo no cambia `main` ni despliega reglas o índices; el backfill privilegiado de grupos legacy sigue siendo un bloqueo independiente.

## Verificación

- Tests de reglas: consulta válida limitada por grupo+generación, denegación sin límite y sobre el máximo.
- Test de repositorio con Firestore Emulator: varias páginas, documentos con timestamps repetidos, orden estable, sin duplicados ni omisiones, `hasMore` correcto y rechazo de miembro/ámbito/generación no autorizados.
- Tests JVM puros: fusión por ID, orden de timestamp con nanosegundos y cursor/estado al cambiar de ámbito.
- Build y suite completa solo con SDK/Build Tools ya instalados; si falta el emulador, registrar el bloqueo y usar CI, no declarar el test aprobado.

Referencias oficiales: [Firestore — Query cursors](https://firebase.google.com/docs/firestore/query-data/query-cursors), [Firestore — Securely query data](https://firebase.google.com/docs/firestore/security/rules-query) y [Firestore — Index overview](https://firebase.google.com/docs/firestore/query-data/index-overview).
