# TeleCast: del Chrome del PC a la tele

Dos piezas:

- **`tv-app/`**: app para Android TV / Google TV / Fire TV. Reproductor a pantalla completa (ExoPlayer) que recibe el vídeo por la WiFi.
- **`chrome-extension/`**: extensión de Chrome. Detecta el vídeo que suena en la pestaña, lo manda a la tele y hace de mando a distancia.

Solo viaja el vídeo y el audio, nada de la web (ni anuncios ni menús). La tele descarga el vídeo directamente del servidor; el PC no hace de intermediario.

## 1. Compilar en GitHub

1. Crea un repositorio **público** (por ejemplo `telecast`) y sube todo el contenido de esta carpeta, incluida la carpeta oculta `.github`.
   - Si al arrastrar no se sube `.github`, en GitHub haz *Add file → Create new file*, llámalo `.github/workflows/build.yml` y pega el contenido del archivo.
2. En la pestaña **Actions** verás "Compilar TeleCast". Tarda unos 4–5 minutos.
3. Cuando termine, en **Releases → latest** tendrás:
   - `TeleCast.apk`
   - `TeleCast-extension-chrome.zip`

Enlace fijo para Downloader en la tele:
`https://github.com/TU_USUARIO/telecast/releases/download/latest/TeleCast.apk`

Cada vez que subas cambios se recompila y se instala **encima** de la versión anterior, porque la firma es siempre la misma.

## 2. Instalar en la tele

Con Downloader, abre el enlace de arriba, instala y abre **TeleCast**. En la pantalla verás la **IP de la tele** (por ejemplo `192.168.1.50`).

## 3. Instalar la extensión en Chrome

1. Descomprime `TeleCast-extension-chrome.zip` en una carpeta que no vayas a borrar (o usa directamente la carpeta `chrome-extension`).
2. Abre `chrome://extensions`, activa **Modo de desarrollador** y pulsa **Cargar descomprimida**. Elige esa carpeta.
3. Fija el icono rojo de TeleCast en la barra. Púlsalo, abre ⚙ y pon la IP de la tele. Dale a *Probar conexión*.

## 4. Uso

1. En la web, dale al **play** para que el vídeo empiece a cargar. El icono mostrará un número con los vídeos detectados.
2. Abre TeleCast y pulsa **▶ Tele** en el marcado con ⭐ (normalmente la lista HLS maestra, que trae todas las calidades).
   - Si ese da error, prueba con otro de la lista.
3. El vídeo del PC se pausa y sigue en la tele en el mismo punto.

### Mando de la tele
| Botón | Acción |
|---|---|
| ◀ / ▶ | −10 s / +10 s. Si lo mantienes pulsado acelera a 30 s, 1 min y 2 min |
| OK | Pausa / reanudar (y enseña la barra) |
| ▲ | Enseña la barra de progreso |
| ▼ o ☰ | Menú: **calidad**, **audio**, **subtítulos**, **velocidad**, **imagen** (ajustar/zoom/estirar), volver al principio |
| ⏪ ⏩ (si tu mando los tiene) | −30 s / +30 s |
| Atrás | Oculta la barra; si ya está oculta, detiene el vídeo |

### Desde Chrome (mando a distancia)
Barra para saltar a cualquier punto, botones −30/−10/+10/+30, play/pausa, detener y selectores de calidad, audio, subtítulos, velocidad e imagen.

Además, la app recuerda en qué punto te quedaste en cada vídeo.

## Limitaciones
- La app TeleCast tiene que estar **abierta** en la tele para recibir vídeos.
- Netflix, Prime, Disney+, Max y similares usan **DRM** y no se pueden enviar. Para esas, usa sus apps de la tele.
- Algunas webs dan enlaces que caducan en pocos minutos o que solo valen para tu IP. Si la tele da "HTTP 403", vuelve a darle al play en el PC y reenvíalo.
- Los vídeos que van troceados por la propia web en JavaScript (sin `.m3u8`, `.mpd` ni `.mp4`) no aparecen en la lista.
