package br.com.chat.server;

import br.com.chat.protocol.Command;
import br.com.chat.protocol.FileInfo;
import br.com.chat.protocol.ProtocolMessage;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Núcleo do servidor TCP de chat e compartilhamento de arquivos.
 * Gerencia conexões simultâneas via pool de threads e mantém sincronizadas
 * as listas de usuários conectados e arquivos disponíveis.
 */
public class ChatServer {
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final String SYSTEM_SENDER = "SISTEMA";

    private final int port;
    private final FileStorageManager fileStorage;
    private final ServerLogger logger;
    private final ExecutorService executor;
    private final Map<String, ClientHandler> connectedClients = new ConcurrentHashMap<>();

    private volatile boolean running;
    private ServerSocket serverSocket;

    public ChatServer(int port, Path storageDir, Path logFile) throws IOException {
        this.port = port;
        this.fileStorage = new FileStorageManager(storageDir);
        this.logger = new ServerLogger(logFile);
        this.executor = Executors.newCachedThreadPool();
    }

    public void start() throws IOException {
        serverSocket = new ServerSocket(port);
        running = true;
        logger.log("0.0.0.0:" + port, "-", "SERVIDOR", "OK",
                "Servidor iniciado. Pasta de arquivos: " + fileStorage.getStorageDir());

        while (running) {
            try {
                Socket clientSocket = serverSocket.accept();
                clientSocket.setTcpNoDelay(true);
                ClientHandler handler = new ClientHandler(clientSocket, this);
                executor.submit(handler);
            } catch (SocketException e) {
                if (running) {
                    logger.log("0.0.0.0:" + port, "-", "SERVIDOR", "ERRO",
                            "Erro ao aceitar conexão: " + e.getMessage());
                }
            }
        }
    }

    public void stop() {
        if (!running) {
            return;
        }
        running = false;
        logger.log("0.0.0.0:" + port, "-", "SERVIDOR", "OK", "Encerrando servidor...");

        for (ClientHandler client : connectedClients.values()) {
            client.disconnectSilently();
        }
        connectedClients.clear();

        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        executor.shutdownNow();
    }

    /**
     * Registra um cliente com nickname único (verificação case-insensitive).
     * Retorna null se válido e aceito, ou uma mensagem de erro caso recusado.
     */
    public String registerClient(String nickname, ClientHandler handler) {
        if (nickname == null || nickname.isBlank()) {
            return "Nickname não pode ser vazio.";
        }
        String trimmed = nickname.trim();
        if (trimmed.length() > 30) {
            return "Nickname deve ter no máximo 30 caracteres.";
        }
        if (trimmed.equalsIgnoreCase(SYSTEM_SENDER)) {
            return "Nickname reservado pelo sistema.";
        }

        String key = normalizeNick(trimmed);
        ClientHandler existing = connectedClients.putIfAbsent(key, handler);
        if (existing != null) {
            return "Nickname '" + trimmed + "' já está em uso. Escolha outro.";
        }
        return null;
    }

    public void unregisterClient(ClientHandler handler, String reason) {
        String nick = handler.getNickname();
        if (nick == null) {
            return;
        }
        String key = normalizeNick(nick);
        if (connectedClients.remove(key, handler)) {
            logger.log(handler.getEndpoint(), nick, "DESCONEXAO", "OK", reason);
            broadcastSystemMessage(nick + " saiu do chat.");
            broadcastUsersList();
        }
    }

    public boolean isNicknameConnected(String nickname) {
        if (nickname == null || nickname.isBlank()) {
            return false;
        }
        return connectedClients.containsKey(normalizeNick(nickname));
    }

    public void broadcastChatMessage(String sender, String text) {
        String now = LocalTime.now().format(TIME_FORMAT);
        broadcast(new ProtocolMessage(Command.BROADCAST, sender, now, text));
    }

    public void broadcastSystemMessage(String text) {
        String now = LocalTime.now().format(TIME_FORMAT);
        broadcast(new ProtocolMessage(Command.BROADCAST, SYSTEM_SENDER, now, text));
    }

    public void broadcastUsersList() {
        List<String> users = new ArrayList<>();
        for (ClientHandler client : connectedClients.values()) {
            if (client.getNickname() != null) {
                users.add(client.getNickname());
            }
        }
        users.sort(String.CASE_INSENSITIVE_ORDER);
        broadcast(new ProtocolMessage(Command.USERS, users));
    }

    public void notifyNewFile(FileInfo fileInfo) {
        ProtocolMessage newFileMsg = new ProtocolMessage(
                Command.NEW_FILE,
                fileInfo.getName(),
                String.valueOf(fileInfo.getSizeBytes()),
                fileInfo.getAuthor()
        );
        broadcast(newFileMsg);
        broadcastFileList();
    }

    public void broadcastFileList() {
        broadcast(buildFileListMessage());
    }

    public void sendFileListTo(ClientHandler client) {
        client.enqueueMessage(buildFileListMessage());
    }

    private ProtocolMessage buildFileListMessage() {
        List<FileInfo> files = fileStorage.listFiles();
        List<String> fields = new ArrayList<>(files.size() * 3);
        for (FileInfo info : files) {
            fields.add(info.getName());
            fields.add(String.valueOf(info.getSizeBytes()));
            fields.add(info.getAuthor());
        }
        return new ProtocolMessage(Command.FILE_LIST, fields);
    }

    private void broadcast(ProtocolMessage message) {
        List<ClientHandler> snapshot = new ArrayList<>(connectedClients.values());
        snapshot.sort(Comparator.comparing(c -> c.getNickname() == null ? "" : c.getNickname()));
        for (ClientHandler client : snapshot) {
            client.enqueueMessage(message);
        }
    }

    public FileStorageManager getFileStorage() {
        return fileStorage;
    }

    public ServerLogger getLogger() {
        return logger;
    }

    public ExecutorService getExecutor() {
        return executor;
    }

    private String normalizeNick(String nick) {
        return nick.trim().toLowerCase(Locale.ROOT);
    }
}
