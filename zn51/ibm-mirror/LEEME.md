# Espejo de los cloud saves en el IBM (y en Drive)

Copia todos los días `~/PeanutsNativeZN51/saves/` del seedbox al IBM y, si lo configurás, a Google Drive cifrado.
La app no cambia: esto corre solo en el IBM, con la misma clave SSH que ya usa findget.

## Qué hace (y qué no)

- **Nunca borra.** Si el seedbox pierde archivos, el espejo los conserva. Si el seedbox queda vacío, el espejo no se toca y el script termina con error.
- **Lo que cambia se guarda.** La versión anterior de `state.tsv` o `history.tsv` queda en `~/zn51-saves/changed/<fecha>/`.
- **Verifica.** Compara cada zip con su SHA-256 de `history.tsv`. Si hay alguno dañado, **no toca Drive**, así Drive conserva la copia buena. La corrida siguiente repara el espejo desde el seedbox, si allá está bien.
- **Corta si cambia la clave del servidor** (StrictHostKeyChecking yes), igual que la app.
- **Drive va cifrado** con `rclone crypt`: Google no ve los nombres ni el contenido.

Probado en un contenedor contra un servidor SFTP de prueba: primera copia, archivo perdido en el seedbox, zip dañado, seedbox vacío y clave del servidor cambiada.

## Instalación en el IBM

1. Instalar rsync y rclone (desde el repositorio de tu distro o https://rclone.org/downloads/):

```bash
sudo apt install rsync rclone
```

2. Copiar el script y la configuración:

```bash
mkdir -p ~/bin ~/.config/systemd/user && cp zn51-mirror.sh ~/bin/ && chmod +x ~/bin/zn51-mirror.sh
```

```bash
cp zn51-mirror.env.example ~/.config/zn51-mirror.env && chmod 600 ~/.config/zn51-mirror.env && nano ~/.config/zn51-mirror.env
```

3. Probar a mano. Tiene que terminar en `listo`:

```bash
~/bin/zn51-mirror.sh
```

4. Activar el timer: todos los días a las 03:17. Si el IBM estaba apagado, corre al prender.

```bash
cp zn51-mirror.service zn51-mirror.timer ~/.config/systemd/user/ && systemctl --user daemon-reload && systemctl --user enable --now zn51-mirror.timer
```

```bash
sudo loginctl enable-linger $USER
```

El segundo comando hace que el timer corra aunque no tengas sesión abierta. Ver la última corrida:

```bash
journalctl --user -u zn51-mirror -n 30
```

## Drive (opcional)

Se configura una sola vez con `rclone config`. La autorización de Google se hace en el navegador. **Las dos contraseñas del cifrado guardalas aparte** (por ejemplo, en tu gestor de contraseñas): sin ellas, la copia de Drive no se puede leer.

1. `rclone config` → `n` → nombre `gdrive` → tipo `drive` → scope `drive.file` → aceptar en el navegador.
2. `rclone config` → `n` → nombre `zn51crypt` → tipo `crypt` → remote `gdrive:PeanutsNativeZN51-espejo` → cifrar nombres: `standard` → poner las dos contraseñas.
3. En `~/.config/zn51-mirror.env`: `ZN51_RCLONE_REMOTE=zn51crypt:`
4. Comprobar:

```bash
~/bin/zn51-mirror.sh && rclone ls zn51crypt: | head
```

## Restaurar desde el espejo

Cada zip de `~/zn51-saves/current/saves/<title ID>/` es un save completo, el mismo formato que *Saves › Restore saves* de la app. Para volver a ponerlo en el seedbox, copialo a la misma carpeta de allá. Después, en la app: página del juego → estado de la nube → **Older saves**.

```bash
rsync -a ~/zn51-saves/current/saves/ USUARIO@SERVIDOR:PeanutsNativeZN51/saves/ -e "ssh -p PUERTO -i ~/.ssh/seedbox"
```

Desde Drive, primero bajarlo:

```bash
rclone copy zn51crypt:current ~/zn51-restore
```
