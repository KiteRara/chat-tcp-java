package br.com.chat.protocol;

/**
 * Comandos suportados pelo protocolo de aplicação sobre TCP.
 */
public enum Command {
    LOGIN,
    MSG,
    BROADCAST,
    USERS,
    UPLOAD,
    NEW_FILE,
    FILE_LIST,
    DOWNLOAD,
    LOGOUT,
    OK,
    ERROR;

    public static Command fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Comando vazio recebido.");
        }
        return Command.valueOf(raw.trim().toUpperCase());
    }
}
