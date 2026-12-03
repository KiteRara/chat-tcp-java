package br.com.chat.server;

import br.com.chat.protocol.FileInfo;
import br.com.chat.protocol.MessageFraming;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gerencia o armazenamento central de arquivos no servidor.
 *
 * Decisões adotadas:
 * - Nomes duplicados são renomeados automaticamente (ex.: relatorio (1).pdf) para
 *   não sobrescrever arquivos de outros usuários nem corromper downloads em andamento.
 * - Uploads são gravados primeiro em arquivo temporário ".part" e só movidos para o
 *   nome final após receber todos os bytes; em caso de queda, o arquivo parcial é removido.
 */
public class FileStorageManager {
    private static final String TEMP_SUFFIX = ".part";

    private final Path storageDir;
    private final Map<String, FileInfo> files = new ConcurrentHashMap<>();
    private final Object renameLock = new Object();

    public FileStorageManager(Path storageDir) throws IOException {
        this.storageDir = storageDir.toAbsolutePath().normalize();
        Files.createDirectories(this.storageDir);
        loadExistingFiles();
    }

    private void loadExistingFiles() throws IOException {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(storageDir)) {
            for (Path entry : stream) {
                if (!Files.isRegularFile(entry)) {
                    continue;
                }
                String name = entry.getFileName().toString();
                // Descarta eventuais arquivos temporários deixados por encerramento abrupto anterior
                if (name.endsWith(TEMP_SUFFIX)) {
                    Files.deleteIfExists(entry);
                    continue;
                }
                long size = Files.size(entry);
                files.put(name, new FileInfo(name, size, "servidor"));
            }
        }
    }

    /**
     * Recebe um arquivo em blocos diretamente do fluxo TCP e salva de forma segura.
     */
    public FileInfo receiveFile(DataInputStream in, String rawFileName, long expectedSize, String author)
            throws IOException {
        if (expectedSize < 0) {
            throw new IOException("Tamanho de arquivo inválido: " + expectedSize);
        }

        String sanitizedName = sanitizeFileName(rawFileName);
        Path tempFile = storageDir.resolve(".upload-" + UUID.randomUUID() + TEMP_SUFFIX);

        boolean completed = false;
        try (OutputStream fileOut = Files.newOutputStream(tempFile)) {
            byte[] buffer = new byte[MessageFraming.FILE_BUFFER_SIZE];
            long remaining = expectedSize;

            while (remaining > 0) {
                int toRead = (int) Math.min(buffer.length, remaining);
                MessageFraming.readExactChunk(in, buffer, toRead);
                fileOut.write(buffer, 0, toRead);
                remaining -= toRead;
            }
            fileOut.flush();
            completed = true;
        } finally {
            if (!completed) {
                Files.deleteIfExists(tempFile);
            }
        }

        synchronized (renameLock) {
            String finalName = resolveUniqueName(sanitizedName);
            Path finalPath = storageDir.resolve(finalName).normalize();
            Files.move(tempFile, finalPath, StandardCopyOption.REPLACE_EXISTING);

            FileInfo info = new FileInfo(finalName, expectedSize, author);
            files.put(finalName, info);
            return info;
        }
    }

    /**
     * Retorna o caminho físico de um arquivo existente para download, validando path traversal.
     */
    public Path getFilePath(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return null;
        }
        FileInfo info = files.get(fileName);
        if (info == null) {
            return null;
        }
        Path candidate = storageDir.resolve(fileName).normalize();
        if (!candidate.startsWith(storageDir) || !Files.isRegularFile(candidate)) {
            files.remove(fileName);
            return null;
        }
        return candidate;
    }

    public FileInfo getFileInfo(String fileName) {
        if (fileName == null) {
            return null;
        }
        return files.get(fileName);
    }

    public List<FileInfo> listFiles() {
        List<FileInfo> snapshot = new ArrayList<>(files.values());
        snapshot.sort(Comparator.comparing(FileInfo::getName, String.CASE_INSENSITIVE_ORDER));
        return snapshot;
    }

    public Path getStorageDir() {
        return storageDir;
    }

    private String sanitizeFileName(String rawName) throws IOException {
        if (rawName == null || rawName.isBlank()) {
            throw new IOException("Nome de arquivo vazio.");
        }
        // Remove qualquer componente de diretório enviado pelo cliente
        String baseName = rawName.replace('\\', '/');
        int lastSlash = baseName.lastIndexOf('/');
        if (lastSlash >= 0) {
            baseName = baseName.substring(lastSlash + 1);
        }

        // Substitui caracteres inválidos em sistemas de arquivos (especialmente Windows)
        baseName = baseName.replaceAll("[<>:\"/\\\\|?*\\p{Cntrl}]", "_").trim();
        while (baseName.endsWith(".")) {
            baseName = baseName.substring(0, baseName.length() - 1).trim();
        }
        if (baseName.isEmpty() || baseName.equals(".") || baseName.equals("..")) {
            throw new IOException("Nome de arquivo inválido.");
        }
        if (baseName.endsWith(TEMP_SUFFIX)) {
            baseName = baseName + "_file";
        }
        return baseName;
    }

    private String resolveUniqueName(String desiredName) {
        if (!files.containsKey(desiredName) && !Files.exists(storageDir.resolve(desiredName))) {
            return desiredName;
        }

        String base;
        String ext;
        int dotIndex = desiredName.lastIndexOf('.');
        if (dotIndex > 0 && dotIndex < desiredName.length() - 1) {
            base = desiredName.substring(0, dotIndex);
            ext = desiredName.substring(dotIndex);
        } else {
            base = desiredName;
            ext = "";
        }

        int counter = 1;
        String candidate;
        do {
            candidate = base + " (" + counter + ")" + ext;
            counter++;
        } while (files.containsKey(candidate) || Files.exists(storageDir.resolve(candidate)));

        return candidate;
    }
}
