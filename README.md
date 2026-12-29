# null-explorer

Explorador de archivos ligero y multi-almacenamiento para Android (`Explorer`).

## Especificaciones

- **Application ID**: `com.nulldnx.explorer`
- **Versión**: `1.0.0` (`versionCode = 1`)
- **SDK**: `minSdk 21` / `targetSdk 34` / `compileSdk 34`
- **Lenguaje**: Kotlin

## Características

- **Backends de almacenamiento**: local (`LocalStorageBackend.kt`), **SMB** con escáner de red (`SmbScanner.kt` / `SmbStorageBackend.kt`), **FTP** (`FtpStorageBackend.kt`) y **Google Drive** (`DriveStorageBackend.kt`).
- Caché remota (`RemoteCacheManager.kt`) y manejo de archivos comprimidos (`ArchiveManager.kt`).
- **Selector de archivos del sistema** (`GET_CONTENT` / `PICK`) y soporte **SAF `DocumentsProvider`** con URIs de `MediaStore`.
- Integración con hoja de compartir (*Save to Explorer*).
- Creación inteligente de archivos/carpetas (barra final `/` para carpeta, estilo `oil.nvim`).
- Administrador de apps en cuadrícula (`AppManager.kt`) y apertura directa de audio con `null-music` si está instalado.

## Compilación

```bash
./gradlew assembleDebug
```
