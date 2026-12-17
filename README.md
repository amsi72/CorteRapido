# Corte Rápido

Aplicativo Android gratuito, offline e sem anúncios para edição rápida de vídeos, construído com **Kotlin** e **Jetpack Media3 (Transformer + ExoPlayer)**.

## Recursos

- **Corte visual e em tempo real:** barra de linha do tempo com alças arrastáveis, marcação de início e fim durante o Play (inclusive em tela cheia) e digitação de tempo exato (`min:seg:frame`).
- **Player avançado:** controle de velocidade em câmera lenta (**0,5x**, **0,75x**), normal (**1x**) e acelerado (**1,5x**, **2x**, **2,5x**, **3x**), com modo **Tela Cheia**.
- **Crop (enquadramento) independente:** recorte a área visual do vídeo sem precisar cortar o tempo, com seleção manual sobre a prévia ou formatos predefinidos (**16:9**, **9:16**, **1:1**, **4:5**, **4:3**, **3:4**).
- **Junção de vídeos com ordenação e prévia:** defina a sequência exata (`1º`, `2º`, `3º`…), assista antes de exportar e gere um único `.mp4`.
- **Corte automático de silêncios:** analisa o áudio e remove pausas silenciosas automaticamente.
- **Divisão em partes (Split):** fatie vídeos em **10s, 15s, 20s, 30s, 45s, 60s, 90s** ou tempo personalizado em **segundos ou minutos**.
- **Pasta de salvamento personalizável:** escolha diretamente em qual pasta do dispositivo os vídeos gerados serão disponibilizados.
- **Atualização direta:** assinatura fixa integrada para instalar novas versões por cima da anterior sem desinstalar.
- **100% livre e privado:** sem anúncios, sem rastreadores e com processamento local. Veja nossa [Política de Privacidade](PRIVACY.md).

## Requisitos

- Android 8.0 (Oreo) / API 26 ou superior.
- JDK 17 e Gradle 8.11.1 para compilação local.

## Build

```bash
gradle :app:assembleRelease
```

O APK assinado será gerado em `app/build/outputs/apk/release/`.

## Contato

- **GitHub:** [github.com/amsi72/CorteRapido](https://github.com/amsi72/CorteRapido)
- **E-mail:** amsi72@111072.xyz

## Licença

Licenciado sob a licença **MIT**. Veja `LICENSE` para mais detalhes.

© 2026 Amsi72. Todos os direitos reservados.
