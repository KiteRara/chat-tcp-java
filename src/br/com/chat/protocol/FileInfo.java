package br.com.chat.protocol;

import java.util.Locale;

/**
 * Metadados de um arquivo disponível no servidor.
 */
public class FileInfo {
    private final String name;
    private final long sizeBytes;
    private final String author;

    public FileInfo(String name, long sizeBytes, String author) {
        this.name = name;
        this.sizeBytes = sizeBytes;
        this.author = author;
    }

    public String getName() {
        return name;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public String getAuthor() {
        return author;
    }

    /**
     * Formata o tamanho em bytes para exibição amigável (ex.: 2,3 MB).
     */
    public static String formatSize(long bytes) {
        Locale ptBr = Locale.forLanguageTag("pt-BR");
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format(ptBr, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(ptBr, "%.1f MB", mb);
        }
        double gb = mb / 1024.0;
        return String.format(ptBr, "%.2f GB", gb);
    }

    public String getFormattedSize() {
        return formatSize(sizeBytes);
    }
}
