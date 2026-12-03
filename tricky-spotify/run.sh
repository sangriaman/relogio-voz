#!/bin/bash
# Tricky Spotify: uma coluna Spotify oficial (Spotify Soloist) por relógio.
# Cada Soloist toca para um "altifalante virtual" (null sink do PulseAudio) e o som
# desse altifalante é servido em PCM (s16le, 44,1 kHz, estéreo) numa porta TCP,
# que o Tricky lê e toca no relógio.
set -u

OPT=/data/options.json
BIN=/data/bin/soloist
URL=https://soloist-builds.spotifycdn.com/soloist_release_x86_64.tar.gz
export PULSE_SERVER=unix:/tmp/pulse.sock

log() { echo "[$(date '+%F %T')] $*"; }

KEY=$(jq -r '.api_key // ""' "$OPT")
if [ -z "$KEY" ]; then
  log "Falta a chave do Soloist (api_key) nas opções do add-on. Gera-a em https://developer.spotify.com/dashboard/soloist"
  sleep infinity
fi
N=$(jq '.relogios | length' "$OPT")

# --- Soloist: descarregar (no arranque, 1 vez por dia, ou quando um morre logo) ---
LAST_DL=0
update_soloist() {
  local now; now=$(date +%s)
  if [ -x "$BIN" ] && [ $((now - LAST_DL)) -lt "${1:-86400}" ]; then return 1; fi
  LAST_DL=$now
  log "A descarregar o Spotify Soloist…"
  rm -rf /tmp/sol && mkdir -p /tmp/sol /data/bin
  if ! curl -fsSL --retry 3 -o /tmp/sol/s.tgz "$URL" || ! tar xzf /tmp/sol/s.tgz -C /tmp/sol; then
    log "ERRO: não consegui descarregar o Soloist"; return 1
  fi
  local f; f=$(find /tmp/sol -type f -name soloist | head -1)
  [ -n "$f" ] || { log "ERRO: o arquivo não tem o executável soloist"; return 1; }
  if [ -x "$BIN" ] && cmp -s "$f" "$BIN"; then log "Soloist já estava atualizado"; return 1; fi
  install -m 755 "$f" "$BIN"
  log "Soloist instalado: $("$BIN" --version 2>&1 | head -1)"
  return 0
}

# --- PulseAudio com um altifalante virtual por relógio ---
rm -f /tmp/pulse.sock
ARGS=(--system --disallow-exit --disallow-module-loading=false --exit-idle-time=-1 -n
      --load="module-native-protocol-unix auth-anonymous=1 socket=/tmp/pulse.sock")
for i in $(seq 0 $((N - 1))); do
  P=$(jq -r ".relogios[$i].porta" "$OPT")
  ARGS+=(--load="module-null-sink sink_name=r$P rate=44100 channels=2")
done
# (sem D-Bus no contentor: os avisos do PulseAudio sobre isso são inofensivos e ficam calados)
pulseaudio "${ARGS[@]}" --log-target=stderr --log-level=error 2>/dev/null &
for _ in $(seq 1 50); do [ -S /tmp/pulse.sock ] && break; sleep 0.2; done
pactl list short sinks || { log "ERRO: o PulseAudio não arrancou"; sleep 60; exit 1; }

# --- servidor de som: cada ligação do relógio recebe o PCM do seu altifalante ---
for i in $(seq 0 $((N - 1))); do
  P=$(jq -r ".relogios[$i].porta" "$OPT")
  socat TCP-LISTEN:"$P",reuseaddr,fork,nodelay \
    SYSTEM:"parec -d r$P.monitor --raw --format=s16le --rate=44100 --channels=2 --latency-msec=60" &
  log "Som do altifalante r$P disponível na porta $P"
done

update_soloist 0 || true
[ -x "$BIN" ] || { log "ERRO: sem Soloist; volto a tentar daqui a 10 min"; sleep 600; exit 1; }

declare -A PID STARTED
start_one() {
  local i=$1 NOME P
  NOME=$(jq -r ".relogios[$i].nome" "$OPT"); P=$(jq -r ".relogios[$i].porta" "$OPT")
  mkdir -p "/data/inst/$P" "/tmp/cache/$P"
  # a chave fica guardada na pasta de dados (não aparece na lista de processos)
  printf '%s\n' "$KEY" | "$BIN" setup-api-key --data-dir "/data/inst/$P" >/dev/null 2>&1 || log "AVISO: não consegui guardar a chave para \"$NOME\""
  PULSE_SINK="r$P" "$BIN" --device-name "$NOME" \
    --data-dir "/data/inst/$P" --cache-dir "/tmp/cache/$P" --cache-size 200 \
    2>&1 | sed -u "s/^/[$NOME] /" &
  PID[$i]=$!; STARTED[$i]=$(date +%s)
  log "Coluna \"$NOME\" a correr (som na porta $P)"
}

for i in $(seq 0 $((N - 1))); do start_one "$i"; done

# --- vigilância: reinicia o que morrer e atualiza o Soloist 1 vez por dia ---
while true; do
  sleep 20
  if update_soloist 86400; then
    log "Nova versão do Soloist: a reiniciar as colunas"
    pkill -f "$BIN" || true; sleep 2
  fi
  for i in $(seq 0 $((N - 1))); do
    if ! kill -0 "${PID[$i]}" 2>/dev/null || ! pgrep -f "$BIN" >/dev/null; then
      # se morreu pouco depois de arrancar (ex.: versão expirada), tentar atualizar já
      if [ $(( $(date +%s) - ${STARTED[$i]} )) -lt 120 ]; then update_soloist 600 || true; sleep 30; fi
      pkill -f "\-\-data-dir /data/inst/$(jq -r ".relogios[$i].porta" "$OPT")" 2>/dev/null || true
      start_one "$i"
    fi
  done
done
