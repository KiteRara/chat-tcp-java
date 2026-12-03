package br.com.chat.server;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Grava as operações do servidor no console e no arquivo log_servidor.txt
 * no formato exigido: [AAAA-MM-DD HH:MM:SS] [IP:porta] [nickname] [OPERAÇÃO] [STATUS] detalhes
 */
public class ServerLogger {
    private static final DateTimeFormatter TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Path logFile;

    public ServerLogger(Path logFile) {
        this.logFile = logFile;
    }

    public synchronized void log(String endpoint, String nickname, String operation, String status, String details) {
        String timestamp = LocalDateTime.now().format(TIMESTAMP_FORMAT);
        String safeEndpoint = (endpoint == null || endpoint.isBlank()) ? "SERVIDOR" : endpoint;
        String safeNick = (nickname == null || nickname.isBlank()) ? "-" : nickname;
        String safeOp = (operation == null || operation.isBlank()) ? "GERAL" : operation;
        String safeStatus = (status == null || status.isBlank()) ? "INFO" : status;
        String safeDetails = (details == null) ? "" : details.replace('\n', ' ').replace('\r', ' ');

        String line = String.format("[%s] [%s] [%s] [%s] [%s] %s",
                timestamp, safeEndpoint, safeNick, safeOp, safeStatus, safeDetails);

        System.out.println(line);

        try (BufferedWriter writer = Files.newBufferedWriter(
                logFile,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND)) {
            writer.write(line);
            writer.newLine();
            writer.flush();
        } catch (IOException e) {
            System.err.println("Falha ao gravar em " + logFile + ": " + e.getMessage());
        }
    }
}
