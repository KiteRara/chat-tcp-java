# Chat em Grupo e Compartilhamento de Arquivos via Sockets TCP

Sistema cliente-servidor em Java puro (JDK padrão, sem dependências externas) para chat em grupo em tempo real e compartilhamento de arquivos de qualquer extensão, comunicando-se exclusivamente por **Sockets TCP**, com interface gráfica em **Java Swing** e registro completo de operações no servidor (`log_servidor.txt`).

- **Vídeo de apresentação:** https://youtu.be/FN3TuIZEGXI
- **Relatório técnico:** [relatorio/main.pdf](relatorio/main.pdf)

---

## Estrutura do Projeto

```text
src/
└── br/com/chat/
    ├── protocol/
    │   ├── Command.java            # Enum com os comandos do protocolo de aplicação
    │   ├── ProtocolMessage.java    # Serialização/desserialização segura das mensagens (escape de '\', '|', '\n', '\r')
    │   ├── MessageFraming.java     # Delimitação de frames com prefixo de tamanho (4 bytes + UTF-8) e buffer de 64 KB
    │   └── FileInfo.java           # Metadados dos arquivos (nome, tamanho, autor) e formatação legível
    ├── server/
    │   ├── ServerMain.java         # Ponto de entrada do servidor (porta, pasta central, shutdown hook)
    │   ├── ChatServer.java         # Aceite de conexões, gestão de clientes, broadcast e sincronização de listas
    │   ├── ClientHandler.java      # Roteia conexões LOGIN, UPLOAD e DOWNLOAD + fila de envio por cliente
    │   ├── FileStorageManager.java # Armazenamento central, renomeação de duplicados e descarte de .part incompletos
    │   └── ServerLogger.java       # Geração sincronizada de log_servidor.txt no formato exigido
    └── client/
        ├── ClientMain.java         # Ponto de entrada do cliente GUI
        ├── ChatClient.java         # Rede TCP do cliente (canal de chat + canais dedicados de upload/download)
        ├── ClientListener.java     # Callbacks que desacoplam a rede da interface gráfica
        └── ChatWindow.java         # Interface gráfica Swing (chat, usuários, arquivos, progresso e status)
```

---

## Pré-requisitos

- **Java Development Kit (JDK) 17 ou superior** instalado e disponível no `PATH` (`java` e `javac`).
- Nenhuma biblioteca externa é necessária.

---

## Como Compilar

### Windows (PowerShell)
```powershell
New-Item -ItemType Directory -Force -Path out | Out-Null
$files = Get-ChildItem -Path src -Filter *.java -Recurse | ForEach-Object { $_.FullName }
javac -encoding UTF-8 -d out $files
```

### Linux / macOS
```bash
mkdir -p out
javac -encoding UTF-8 -d out $(find src -name "*.java")
```

---

## Como Executar

### 1. Iniciar o Servidor
```bash
java -cp out br.com.chat.server.ServerMain
```
Por padrão, o servidor:
- Escuta na porta **5000**;
- Salva os arquivos recebidos na pasta **`servidor_arquivos/`**;
- Registra todas as operações em **`log_servidor.txt`**;
- Exibe no terminal os endereços IP locais da máquina para facilitar conexões em rede.

Também é possível informar porta e pasta personalizadas:
```bash
java -cp out br.com.chat.server.ServerMain 6000 minha_pasta_arquivos
```

### 2. Iniciar o Cliente (Interface Gráfica)
Em um ou mais terminais (na mesma máquina ou em outra máquina na rede):
```bash
java -cp out br.com.chat.client.ClientMain
```
1. Informe o **IP** do servidor (`127.0.0.1` na mesma máquina, ou o IP exibido pelo servidor na rede local, ex.: `192.168.1.15`).
2. Informe a **Porta** (`5000`).
3. Escolha um **Nickname** único e clique em **Conectar** (ou pressione `Enter`).

> **Executando em duas máquinas distintas:** certifique-se de que ambas estejam na mesma rede e que o firewall da máquina do servidor permita conexões TCP de entrada na porta escolhida (padrão `5000`).

---

## Principais Decisões de Projeto

| Decisão | Opção Escolhida | Justificativa |
|---|---|---|
| **Modelo de concorrência** | Pool de threads (`Executors.newCachedThreadPool()`) no servidor + fila assíncrona (`BlockingQueue`) por cliente | Permite atender múltiplos clientes e transferências simultâneas sem que um cliente lento ou um arquivo grande bloqueie os demais. |
| **Delimitação de mensagens** | Prefixo de tamanho de 4 bytes (`DataOutputStream.writeInt`) + payload UTF-8 no formato `COMANDO\|campo1\|...` com escape | Resolve o fluxo contínuo do TCP com precisão, suporta acentos/quebras de linha/caracteres especiais e permite alternar diretamente para leitura de bytes brutos em arquivos. |
| **Canal de arquivos** | Conexão TCP separada por transferência (`UPLOAD` / `DOWNLOAD`) na mesma porta do servidor | Mantém o canal principal do chat 100% livre durante transferências de arquivos grandes (≥ 50 MB), sem necessidade de multiplexação complexa nem abrir múltiplas portas no firewall. |
| **Tamanho do buffer** | **64 KB (`65.536` bytes)** | Evita carregar arquivos inteiros em memória, reduz chamadas de sistema em comparação com buffers pequenos (1–4 KB) e proporciona atualização fluida da barra de progresso. |
| **Nomes duplicados** | **Nicknames:** recusados (`ERROR\|DUPLICATE_NICK`) com comparação case-insensitive.<br>**Arquivos:** renomeados automaticamente (`arquivo (1).ext`, `arquivo (2).ext`) | Evita confusão de identidade no chat e impede sobrescrita ou corrupção de arquivos enquanto outros clientes realizam downloads. |
| **Proteção de estruturas compartilhadas** | `ConcurrentHashMap` para clientes e metadados de arquivos, `synchronized` no logger e trava dedicada para resolução atômica de nomes de arquivos | Garante consistência entre threads sem gerar gargalos desnecessários. |
| **Transferência interrompida** | Escrita em arquivo temporário `.part` (tanto no servidor quanto no cliente) e `Files.move` somente ao receber 100% dos bytes esperados | Em caso de queda abrupta do cliente ou do servidor, o arquivo `.part` é removido imediatamente no bloco `finally` e nunca aparece corrompido na lista. |

---

## Comandos do Protocolo

| Comando | Sentido | Campos | Resposta / Efeito |
|---|---|---|---|
| `LOGIN` | C→S | `nickname` | `OK` ou `ERROR` (`DUPLICATE_NICK` / `INVALID_NICK`) |
| `MSG` | C→S | `texto` | `BROADCAST` a todos os clientes |
| `BROADCAST` | S→C | `remetente`, `HH:mm:ss`, `texto` | Exibido no chat (inclui avisos de `SISTEMA`) |
| `USERS` | S→C | `nick1`, `nick2`, ... | Atualiza lista de usuários conectados em tempo real |
| `UPLOAD` | C→S | `nickname`, `nome`, `tamanhoBytes` + bytes brutos | `OK\|nomeFinal\|tamanho` ou `ERROR`; dispara `NEW_FILE` e `FILE_LIST` |
| `NEW_FILE` | S→C | `nome`, `tamanhoBytes`, `autor` | Exibe aviso destacado de novo arquivo no chat |
| `FILE_LIST` | S→C | triplas `(nome, tamanhoBytes, autor)` | Atualiza tabela de arquivos disponíveis no servidor |
| `DOWNLOAD` | C→S | `nickname`, `nome` | `OK\|nome\|tamanho` + bytes brutos, ou `ERROR\|FILE_NOT_FOUND` |
| `LOGOUT` | C→S | *(vazio)* | Encerra sessão, avisa saída e envia `USERS` atualizado |
| `ERROR` | ambos | `codigo`, `mensagem` | Informa erro sem travar cliente ou servidor |
