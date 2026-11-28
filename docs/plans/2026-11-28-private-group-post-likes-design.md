# Diseño: «Me gusta» privado en publicaciones de grupo

## Decisión

Cada miembro puede marcar o quitar su propio «Me gusta» en una publicación. Se guarda un documento por persona en `/group_posts/{postId}/reactions/{uid}`; la ruta y el campo `userId` deben coincidir con la cuenta autenticada. El documento conserva `postId`, `groupId`, `groupGenerationId`, `type = LIKE` y marcas temporales del servidor. Aunque el cliente envía UID y tipo, las reglas exigen que el UID coincida con la sesión autenticada y que el tipo sea exactamente `LIKE`.

No se guardará un contador ni un mapa de usuarios en la publicación. Un contador de cliente sería manipulable, mientras que una lista compartida filtraría quién reaccionó; ambos quedan fuera del alcance. Las reglas permiten consultar solo el documento propio con `get`, niegan `list` y `update`, y permiten crear o borrar únicamente la reacción propia. Para cualquier operación, la publicación padre debe existir en la generación actual y el usuario debe tener una membresía v2 vigente. No se usa el fallback de arrays legacy.

## Flujo de datos

El repositorio lee únicamente el documento propio de reacción desde el servidor. Las reglas verifican que la publicación padre siga existiendo en la generación activa y que el miembro siga autorizado. Al cambiar el estado, una transacción vuelve a leer la reacción propia: crea solo si falta, no-op si ya existe, borra solo si existe. En el commit, las reglas vuelven a validar el padre y la membresía; así, pulsaciones repetidas no producen duplicados y «quitar» es idempotente, sin una lectura redundante de la publicación. Las reglas no permiten editar un documento de reacción ya creado.

El ViewModel guarda un estado temporal por publicación, cancela lecturas/escrituras cuando cambia cuenta, grupo o generación, y vuelve a comprobar membresía antes de aplicar un resultado. La tarjeta muestra «Me gusta» o «Te gusta», con carga y reintento; un error no modifica el estado del servidor. No hay contador visible.

## Verificación y límites

Las pruebas cubren el payload, miembro actual, no miembro, acceso cruzado entre UID, documento propio inexistente, publicación ausente, generación obsoleta, campos/timestamps inválidos, `list` y `update` denegados, y transiciones idempotentes del repositorio. El feed no requiere un índice nuevo. Firestore no elimina subcolecciones en cascada: al borrar una publicación, cualquier reacción hija que quede huérfana será inaccesible por estas reglas y necesitará limpieza privilegiada futura; no se amplía el permiso para exponerla.

La migración privilegiada de grupos legacy sigue pendiente. Esta función no despliega Firebase ni modifica `main`. No se instalarán ni aceptarán componentes del SDK: las comprobaciones Android quedan sujetas a la autorización pendiente; sí se ejecutarán las pruebas de reglas en el emulador y las verificaciones no dependientes del SDK disponibles.
