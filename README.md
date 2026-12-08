# Adora — Quedadas & Salidas + Mundo Bíblico con IA

App Android en **Kotlin + Jetpack Compose** con dos mundos integrados:

- **Mundo 1 (Social & Salidas):** Perfil personalizable, grupos multiusuario con invitaciones privadas, feed privado de grupo, y **Adora Social público** con perfiles, seguimiento, feed, Stories temporales de publicaciones propias, likes, comentarios, un centro privado de actividad paginado para comentarios, respuestas, nuevos seguidores y Me gusta, guardados, mensajes privados y publicaciones de texto, una foto o un vídeo MP4. También incluye calendario interactivo, mapa con **Google Maps Compose**, chat grupal con notas de voz, álbum compartido, Agente IA social y **8 minijuegos**.
- **Mundo 1 (Social & Salidas):** Perfil personalizable, grupos multiusuario con invitaciones privadas, feed privado de grupo, y **Adora Social público** con perfiles, seguimiento, feed, Stories temporales de texto y de publicaciones propias, likes, comentarios, un centro privado de actividad paginado para comentarios, respuestas, nuevos seguidores y Me gusta, guardados, mensajes privados y publicaciones de texto, una foto o un vídeo MP4. También incluye calendario interactivo, mapa con **Google Maps Compose**, chat grupal con notas de voz, álbum compartido, Agente IA social y **8 minijuegos**.
- **Mundo 2 (Estudio Bíblico con IA):** Lector bíblico versículo a versículo (66 libros, búsqueda, favoritos, notas y navegación entre capítulos), estudios guiados con progreso real en Room, agenda de estudio persistente, trivia bíblica y asistente **Adora IA** con Gemini.

---

> **Estado: en desarrollo.** Adora todavía no es una red social completa ni está lista para producción. Las publicaciones públicas admiten texto, una foto JPEG/PNG/WebP (máximo 8 MB) o un vídeo MP4 de hasta 60 segundos y 50 MB. Las Stories públicas duran unas 24 horas: se puede publicar texto independiente o compartir una publicación propia ya existente. Hay una activa por autor; las fotos y los vídeos de Story independientes siguen pendientes. Las recomendaciones siguen fuera de este incremento. La migración privilegiada de grupos legacy sigue pendiente; las reglas e índices de Firebase no se han desplegado.

## Compilación rápida

El proyecto compila y funciona en modo local/gratis sin necesidad de claves privadas:

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

Las pruebas de reglas para Firestore y Storage usan puertos alternativos en un proyecto `demo` aislado, sin reutilizar los emuladores de desarrollo:

```bash
./node_modules/.bin/firebase emulators:exec \
  --config firebase.public-post-media.test.json \
  --project demo-no-project \
  "node --test firestore.test.js storage.test.js"
```

---

## Cómo activar los servicios en la nube (Claves y Credenciales)

1. **Google Maps real incrustado + API.Bible opcional (`.env`):**
   Crea un archivo `.env` en la raíz del proyecto (copiando `.env.example`):
   ```properties
   MAPS_API_KEY=TU_CLAVE_DE_GOOGLE_MAPS_ANDROID
   BIBLE_API_KEY=TU_CLAVE_DE_API_BIBLE_OPCIONAL
   ```
   - `MAPS_API_KEY`: Obtén tu clave en Google Cloud Console con **Maps SDK for Android** habilitado. Sin esta clave, la app entra automáticamente en modo compañero con búsqueda Geocoder, GPS y botón directo para abrir Google Maps externo.
   - `BIBLE_API_KEY`: Opcional. Sin clave, el lector bíblico usa automáticamente el proveedor gratuito público en español (`RVR1960`, `NVI`, `NTV`, `LBLA`, `DHH`).

2. **Firebase (Google Sign-In, Firestore multiusuario, Firebase Storage y Gemini AI):**
   - Descarga tu `google-services.json` desde Firebase Console para el paquete `com.aistudio.dondesaulo.vuxmjr` y colócalo en `app/google-services.json`.
   - **Pendiente — no desplegar todavía las reglas ni los índices:** la migración privilegiada de grupos legacy sin `generationId`/registro no está implementada ni verificada; el self-backfill desde el cliente no puede arrancar sobre esos grupos. Consulta `docs/GROUP_INVITES_SECURITY_AND_MIGRATION.md` y completa inventario, respaldo, backfill y ensayo antes del despliegue.
   - Solo después de validar esa migración, el comando de despliegue será:
     ```bash
     firebase deploy --only firestore:rules,firestore:indexes,storage
     ```
