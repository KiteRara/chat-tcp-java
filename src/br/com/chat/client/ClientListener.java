package br.com.chat.client;

import br.com.chat.protocol.FileInfo;

import java.nio.file.Path;
import java.util.List;

/**
 * Interface de callbacks para desacoplar a lógica de rede TCP da interface gráfica Swing.
 */
public interface ClientListener {
    void onConnected(String nickname, String host, int port);

    void onDisconnected(String reason, boolean unexpected);

    void onConnectionError(String title, String message);

    void onChatMessage(String sender, String timestamp, String text);

    void onNewFileAnnouncement(FileInfo fileInfo);

    void onUsersUpdated(List<String> users);

    void onFileListUpdated(List<FileInfo> files);

    void onTransferStarted(String type, String fileName, long totalBytes);

    void onTransferProgress(String type, String fileName, long transferredBytes, long totalBytes);

    void onUploadCompleted(String finalFileName, long sizeBytes);

    void onDownloadCompleted(String fileName, Path savedPath, long sizeBytes);

    void onTransferError(String type, String fileName, String errorMessage);

    void onProtocolError(String code, String message);
}
