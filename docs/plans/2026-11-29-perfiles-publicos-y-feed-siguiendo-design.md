# Perfiles públicos seguros, seguimiento y feed «Siguiendo»

## Objetivo de esta fase

Añadir una primera capa social entre cuentas de Adora: perfiles públicos seguros y voluntarios, seguir/dejar de seguir, búsqueda básica de perfiles y un feed separado que muestre publicaciones de texto públicas de las cuentas seguidas. Esta fase es una parte del desarrollo de Adora, no la aplicación completa: no incluye aún publicaciones multimedia, historias públicas, notificaciones, moderación, bloqueo, mensajes entre desconocidos ni comentarios/likes públicos.

## Hechos del estado actual

- `/users/{uid}` contiene tanto datos de perfil como `groupId`, `groupInviteCode`, `groupName`, curiosidades y puntuación. Sus reglas son privadas y permiten leer/escribir sólo a la cuenta propietaria.
- `/group_posts` es un feed privado de grupo. Sus reglas dependen de membresía v2 y de la generación vigente del grupo; sus comentarios y reacciones están vinculados a esa misma frontera.
- No existen un perfil público separado, un grafo de seguimiento ni un feed «Siguiendo».
- La interfaz World 1 ya tiene una pestaña llamada `feed`, ocupada por el feed privado del grupo.
- No existe ahora una infraestructura de Cloud Functions para fan-out de publicaciones o mantenimiento de timelines.

## Alternativas consideradas y decisión

1. **Reutilizar `/users` y `/group_posts` añadiendo filtros de cliente:** se descarta. Las reglas de Firestore no son filtros; los campos privados del grupo no se deben hacer públicos y un filtro del cliente no crea una frontera de seguridad.
2. **Crear un perfil-proyección público y una colección de publicaciones pública independiente:** opción elegida. Evita copiar campos privados y mantiene intactas las reglas del feed de grupo.
3. **Generar timelines por seguidor con Cloud Functions:** se pospone. No hay backend desplegable existente, introducirlo añadiría una nueva superficie operativa y el usuario pidió mantener Firebase sin despliegues.

La fase usará colecciones separadas: `/public_profiles/{uid}`, `/public_profile_handles/{nombreNormalizado}`, `/social_graph/{uid}/following/{targetUid}`, `/public_posts/{postId}` y `/public_feed_indexes/{authorUid}`. La búsqueda será por nombre exacto, no por prefijo: el mapa de nombre apunta a un UID y luego se lee su proyección validada. Cada índice contiene sólo IDs recientes del propio autor; el cliente vuelve a leer cada publicación por documento y descarta cualquier ID cuyo autor no coincida. No se copiarán publicaciones a `/group_posts` ni a los documentos privados del perfil.

## Límites de privacidad y datos

- `/users/{uid}` se mantiene sin cambios de esquema ni de acceso.
- Un usuario debe activar voluntariamente su perfil público; los modelos empiezan con `discoverable = false`. Se crea una proyección que sólo contiene versión de esquema, UID, nombre de usuario y su forma normalizada, biografía, avatar remoto HTTPS y marcas de tiempo. Un avatar sólo se copia si no contiene credenciales, parámetros de consulta ni fragmentos; un avatar `content://`, `file://` o ruta local nunca se copia. Se excluyen email, grupo, invitación, curiosidades, puntuación y cualquier dato de actividad privada.
- Las proyecciones sólo se leen por ruta directa y deben tener forma exacta. La búsqueda usa un documento de nombre normalizado, sin listar ni consultar `/public_profiles`; el perfil leído debe coincidir con el nombre y UID del mapa.
- Cada documento `following` pertenece a la cuenta que sigue; sólo esa cuenta puede leer su lista, crear o borrar sus relaciones. No se permite seguirse a sí mismo ni seguir perfiles no públicos. No se publica una lista inversa de seguidores en esta fase.
- Las publicaciones de texto viven exclusivamente en `/public_posts`, se escriben sólo bajo la identidad del autor, tienen forma exacta/versionada y son visibles a cuentas autenticadas de Adora. La UI avisará que una publicación es pública. El autor puede borrarla; no se admiten cambios posteriores al texto en esta fase.
- Desactivar la visibilidad impide descubrir el perfil y publicar contenido nuevo, y elimina la proyección; no convierte automáticamente en privados los posts ya publicados. La UI debe explicarlo y ofrecer al autor borrar sus publicaciones. No se promete bloqueo ni privacidad retroactiva.
- Las reglas de `/group_posts`, comentarios y reacciones privadas no se debilitarán ni desplegarán.

## Arquitectura y flujo

1. Añadir modelos separados para `PublicProfile`, `PublicProfileHandle`, `FollowingEntry`, `PublicPost`, `PublicFeedIndex` y estados de UI. Cada conversión a mapa usa listas blancas explícitas y valida longitudes/IDs.
2. Añadir al repositorio lecturas/escrituras de proyección pública y su mapa de nombre, activación/desactivación transaccional, búsqueda por nombre exacto, seguimiento y des-seguimiento, publicación/eliminación de texto y observación de la lista propia de seguidos.
3. Al guardar el perfil privado, actualizar en la misma transacción la proyección pública sólo si ya está activada. La activación se basará en el documento privado existente y generará una proyección mínima; la desactivación borrará sólo esa proyección.
4. Observar la lista de seguidos dentro de una sesión autenticada. Para el feed, sumar la cuenta actual para que sus propias publicaciones también aparezcan, leer el índice directo de cada autor y obtener los IDs recientes indicados. Cada publicación se vuelve a leer individualmente, se valida y sólo se muestra si su autor está entre los autores seguidos o es la propia cuenta. La paginación avanzada se deja para una fase posterior; no se necesitan índices compuestos para este flujo.
5. Añadir una pantalla social con modos «Siguiendo» y «Descubrir»: composer sólo de texto, publicación pública claramente etiquetada, tarjetas de perfiles descubiertos, botones seguir/dejar de seguir, estado vacío/error y actualización. Mover el feed privado del grupo a una pestaña distinta; no sustituirlo ni mezclar sus datos.
6. Añadir un control explícito de perfil público en el perfil personal, con descripción de los campos que se comparten y del carácter persistente de las publicaciones públicas.
7. Limpiar listeners y estados del grafo/feed al cerrar sesión o cambiar de cuenta. Los errores no deben conservar datos de la sesión anterior.

## Reglas e índices

- Mantener el default-deny global y las reglas actuales de `/users` y `/group_posts`.
- Reglas específicas nuevas validarán forma/versionado, UID de ruta, campos permitidos, timestamps del servidor, identidad del autor y existencia del perfil privado correspondiente al crear una proyección o publicar.
- Los índices sólo aceptarán IDs de publicación con el formato `public_post_<32 caracteres hexadecimales minúsculos>`; las reglas validan toda la lista, rechazan IDs duplicados y no aceptan nombres de documentos de grupos o quedadas.
- Las lecturas directas de perfiles, mapas de nombres, índices y publicaciones sólo permitirán documentos completos con forma exacta. Las consultas `list` de perfiles, mapas, índices y publicaciones se deniegan; las pruebas cubren documentos malformados, listas denegadas y escrituras no atómicas. El cliente también valida autor e IDs antes de presentar un post.
- No hacen falta índices compuestos para el descubrimiento por nombre exacto ni para leer índices por autor; se conservan sólo los índices requeridos por las funciones de grupo/comentarios existentes.

## Secuencia de implementación

1. Guardar este diseño y mantener la rama `cue/adora-final-integration` como única rama objetivo.
2. Implementar modelos y validaciones unitarias, incluyendo que las proyecciones no contienen campos de grupo y que las rutas locales no se copian como avatar público.
3. Implementar reglas y pruebas de emulador adversariales: lectura pública mínima, ocultación de perfiles privados, rechazo de metadatos de grupo en proyecciones/posts, creación/cambio/baja atómicos de mapas de nombre, listas denegadas, seguimiento ajeno/self-follow/perfil no público, posts impersonados, lecturas no autenticadas y preservación de la privacidad de `/users`/`/group_posts`.
4. Implementar el repositorio y estados de sesión; probar operaciones y aislamiento de cuenta.
5. Conectar UI, mantener separada la navegación al feed de grupo y añadir pruebas disponibles para ViewModel/componentes.
6. Ejecutar comprobaciones JS/JSON/diff, suite Firestore Emulator, tests JVM Android y `assembleDebug` usando sólo el SDK ya autorizado. No instalar componentes adicionales.
7. Revisar el diff, confirmar que `main` y Firebase siguen intactos, hacer commit, push sólo a `cue/adora-final-integration` y revisar el resultado de CI.

## Criterios de aceptación

- Ninguna lectura del flujo público puede devolver el documento privado `/users` ni campos de grupo/invitación; los documentos malformados se rechazan en lecturas directas y las listas quedan denegadas.
- Un perfil sólo se descubre tras opt-in; el mapa de nombre normalizado coincide con el perfil y un usuario sólo controla sus propias relaciones de seguimiento.
- El feed público usa sólo `/public_posts` y sus índices por autor; el feed privado sigue usando sólo `/group_posts` y conserva sus barreras de membresía/generación.
- Crear, borrar o cambiar de cuenta no deja publicaciones/reacciones o identidades cruzadas en el estado visible.
- Reglas y pruebas de emulador cubren tanto intentos válidos como consultas o payloads adversariales; builds/tests frescos pasan antes de commit/push.
- No se declara Adora terminada: quedan capacidades sociales importantes fuera de esta fase.
