# Política de Privacidade — Corte Rápido

**Última atualização:** 17 de dezembro de 2026  
**Desenvolvedor:** Amsi72 (`amsi72@111072.xyz`)  
**Repositório oficial:** [https://github.com/amsi72/CorteRapido](https://github.com/amsi72/CorteRapido)

## 1. Resumo

O **Corte Rápido** foi desenvolvido com foco total em privacidade. Todo o processamento de vídeos (corte, enquadramento/crop, junção, remoção de silêncios e divisão em partes) ocorre **100% localmente no seu dispositivo**.

- **Não** coletamos, armazenamos ou enviamos seus vídeos para nenhum servidor externo.
- **Não** coletamos dados pessoais, identificadores de dispositivo, localização ou histórico de uso.
- **Não** exibimos anúncios e **não** utilizamos SDKs de rastreamento, analytics ou telemetria.

## 2. Permissões utilizadas e finalidade

O aplicativo solicita apenas as permissões estritamente necessárias para o funcionamento dos recursos escolhidos por você:

- **Acesso a vídeos / armazenamento (`READ_MEDIA_VIDEO`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE` e seletor de pastas SAF):** usado exclusivamente para ler os vídeos que você seleciona e salvar os arquivos editados na pasta de destino escolhida.
- **Serviço em primeiro plano e notificações (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROCESSING`, `POST_NOTIFICATIONS`):** permite que o processamento do vídeo continue em segundo plano ou com a tela desligada, exibindo o progresso na barra de notificações.
- **Manter tela ativa (`WAKE_LOCK`):** impede que a tela desligue enquanto você assiste ou edita vídeos no aplicativo, sendo liberada automaticamente ao fechar o app ou ao concluir a exportação.
- **Sobrepor a outros aplicativos (`SYSTEM_ALERT_WINDOW`):** permissão opcional usada somente quando você ativa o modo de janela flutuante do Corte Rápido.
- **Acesso à internet (`INTERNET`):** utilizado exclusivamente quando a verificação de atualizações (manual ou automática) consulta a API pública do GitHub Releases (`api.github.com/repos/amsi72/CorteRapido/releases/latest`) para informar se há uma versão mais nova disponível.

## 3. Armazenamento de preferências

O aplicativo salva localmente no próprio aparelho (via `SharedPreferences` do Android) apenas preferências simples de uso, como a pasta de destino selecionada e a opção de verificação automática de atualizações. Esses dados nunca saem do dispositivo.

## 4. Compartilhamento com terceiros

O Corte Rápido não vende, aluga nem compartilha informações com terceiros. Caso você clique em links externos (como GitHub ou envio de e-mail de suporte), aplicam-se as políticas de privacidade desses respectivos serviços.

## 5. Código aberto e transparência

O código-fonte do Corte Rápido é público e auditável no repositório oficial no GitHub:  
[https://github.com/amsi72/CorteRapido](https://github.com/amsi72/CorteRapido)

## 6. Alterações nesta política

Esta política pode ser atualizada conforme novos recursos sejam adicionados ao aplicativo. A data da última revisão estará sempre indicada no topo deste documento.

## 7. Contato

Em caso de dúvidas, sugestões ou solicitações relacionadas à privacidade, entre em contato pelo e-mail: **amsi72@111072.xyz**.
