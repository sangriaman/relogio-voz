# Tricky — assistente de voz para o Xiaomi Mi Smart Clock (LineageOS)

App Android para o Mi Smart Clock (X04G, 32 bits, Android 13) com assistente de voz em português.
O reconhecimento de voz é feito **no próprio relógio** (Vosk, modelo `vosk-model-small-pt`).

## O que faz

Carrega no **Tricky**, no mosaico **🎤 Falar** ou no **botão do meio** do relógio, espera pelo bip e pede:

| Pedido | Exemplo |
|---|---|
| Horas e data | "Que horas são?", "Que dia é hoje?" |
| Temporizador | "Temporizador de dez minutos" |
| Alarme | "Acorda-me às sete e meia" |
| Meteorologia | "Como está o tempo?", "Vai chover amanhã em Braga?" |
| Pesquisa | "O que é a fotossíntese?", "Pesquisa no Google receitas de bacalhau" |
| Home Assistant | "Liga a resistência", "Desliga a tomada" |
| Música (YouTube) | "Toca Xutos e Pontapés" |
| Rádios | "Põe a Rádio Comercial", "Toca a rádio Antena um" |
| Controlo | "Pára", "Continua", "Próxima", "Anterior", "Mais alto", "Volume a 50 por cento" |

## Rotina

- Dias úteis às **07:30**: "Bom dia, Sofia! Está na hora de acordar." (sem despertador ao fim de semana, nos feriados — incluindo o de Guimarães — e nas férias escolares: Natal, Carnaval, Páscoa e verão, até 2027/28).
- Todos os dias às **21:30**: "Boa noite, Sofia! Está na hora de dormir." e o ecrã passa a **modo noite** (escuro, só as horas) até de manhã. Tocar no ecrã mostra o ecrã normal durante 1 minuto.
- Nome e horas mudam-se em ⚙.

## Testes e assinatura

- Os testes (`app/src/test`) correm no GitHub antes de compilar; se algum falhar, nada é
  publicado e os relógios não recebem a versão.
- A chave `app/relogio.keystore` é antiga e pública: serve só para a rotação. A chave nova
  está nos Secrets do repositório (`RELOGIO_KEYSTORE_B64`, `RELOGIO_KEYSTORE_PASS`) e o
  workflow assina os APKs com rotação de chave (APK Signature Scheme v3.1). Guardar uma
  cópia da chave nova fora do GitHub: sem ela não há atualizações.

## Aspeto: Tricky ou Spartan

Em ⚙ → **Aspeto do relógio** escolhe-se entre:

- **Tricky** — o coelhinho em fundo turquesa (relógio da Sofia).
- **Spartan** — HUD preto e verde (base: DESIGN.md da NVIDIA, coleção awesome-design-md), com
  uma imagem escolhida pelo dono em ⚙ → **Escolher imagem**, dentro de uma moldura com cantos verdes.
  Sugestões de música para adolescentes.

O nome do assistente também se muda em ⚙ (vazio = nome do aspeto).

## Mosaico Música

Um toque abre a app de música instalada: a escolhida em ⚙ ou, por esta ordem, **InterTune**
(F-Droid: YouTube Music sem anúncios, só áudio) ou YouTube Music. Nos relógios não se quer
vídeo. Sem nenhuma destas, ou com um toque longo, aparece a lista de sugestões que o leitor
da própria app toca (só áudio, o mais leve).

## Instalar

O GitHub compila o APK automaticamente em cada alteração (Actions) e publica-o
na release `latest`. Instalar com:

```
adb install -r relogio-voz.apk
```

Para testar num telemóvel que só corre 64 bits (ex.: Pixel), usar o `relogio-voz-64.apk`
da mesma release. Os relógios descarregam sempre o `relogio-voz.apk` (32 bits).

Na primeira vez a app descarrega o modelo de voz (~30 MB).

## Requisitos no relógio

- O **SherpaTTS** (F-Droid, `org.woheller69.ttsengine`) com a voz Piper **pt_PT tugão**:
  é a mesma voz das gravações, por isso as respostas soam naturais e iguais do princípio ao fim.
  A app usa-o automaticamente se estiver instalado (senão, usa a voz escolhida em
  Definições → Sistema → Idiomas → Saída de texto para voz).
- Permissão "Mostrar sobre outras apps" para o Tricky (para abrir alarmes e o browser).
- Para o Home Assistant: endereço e token de longa duração nas definições da app.
