# Corte Rápido

Aplicativo Android gratuito, offline e sem anúncios para edição rápida de vídeos, construído com **Kotlin** e **Jetpack Media3 (Transformer + ExoPlayer)**.

## Recursos

- **Corte de vídeo:** recorte preciso de qualquer trecho com tempos inicial e final definidos pelo usuário.
- **Junção de vídeos com prévia:** combine múltiplos vídeos em um único `.mp4` e assista à sequência completa no player embutido antes de exportar.
- **Crop (enquadramento):** escolha formatos predefinidos (**Horizontal 16:9**, **Vertical 9:16**, **Quadrado 1:1**, **Retrato 4:5**, **Clássico 4:3**, **Vertical 3:4**) ou utilize o **ajuste livre** por margens percentuais.
- **Corte automático de silêncios:** analisa a faixa de áudio do vídeo, detecta pausas silenciosas e gera automaticamente uma versão contínua apenas com os trechos com som.
- **Divisão em partes (Split):** fatie um vídeo automaticamente em segmentos de **10s, 15s, 20s, 30s, 45s, 60s, 90s** ou com **duração personalizada**.
- **Atualização direta:** assinatura fixa integrada ao projeto para que novas versões sejam instaladas por cima da anterior, sem necessidade de desinstalar o app.
- **100% livre e privado:** sem anúncios, sem rastreadores, sem limites de conversão, sem assinatura e com processamento inteiramente local.
- **Tela Sobre integrada:** acesso rápido ao repositório GitHub, envio de sugestões/erros, política de privacidade, histórico de versões e verificação de atualizações.

## Requisitos

- Android 8.0 (Oreo) / API 26 ou superior.
- JDK 17 e Gradle 8.11.1 para compilação local.

## Build

Para gerar o APK de release localmente:

```bash
gradle :app:assembleRelease
```

O APK assinado será gerado em `app/build/outputs/apk/release/`.

## CI/CD

O workflow `.github/workflows/build-release.yml` (**Build Corte Rapido APK**) compila e assina o APK automaticamente em pushes para `main`, Pull Requests e execuções manuais (`workflow_dispatch`), disponibilizando o arquivo como artifact (`corte-rapido-apk`) para download e publicação manual na aba **Releases**.

## Contato

- **GitHub:** [github.com/amsi72/corte-rapido](https://github.com/amsi72/corte-rapido)
- **E-mail:** amsi72@111072.xyz

## Licença

Licenciado sob a licença **MIT**. Veja `LICENSE` para mais detalhes.

© 2026 Amsi72. Todos os direitos reservados.
