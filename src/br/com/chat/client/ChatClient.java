package br.com.chat.client;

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
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Camada de comunicação TCP do cliente.
 *
 * Mantém uma conexão persistente para o chat (mensagens, usuários e avisos) e abre
 * conexões TCP separadas sob demanda para cada upload ou download, garantindo que
 * o chat continue totalmente responsivo durante transferências de arquivos grandes.
 */
public class ChatClient {
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int HANDSHAKE_TIMEOUT_MS = 10_000;

    private final ClientListener listener;
    private final ExecutorService transferExecutor = Executors.newCachedThreadPool();
    private final Set<Socket> activeTransferSockets = ConcurrentHashMap.newKeySet();
    private final Object sendLock = new Object();

    private volatile boolean connected;
    private volatile boolean manualDisconnect;

    private String host;
    private int port;
    private String nickname;

    private Socket chatSocket;
    private DataInputStream chatIn;
    private DataOutputStream chatOut;

    public ChatClient(ClientListener listener) {
        this.listener = listener;
    }

    /**
     * Realiza a conexão e o handshake LOGIN em uma thread separada para não travar a interface.
     */
    public void connect(String host, int port, String nickname) {
        String cleanHost = host == null ? "" : host.trim();
        String cleanNick = nickname == null ? "" : nickname.trim();

        if (cleanHost.isEmpty()) {
            listener.onConnectionError("IP inválido", "Informe o endereço IP ou hostname do servidor.");
            return;
        }
        if (port < 1 || port > 65535) {
            listener.onConnectionError("Porta inválida", "A porta deve estar entre 1 e 65535.");
            return;
        }
        if (cleanNick.isEmpty()) {
            listener.onConnectionError("Nickname inválido", "Informe um nickname para entrar no chat.");
            return;
        }

        Thread connectThread = new Thread(() -> {
            Socket socket = null;
            try {
                manualDisconnect = false;
                socket = new Socket();
                socket.connect(new InetSocketAddress(cleanHost, port), CONNECT_TIMEOUT_MS);
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);

                DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

                MessageFraming.writeMessage(out, new ProtocolMessage(Command.LOGIN, cleanNick));
                ProtocolMessage response = MessageFraming.readMessage(in);

                if (response.getCommand() == Command.OK) {
                    socket.setSoTimeout(0);
                    this.host = cleanHost;
                    this.port = port;
                    this.nickname = cleanNick;
                    this.chatSocket = socket;
                    this.chatIn = in;
                    this.chatOut = out;
                    this.connected = true;

                    listener.onConnected(cleanNick, cleanHost, port);
                    startReceiverThread();
                } else if (response.getCommand() == Command.ERROR) {
                    closeQuietly(socket);
                    String code = response.getField(0);
                    String msg = response.getField(1);
                    String title = "DUPLICATE_NICK".equals(code) ? "Nickname em uso" : "Falha no login";
                    listener.onConnectionError(title, msg);
                } else {
                    closeQuietly(socket);
                    listener.onConnectionError("Resposta inválida",
                            "O servidor retornou uma resposta inesperada durante o login.");
                }
            } catch (ConnectException | SocketTimeoutException e) {
                closeQuietly(socket);
                listener.onConnectionError("Servidor indisponível",
                        "Não foi possível conectar a " + cleanHost + ":" + port +
                                ". Verifique se o servidor está em execução e acessível na rede.");
            } catch (UnknownHostException e) {
                closeQuietly(socket);
                listener.onConnectionError("Endereço desconhecido",
                        "Não foi possível resolver o endereço: " + cleanHost);
            } catch (IOException e) {
                closeQuietly(socket);
                listener.onConnectionError("Erro de conexão",
                        "Erro ao conectar ao servidor: " + e.getMessage());
            }
        }, "chat-connector");
        connectThread.setDaemon(true);
        connectThread.start();
    }

    /**
     * Envia uma mensagem de texto pelo canal principal do chat.
     */
    public void sendChatMessage(String text) {
        if (!connected || text == null || text.isBlank()) {
            return;
        }
        transferExecutor.submit(() -> {
            try {
                synchronized (sendLock) {
                    if (connected && chatOut != null) {
                        MessageFraming.writeMessage(chatOut, new ProtocolMessage(Command.MSG, text));
                    }
                }
            } catch (IOException e) {
                handleUnexpectedDisconnect("Erro ao enviar mensagem: " + e.getMessage());
            }
        });
    }

    /**
     * Envia um arquivo em blocos de 64 KB utilizando uma conexão TCP dedicada.
     */
    public void uploadFile(Path localFile) {
        if (!connected) {
            listener.onTransferError("Upload", localFile.getFileName().toString(),
                    "Conecte-se ao servidor antes de enviar arquivos.");
            return;
        }

        final String fileName = localFile.getFileName().toString();
        final String targetHost = this.host;
        final int targetPort = this.port;
        final String senderNick = this.nickname;

        transferExecutor.submit(() -> {
            Socket transferSocket = null;
            try {
                if (!Files.isRegularFile(localFile) || !Files.isReadable(localFile)) {
                    listener.onTransferError("Upload", fileName, "Arquivo local não encontrado ou sem permissão de leitura.");
                    return;
                }

                long fileSize = Files.size(localFile);
                listener.onTransferStarted("Upload", fileName, fileSize);

                transferSocket = new Socket();
                transferSocket.connect(new InetSocketAddress(targetHost, targetPort), CONNECT_TIMEOUT_MS);
                activeTransferSockets.add(transferSocket);

                DataInputStream in = new DataInputStream(new BufferedInputStream(transferSocket.getInputStream()));
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(transferSocket.getOutputStream()));

                // Envia cabeçalho com nome e tamanho exato antes dos bytes do arquivo
                MessageFraming.writeMessage(out, new ProtocolMessage(
                        Command.UPLOAD, senderNick, fileName, String.valueOf(fileSize)));

                byte[] buffer = new byte[MessageFraming.FILE_BUFFER_SIZE];
                long sent = 0;
                try (InputStream fileIn = Files.newInputStream(localFile)) {
                    int read;
                    while ((read = fileIn.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                        sent += read;
                        listener.onTransferProgress("Upload", fileName, sent, fileSize);
                    }
                    out.flush();
                }

                ProtocolMessage response = MessageFraming.readMessage(in);
                if (response.getCommand() == Command.OK) {
                    String finalName = response.getField(0);
                    listener.onUploadCompleted(finalName, fileSize);
                } else if (response.getCommand() == Command.ERROR) {
                    listener.onTransferError("Upload", fileName, response.getField(1));
                } else {
                    listener.onTransferError("Upload", fileName, "Resposta inesperada do servidor ao concluir upload.");
                }
            } catch (IOException e) {
                listener.onTransferError("Upload", fileName,
                        "Falha durante o envio (" + e.getMessage() + "). O servidor descartará o arquivo parcial.");
            } finally {
                if (transferSocket != null) {
                    activeTransferSockets.remove(transferSocket);
                    closeQuietly(transferSocket);
                }
            }
        });
    }

    /**
     * Baixa um arquivo do servidor em blocos de 64 KB via conexão TCP dedicada.
     * Salva em arquivo temporário ".part" e só move para o destino final após receber 100% dos bytes.
     */
    public void downloadFile(String fileName, Path destinationFile) {
        if (!connected) {
            listener.onTransferError("Download", fileName, "Conecte-se ao servidor antes de baixar arquivos.");
            return;
        }

        final String targetHost = this.host;
        final int targetPort = this.port;
        final String requesterNick = this.nickname;

        transferExecutor.submit(() -> {
            Socket transferSocket = null;
            Path tempFile = null;
            boolean completed = false;
            try {
                transferSocket = new Socket();
                transferSocket.connect(new InetSocketAddress(targetHost, targetPort), CONNECT_TIMEOUT_MS);
                activeTransferSockets.add(transferSocket);

                DataInputStream in = new DataInputStream(new BufferedInputStream(transferSocket.getInputStream()));
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(transferSocket.getOutputStream()));

                MessageFraming.writeMessage(out, new ProtocolMessage(Command.DOWNLOAD, requesterNick, fileName));
                ProtocolMessage response = MessageFraming.readMessage(in);

                if (response.getCommand() == Command.ERROR) {
                    listener.onTransferError("Download", fileName, response.getField(1));
                    return;
                }
                if (response.getCommand() != Command.OK) {
                    listener.onTransferError("Download", fileName, "Resposta inesperada do servidor.");
                    return;
                }

                long fileSize = Long.parseLong(response.getField(1));
                listener.onTransferStarted("Download", fileName, fileSize);

                Path parentDir = destinationFile.toAbsolutePath().getParent();
                if (parentDir != null) {
                    Files.createDirectories(parentDir);
                }
                tempFile = (parentDir != null ? parentDir : Path.of("."))
                        .resolve(".download-" + UUID.randomUUID() + ".part");

                byte[] buffer = new byte[MessageFraming.FILE_BUFFER_SIZE];
                long received = 0;
                try (OutputStream fileOut = Files.newOutputStream(tempFile)) {
                    while (received < fileSize) {
                        int toRead = (int) Math.min(buffer.length, fileSize - received);
                        MessageFraming.readExactChunk(in, buffer, toRead);
                        fileOut.write(buffer, 0, toRead);
                        received += toRead;
                        listener.onTransferProgress("Download", fileName, received, fileSize);
                    }
                    fileOut.flush();
                }

                Files.move(tempFile, destinationFile, StandardCopyOption.REPLACE_EXISTING);
                completed = true;
                listener.onDownloadCompleted(fileName, destinationFile, fileSize);
            } catch (IOException | NumberFormatException e) {
                listener.onTransferError("Download", fileName,
                        "Download interrompido (" + e.getMessage() + "). Arquivo parcial descartado.");
            } finally {
                if (!completed && tempFile != null) {
                    try {
                        Files.deleteIfExists(tempFile);
                    } catch (IOException ignored) {
                    }
                }
                if (transferSocket != null) {
                    activeTransferSockets.remove(transferSocket);
                    closeQuietly(transferSocket);
                }
            }
        });
    }

    /**
     * Encerra a sessão enviando LOGOUT ao servidor e fechando os sockets abertos.
     */
    public void disconnect() {
        manualDisconnect = true;
        boolean wasConnected = connected;
        connected = false;

        if (wasConnected && chatOut != null) {
            try {
                synchronized (sendLock) {
                    MessageFraming.writeMessage(chatOut, new ProtocolMessage(Command.LOGOUT));
                }
            } catch (IOException ignored) {
            }
        }

        closeAllSockets();
        if (wasConnected) {
            listener.onDisconnected("Desconectado pelo usuário.", false);
        }
    }

    public void shutdown() {
        disconnect();
        transferExecutor.shutdownNow();
    }

    private void startReceiverThread() {
        Thread receiver = new Thread(() -> {
            try {
                while (connected) {
                    ProtocolMessage msg = MessageFraming.readMessage(chatIn);
                    dispatchIncomingMessage(msg);
                }
            } catch (EOFException e) {
                handleUnexpectedDisconnect("Conexão encerrada pelo servidor.");
            } catch (IOException e) {
                handleUnexpectedDisconnect("Conexão perdida com o servidor.");
            }
        }, "chat-receiver");
        receiver.setDaemon(true);
        receiver.start();
    }

    private void dispatchIncomingMessage(ProtocolMessage msg) {
        switch (msg.getCommand()) {
            case BROADCAST -> {
                String sender = msg.getField(0);
                String timestamp = msg.getField(1);
                String text = msg.getField(2);
                listener.onChatMessage(sender, timestamp, text);
            }
            case USERS -> listener.onUsersUpdated(new ArrayList<>(msg.getFields()));
            case NEW_FILE -> {
                String name = msg.getField(0);
                long size = parseSizeSafe(msg.getField(1));
                String author = msg.getField(2);
                listener.onNewFileAnnouncement(new FileInfo(name, size, author));
            }
            case FILE_LIST -> {
                List<String> raw = msg.getFields();
                List<FileInfo> files = new ArrayList<>();
                for (int i = 0; i + 2 < raw.size(); i += 3) {
                    files.add(new FileInfo(raw.get(i), parseSizeSafe(raw.get(i + 1)), raw.get(i + 2)));
                }
                listener.onFileListUpdated(files);
            }
            case ERROR -> listener.onProtocolError(msg.getField(0), msg.getField(1));
            default -> {
            }
        }
    }

    private void handleUnexpectedDisconnect(String reason) {
        if (manualDisconnect || !connected) {
            return;
        }
        connected = false;
        closeAllSockets();
        listener.onDisconnected(reason, true);
    }

    private void closeAllSockets() {
        closeQuietly(chatSocket);
        for (Socket s : activeTransferSockets) {
            closeQuietly(s);
        }
        activeTransferSockets.clear();
    }

    private long parseSizeSafe(String raw) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private void closeQuietly(Socket socket) {
        if (socket != null && !socket.isClosed()) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    public boolean isConnected() {
        return connected;
    }

    public String getNickname() {
        return nickname;
    }
}
