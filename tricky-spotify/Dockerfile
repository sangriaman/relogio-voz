ARG BUILD_FROM=debian:trixie-slim
FROM ${BUILD_FROM}

# PulseAudio (o Soloist em Linux toca por PulseAudio/PipeWire), socat para servir o som,
# curl/jq para descarregar o Soloist e ler as opções.
# O Soloist NÃO vem na imagem: é descarregado do Spotify no arranque (os binários
# não podem ser redistribuídos e expiram ao fim de 90 dias).
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
      pulseaudio pulseaudio-utils socat ca-certificates curl jq procps \
 && rm -rf /var/lib/apt/lists/*

COPY run.sh /run.sh
RUN chmod +x /run.sh

CMD ["/run.sh"]
