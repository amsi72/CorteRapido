# Política de Privacidade — Corte Rápido

**Última atualização:** 17 de dezembro de 2026  
**Desenvolvedor:** Amsi72  
**Repositório oficial:** [https://github.com/amsi72/CorteRapido](https://github.com/amsi72/CorteRapido)  
**Contato:** amsi72@111072.xyz

---

## 1. Compromisso com a Privacidade

O **Corte Rápido** foi desenvolvido como um aplicativo gratuito, de código aberto, sem anúncios e focado em privacidade. Todo o processamento de vídeos (cortes, enquadramento/crop, junção, remoção automática de silêncios e divisão em partes) acontece **100% localmente no seu dispositivo**.

## 2. Dados Coletados

**Nós não coletamos, armazenamos, compartilhamos ou vendemos nenhum dado pessoal.**

- Nenhum vídeo, áudio, imagem ou metadado de mídia é enviado para servidores externos.
- O aplicativo não utiliza SDKs de publicidade (como AdMob), rastreadores, telemetria, analytics ou serviços de terceiros (como Firebase).
- Não exigimos criação de conta, login ou cadastro.

## 3. Permissões Utilizadas

O aplicativo solicita apenas as permissões estritamente necessárias para o seu funcionamento:

- **Acesso a vídeos/arquivos (`READ_MEDIA_VIDEO` / SAF):** utilizado exclusivamente para abrir os vídeos que você escolhe editar e salvar os arquivos gerados na pasta de destino definida por você.
- **Internet (`INTERNET`):** utilizada exclusivamente para verificar se há novas versões disponíveis na API pública do **GitHub Releases** (`api.github.com/repos/amsi72/CorteRapido/releases/latest`), quando a verificação automática está ativada ou quando você aciona manualmente *"Verificar atualização"*.
- **Notificações / Serviço em primeiro plano (`FOREGROUND_SERVICE_MEDIA_PROCESSING` / `POST_NOTIFICATIONS`):** reservados para manter operações de processamento de mídia estáveis no Android.

## 4. Armazenamento Local

As preferências simples do aplicativo (como a opção de verificação automática de atualizações e a pasta de destino escolhida) são salvas apenas localmente no próprio aparelho via `SharedPreferences` e podem ser apagadas a qualquer momento ao limpar os dados ou desinstalar o aplicativo.

## 5. Código Aberto e Transparência

O código-fonte do **Corte Rápido** está disponível publicamente em [github.com/amsi72/CorteRapido](https://github.com/amsi72/CorteRapido), permitindo que qualquer pessoa audite o comportamento do aplicativo.

## 6. Alterações nesta Política

Eventuais atualizações desta Política de Privacidade serão publicadas diretamente neste arquivo no repositório oficial do projeto.

## 7. Contato

Em caso de dúvidas, sugestões ou solicitações relacionadas à privacidade, entre em contato pelo e-mail: **amsi72@111072.xyz**.

---

© 2026 Amsi72. Todos os direitos reservados.
