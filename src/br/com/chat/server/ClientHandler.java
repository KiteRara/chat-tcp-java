package br.com.chat.server;

import br.com.chat.protocol.Command;
import br.com.chat.protocol.FileInfo;
import br.com.chat.protocol.MessageFraming;
import br.com.chat.protocol.ProtocolMessage;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Atende uma conexão TCP recebida pelo servidor.
 *
 * O primeiro comando define o papel da conexão:
 * - LOGIN: mantém o canal persistente de chat (com fila de envio dedicada para não travar outros clientes).
 * - UPLOAD: recebe os blocos de um arquivo em conexão separada, mantendo o chat livre.
 * - DOWNLOAD: envia os blocos de um arquivo solicitado em conexão separada.
 */
public class ClientHandler implements Runnable {
    private static final int HANDSHAKE_TIMEOUT_MS = 15_000;
    private static final int TRANSFER_TIMEOUT_MS = 60_000;
    private static final int OUTBOUND_QUEUE_CAPACITY = 500;

    private final Socket socket;
    private final ChatServer server;
    private final String endpoint;
    private final BlockingQueue<ProtocolMessage> outboundQueue = new LinkedBlockingQueue<>(OUTBOUND_QUEUE_CAPACITY);

    private volatile String nickname;
    private volatile boolean active = true;
    private DataInputStream in;
    private DataOutputStream out;
    private Future<?> writerTask;

    public ClientHandler(Socket socket, ChatServer server) {
        this.socket = socket;
        this.server = server;
        this.endpoint = socket.getInetAddress().getHostAddress() + ":" + socket.getPort();
    }

    @Override
    public void run() {
        try {
            in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

            socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            ProtocolMessage initial = MessageFraming.readMessage(in);
            socket.setSoTimeout(0);

            switch (initial.getCommand()) {
                case LOGIN -> handleChatSession(initial);
                case UPLOAD -> handleUpload(initial);
                case DOWNLOAD -> handleDownload(initial);
                default -> {
                    sendDirect(new ProtocolMessage(Command.ERROR, "INVALID_HANDSHAKE",
                            "Comando inicial inválido: " + initial.getCommand()));
                    server.getLogger().log(endpoint, "-", "CONEXAO", "ERRO",
                            "Comando inicial inesperado: " + initial.getCommand());
                }
            }
        } catch (EOFException e) {
            if (nickname == null) {
                server.getLogger().log(endpoint, "-", "CONEXAO", "ERRO",
                        "Conexão encerrada antes de concluir o handshake");
            }
        } catch (IOException | IllegalArgumentException e) {
            if (active && nickname == null) {
                server.getLogger().log(endpoint, "-", "CONEXAO", "ERRO",
                        "Erro na conexão inicial: " + e.getMessage());
            }
        } finally {
            closeResources();
        }
    }

    private void handleChatSession(ProtocolMessage loginMessage) throws IOException {
        String requestedNick = loginMessage.getField(0).trim();
        String validationError = server.registerClient(requestedNick, this);

        if (validationError != null) {
            String errorCode = validationError.contains("já está em uso") ? "DUPLICATE_NICK" : "INVALID_NICK";
            sendDirect(new ProtocolMessage(Command.ERROR, errorCode, validationError));
            server.getLogger().log(endpoint, requestedNick, "LOGIN", "ERRO", validationError);
            return;
        }

        this.nickname = requestedNick;
        sendDirect(new ProtocolMessage(Command.OK, "Conectado como " + nickname));
        server.getLogger().log(endpoint, nickname, "LOGIN", "OK", "Cliente conectado ao chat");

        // Inicia a thread de escrita dedicada deste cliente antes de anunciar sua entrada
        startWriterLoop();

        server.broadcastSystemMessage(nickname + " entrou no chat.");
        server.broadcastUsersList();
        server.sendFileListTo(this);

        String disconnectReason = "Desconexão abrupta";
        try {
            while (active) {
                ProtocolMessage msg = MessageFraming.readMessage(in);
                switch (msg.getCommand()) {
                    case MSG -> {
                        String text = msg.getField(0);
                        if (text != null && !text.isBlank()) {
                            server.getLogger().log(endpoint, nickname, "MENSAGEM", "OK",
                                    "Mensagem enviada (" + text.length() + " caracteres): " + preview(text));
                            server.broadcastChatMessage(nickname, text);
                        }
                    }
                    case LOGOUT -> {
                        disconnectReason = "Logout solicitado pelo cliente";
                        active = false;
                    }
                    default -> {
                        enqueueMessage(new ProtocolMessage(Command.ERROR, "UNSUPPORTED_COMMAND",
                                "Comando não suportado no canal de chat: " + msg.getCommand()));
                        server.getLogger().log(endpoint, nickname, "COMANDO", "ERRO",
                                "Comando não suportado: " + msg.getCommand());
                    }
                }
            }
        } catch (EOFException e) {
            disconnectReason = "Conexão encerrada abruptamente pelo cliente";
        } catch (IOException e) {
            if (active) {
                disconnectReason = "Perda de conexão (" + e.getMessage() + ")";
            }
        } finally {
            active = false;
            server.unregisterClient(this, disconnectReason);
        }
    }

    private void handleUpload(ProtocolMessage uploadMessage) {
        String author = uploadMessage.getField(0).trim();
        String fileName = uploadMessage.getField(1);
        String sizeRaw = uploadMessage.getField(2);

        if (author.isEmpty() || !server.isNicknameConnected(author)) {
            sendDirectQuietly(new ProtocolMessage(Command.ERROR, "NOT_AUTHENTICATED",
                    "Usuário não está conectado para enviar arquivos."));
            server.getLogger().log(endpoint, author, "UPLOAD", "ERRO",
                    "Tentativa de upload sem sessão ativa");
            return;
        }

        long fileSize;
        try {
            fileSize = Long.parseLong(sizeRaw);
        } catch (NumberFormatException e) {
            sendDirectQuietly(new ProtocolMessage(Command.ERROR, "INVALID_SIZE",
                    "Tamanho de arquivo inválido."));
            server.getLogger().log(endpoint, author, "UPLOAD", "ERRO",
                    "Tamanho inválido informado para " + fileName + ": " + sizeRaw);
            return;
        }

        try {
            socket.setSoTimeout(TRANSFER_TIMEOUT_MS);
            FileInfo saved = server.getFileStorage().receiveFile(in, fileName, fileSize, author);
            sendDirect(new ProtocolMessage(Command.OK, saved.getName(), String.valueOf(saved.getSizeBytes())));
            server.getLogger().log(endpoint, author, "UPLOAD", "OK",
                    saved.getName() + " (" + saved.getFormattedSize() + ")");
            server.notifyNewFile(saved);
        } catch (IOException e) {
            server.getLogger().log(endpoint, author, "UPLOAD", "ERRO",
                    "Upload interrompido de '" + fileName + "'; arquivo parcial descartado (" + e.getMessage() + ")");
            sendDirectQuietly(new ProtocolMessage(Command.ERROR, "UPLOAD_FAILED",
                    "Falha no upload: " + e.getMessage()));
        }
    }

    private void handleDownload(ProtocolMessage downloadMessage) {
        String requester = downloadMessage.getField(0).trim();
        String fileName = downloadMessage.getField(1);

        if (requester.isEmpty() || !server.isNicknameConnected(requester)) {
            sendDirectQuietly(new ProtocolMessage(Command.ERROR, "NOT_AUTHENTICATED",
                    "Usuário não está conectado para baixar arquivos."));
            server.getLogger().log(endpoint, requester, "DOWNLOAD", "ERRO",
                    "Tentativa de download sem sessão ativa");
            return;
        }

        Path filePath = server.getFileStorage().getFilePath(fileName);
        FileInfo info = server.getFileStorage().getFileInfo(fileName);
        if (filePath == null || info == null) {
            sendDirectQuietly(new ProtocolMessage(Command.ERROR, "FILE_NOT_FOUND",
                    "Arquivo '" + fileName + "' não encontrado no servidor."));
            server.getLogger().log(endpoint, requester, "DOWNLOAD", "ERRO",
                    "Arquivo inexistente solicitado: " + fileName);
            return;
        }

        try {
            long actualSize = Files.size(filePath);
            sendDirect(new ProtocolMessage(Command.OK, info.getName(), String.valueOf(actualSize)));

            byte[] buffer = new byte[MessageFraming.FILE_BUFFER_SIZE];
            try (InputStream fileIn = Files.newInputStream(filePath)) {
                int read;
                while ((read = fileIn.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                out.flush();
            }

            server.getLogger().log(endpoint, requester, "DOWNLOAD", "OK",
                    info.getName() + " (" + FileInfo.formatSize(actualSize) + ")");
        } catch (IOException e) {
            server.getLogger().log(endpoint, requester, "DOWNLOAD", "ERRO",
                    "Download interrompido de '" + fileName + "' (" + e.getMessage() + ")");
        }
    }

    private void startWriterLoop() {
        writerTask = server.getExecutor().submit(() -> {
            try {
                while (active || !outboundQueue.isEmpty()) {
                    ProtocolMessage msg = outboundQueue.take();
                    MessageFraming.writeMessage(out, msg);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                if (active) {
                    active = false;
                    closeSocketQuietly();
                }
            }
        });
    }

    /**
     * Enfileira mensagem para envio assíncrono a este cliente sem bloquear o broadcast geral.
     */
    public void enqueueMessage(ProtocolMessage message) {
        if (!active) {
            return;
        }
        if (!outboundQueue.offer(message)) {
            server.getLogger().log(endpoint, nickname, "ENVIO", "ERRO",
                    "Cliente muito lento (fila cheia); desconectando para preservar o servidor");
            disconnectSilently();
        }
    }

    public void disconnectSilently() {
        active = false;
        if (writerTask != null) {
            writerTask.cancel(true);
        }
        closeSocketQuietly();
    }

    private void sendDirect(ProtocolMessage message) throws IOException {
        MessageFraming.writeMessage(out, message);
    }

    private void sendDirectQuietly(ProtocolMessage message) {
        try {
            if (out != null) {
                MessageFraming.writeMessage(out, message);
            }
        } catch (IOException ignored) {
        }
    }

    private void closeResources() {
        active = false;
        if (writerTask != null) {
            writerTask.cancel(true);
        }
        closeSocketQuietly();
    }

    private void closeSocketQuietly() {
        try {
            if (!socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
    }

    private String preview(String text) {
        String clean = text.replace('\n', ' ').replace('\r', ' ');
        return clean.length() <= 60 ? clean : clean.substring(0, 57) + "...";
    }

    public String getNickname() {
        return nickname;
    }

    public String getEndpoint() {
        return endpoint;
    }
}
