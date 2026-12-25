#!/usr/bin/env bash
# zn51-mirror.sh: copia de los cloud saves de Peanuts zn51, del seedbox al IBM y (opcional) a Google Drive cifrado con rclone.
#
# Nunca borra: si el seedbox pierde archivos, el espejo los conserva. Un archivo que cambia (state.tsv, history.tsv)
# guarda su versión anterior en changed/<fecha>/. Al final verifica cada zip contra el SHA-256 de history.tsv.
#
# Config: ~/.config/zn51-mirror.env (o la ruta en ZN51_MIRROR_ENV), con
#   SEEDBOX_SSH=USUARIO@SERVIDOR      # los mismos valores que findget.env
#   SEEDBOX_SSH_PORT=PUERTO
#   SEEDBOX_SSH_KEY=~/.ssh/seedbox
#   ZN51_REMOTE_DIR=PeanutsNativeZN51 # la carpeta de Settings › Cloud saves, relativa al home del seedbox
#   ZN51_MIRROR_DIR=~/zn51-saves      # dónde queda la copia en el IBM
#   ZN51_RCLONE_REMOTE=zn51crypt:     # opcional: un remoto "crypt" de rclone sobre Google Drive; vacío = sin Drive
# El servidor tiene que estar ya en ~/.ssh/known_hosts (findget ya lo dejó ahí): una clave distinta corta la copia.
set -euo pipefail

ENV_FILE=${ZN51_MIRROR_ENV:-$HOME/.config/zn51-mirror.env}
[ -r "$ENV_FILE" ] || { echo "zn51-mirror: falta $ENV_FILE (ver el comienzo de este script)" >&2; exit 2; }
# shellcheck disable=SC1090
. "$ENV_FILE"
: "${SEEDBOX_SSH:?falta SEEDBOX_SSH en $ENV_FILE}"
SEEDBOX_SSH_PORT=${SEEDBOX_SSH_PORT:-22}
SEEDBOX_SSH_KEY=${SEEDBOX_SSH_KEY:-$HOME/.ssh/seedbox}
SEEDBOX_SSH_KEY=${SEEDBOX_SSH_KEY/#\~/$HOME}
ZN51_REMOTE_DIR=${ZN51_REMOTE_DIR:-PeanutsNativeZN51}
ZN51_MIRROR_DIR=${ZN51_MIRROR_DIR:-$HOME/zn51-saves}
ZN51_MIRROR_DIR=${ZN51_MIRROR_DIR/#\~/$HOME}
ZN51_RCLONE_REMOTE=${ZN51_RCLONE_REMOTE:-}

stamp=$(date -u +%Y%m%d-%H%M%S)
cur="$ZN51_MIRROR_DIR/current"
mkdir -p "$cur" "$ZN51_MIRROR_DIR/changed" "$ZN51_MIRROR_DIR/log"
log="$ZN51_MIRROR_DIR/log/$stamp.log"
exec > >(tee -a "$log") 2>&1
echo "zn51-mirror $stamp: $SEEDBOX_SSH:$ZN51_REMOTE_DIR -> $cur"

ssh_cmd=(ssh -p "$SEEDBOX_SSH_PORT" -i "$SEEDBOX_SSH_KEY" -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=20)

# 1. El seedbox tiene que tener la carpeta con al menos un juego; si no, no se toca el espejo (una pérdida allá no se copia acá).
n=$("${ssh_cmd[@]}" "$SEEDBOX_SSH" "find '$ZN51_REMOTE_DIR/saves' -maxdepth 2 -name state.tsv 2>/dev/null | wc -l") || { echo "ERROR: no se pudo entrar al seedbox"; exit 3; }
if [ "${n:-0}" -eq 0 ]; then
  echo "ERROR: el seedbox no tiene $ZN51_REMOTE_DIR/saves/*/state.tsv. El espejo queda como estaba."
  exit 4
fi
echo "juegos en el seedbox: $n"

# 2. Copia sin borrar; lo que cambia guarda su versión anterior. Los temporales de una subida a medias no se copian.
rsync -a --checksum --itemize-changes --backup --backup-dir="$ZN51_MIRROR_DIR/changed/$stamp" --exclude='*.tmp-*' \
  -e "${ssh_cmd[*]}" "$SEEDBOX_SSH:$ZN51_REMOTE_DIR/saves/" "$cur/saves/"
rmdir "$ZN51_MIRROR_DIR/changed/$stamp" 2>/dev/null || true

# 3. Cada zip contra history.tsv (columnas: zip, ms, equipo, hash del save, sha256 del zip, bytes).
bad=0; checked=0
for h in "$cur"/saves/*/history.tsv; do
  [ -e "$h" ] || continue
  d=$(dirname "$h")
  while IFS=$'\t' read -r zip _ _ _ sha _; do
    case "$zip" in ''|\#*) continue ;; esac
    [ -e "$d/$zip" ] || continue   # ya no está en el seedbox ni se copió nunca: nada que verificar
    checked=$((checked + 1))
    if [ "$(sha256sum "$d/$zip" | cut -d' ' -f1)" != "$sha" ]; then
      echo "DAÑADO: $(basename "$d")/$zip no coincide con su SHA-256"; bad=$((bad + 1))
    fi
  done < "$h"
done
echo "zips verificados: $checked, dañados: $bad"

# 4. Drive (opcional): rclone copy, que tampoco borra. Con algo dañado no se toca, para que Drive conserve la copia buena.
if [ -n "$ZN51_RCLONE_REMOTE" ] && [ "$bad" -gt 0 ]; then
  echo "Drive: NO se copió, porque hay zips dañados (revisá arriba)"
elif [ -n "$ZN51_RCLONE_REMOTE" ]; then
  rclone copy "$ZN51_MIRROR_DIR" "$ZN51_RCLONE_REMOTE" --exclude 'log/**' --log-level NOTICE
  echo "Drive: copiado a $ZN51_RCLONE_REMOTE"
fi

# Los logs de más de 90 días se van.
find "$ZN51_MIRROR_DIR/log" -name '*.log' -mtime +90 -delete
[ "$bad" -eq 0 ] || exit 5
echo "listo"
