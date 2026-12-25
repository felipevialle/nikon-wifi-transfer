# DSLR Sync

App Android de código aberto para baixar fotos e vídeos de câmeras DSLR pelo Wi-Fi da própria câmera.
Feito e testado em protocolo para a **Nikon D5300**; deve funcionar com outras câmeras que falam PTP/IP
(Nikon com Wi-Fi embutido ou adaptador WU-1a/WU-1b e, em princípio, outras marcas com PTP/IP).

> Nasceu como substituto do qDslrDashboard, que não recebe mais atualizações, focado em uma única tarefa:
> escolher arquivos no cartão e trazê-los para o celular, sem precisar ficar com o app aberto.

## O que ele faz

- **Conecta no Wi-Fi da câmera** pelo próprio app (diálogo do Android), sem perder os dados móveis.
- **Mostra as miniaturas** de fotos (JPG e RAW/NEF) e vídeos (MOV), agrupadas por dia, com filtros.
- **Seleção múltipla**: toque para marcar, "Selecionar dia", "Selecionar todos" ou "Só os não baixados".
- **Download em segundo plano**: continua com a tela bloqueada, com o app fechado e enquanto você usa
  outros apps. O progresso fica numa notificação com botão Cancelar.
- **Retoma após quedas**: se o Wi-Fi oscilar, reconecta e continua o arquivo de onde parou.
- Marca o que **já foi baixado** e salva na galeria: fotos em `Imagens/DslrSync`, vídeos em `Filmes/DslrSync`.

## Requisitos

- Android 10 (API 29) ou mais novo.
- Câmera com Wi-Fi PTP/IP (Nikon D5300, D3300 + WU-1a, D750, D7200, etc.).

## Como usar

1. Na câmera: **MENU → Configuração (ícone de chave) → Wi-Fi → Conexão de rede → Ativar**.
2. Abra o DSLR Sync e toque em **Conectar à câmera**. O Android mostra as redes cujo nome começa com
   `D5300`; escolha a da câmera (o prefixo pode ser alterado na tela inicial).
   - Se a rede da câmera tiver senha, preencha o campo de senha.
   - Alternativa: conecte pelo Wi-Fi do Android e toque em **Já conectei pelo Wi-Fi do Android**.
3. Marque as fotos/vídeos e toque em **Baixar**. Pode bloquear a tela.

### Dicas para downloads longos

- Use a bateria da câmera carregada: o Wi-Fi consome bastante.
- Na câmera, aumente o **Temporizador de desligamento automático** (Configuração → Temporizadores).
- Em celulares que fecham apps em segundo plano (Samsung, Xiaomi, Motorola…), toque em **Liberar** no
  cartão "Downloads longos com a tela bloqueada" para tirar o app da otimização de bateria.
- Feche outros apps que estejam conectados à câmera (WMU, SnapBridge, qDslrDashboard): a câmera aceita
  um cliente por vez.

## Instalação

### Baixar o APK (mais fácil)

1. No celular, abra a página de [Releases](https://github.com/felipevialle/nikon-wifi-transfer/releases/latest)
   e baixe o arquivo `.apk`.
2. Toque no arquivo baixado e permita a instalação de "fontes desconhecidas" quando o Android pedir.

O app não está na Play Store. Os APKs das releases são assinados sempre com a mesma chave, então as
próximas versões instalam por cima da anterior.

### Compilar a partir do código

```bash
git clone https://github.com/felipevialle/nikon-wifi-transfer.git
```

#### Android Studio

Abra a pasta do projeto no Android Studio (versão recente), espere o Gradle sincronizar e use **Run**.

#### Linha de comando

Requer JDK 17+ e o Android SDK (com `ANDROID_HOME` definido ou um `local.properties` com `sdk.dir=...`).

```bash
./gradlew :app:assembleDebug
```

O APK fica em `app/build/outputs/apk/debug/app-debug.apk`. Para instalar com o celular no USB (depuração ativada):

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

#### APK de release assinado

O build de release lê a chave de assinatura de um `keystore.properties` na raiz do projeto (fora do git):

```properties
storeFile=/caminho/para/release.jks
storePassword=...
keyAlias=release
keyPassword=...
```

ou das variáveis de ambiente `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` e
`RELEASE_KEY_PASSWORD`. Sem elas, `./gradlew :app:assembleRelease` gera um APK sem assinatura.

### Testes

```bash
./gradlew :ptpip:test :app:testDebugUnitTest
```

Os testes do protocolo usam uma câmera PTP/IP simulada (`FakePtpIpCamera`) que reproduz o handshake,
a sessão, a listagem, as miniaturas e o download em blocos.

## Como funciona

A câmera cria um ponto de acesso Wi-Fi e expõe o protocolo **PTP/IP** (CIPA DC-005) na porta TCP 15740
do endereço `192.168.1.1` (o app detecta o IP automaticamente pelo DHCP da rede).

```
celular ──Wi-Fi──▶ câmera (192.168.1.1:15740)
   canal de comando: OpenSession, GetObjectHandles, GetObjectInfo, GetThumb, GetPartialObject
   canal de eventos: eventos da câmera e "probes" de keep-alive
```

- **Rede sem internet**: o app registra um `NetworkRequest` para o Wi-Fi da câmera e abre os sockets com
  `Network.socketFactory`. Assim o Android não troca para os dados móveis nem derruba a conexão por
  "falta de internet".
- **Segundo plano**: os downloads rodam num *foreground service* do tipo `connectedDevice`, com wake lock
  parcial e Wi-Fi lock. O serviço mantém o processo vivo e, com ele, o pedido de rede da câmera.
- **Download em blocos de 1 MB** (`GetPartialObject`): permite progresso, retomada após quedas e intercalar
  pedidos de miniatura com o download. Se a câmera não suportar, usa `GetObject` (arquivo inteiro).
- **Galeria**: grava via `MediaStore` (sem permissão de armazenamento), com o arquivo pendente até terminar.

### Estrutura

```
ptpip/   Biblioteca Kotlin pura (sem Android) do protocolo PTP/IP + testes com câmera simulada
app/     App Android (Jetpack Compose)
  wifi/      Conexão ao Wi-Fi da câmera (WifiNetworkSpecifier / rede atual)
  camera/    Sessão com a câmera, listagem, miniaturas e cache
  download/  Fila, serviço em primeiro plano, notificações e gravação na galeria
  ui/        Telas de conexão e galeria
```

## Solução de problemas

| Sintoma | O que verificar |
|---|---|
| "Wi-Fi da câmera não encontrado" | Wi-Fi da câmera ativado? O nome da rede começa com o prefixo configurado? Em alguns aparelhos a busca de redes exige a localização ligada. |
| "A câmera não respondeu em 192.168.1.1" | O celular está na rede da câmera? Tente informar o IP em *Opções avançadas*. |
| "A câmera recusou a conexão" | Outro app conectado à câmera. Feche-o, desligue e religue o Wi-Fi da câmera. |
| Download para com a tela bloqueada | Libere o app da otimização de bateria; aumente o desligamento automático da câmera. |

Para depurar o protocolo a partir de um computador conectado ao Wi-Fi da câmera, o
[gphoto2](http://www.gphoto.org/) ajuda a confirmar que a câmera responde:
`gphoto2 --port ptpip:192.168.1.1 --list-files`.

## Limitações conhecidas

- Testado contra o simulador de PTP/IP; a validação com a câmera real é feita pelos usuários (relatos são bem-vindos nas *issues*).
- Se o sistema encerrar o processo à força, a fila em andamento é perdida (os arquivos já concluídos ficam salvos).
- Arquivos com mais de 4 GB não são suportados (limite do `GetPartialObject` de 32 bits; a D5300 grava até 4 GB por vídeo).

## Contribuindo

Issues e pull requests são bem-vindos. Ao relatar um problema, informe o modelo da câmera, a versão do
Android e a mensagem exibida pelo app.

## Licença

Distribuído sob a licença MIT. Veja [LICENSE](LICENSE).

Nikon e D5300 são marcas da Nikon Corporation. Este projeto não é afiliado à Nikon.
