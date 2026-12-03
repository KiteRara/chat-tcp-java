package br.com.chat.protocol;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Responsável pela delimitação de mensagens no fluxo contínuo de bytes do TCP.
 * Cada mensagem de controle é enviada com um prefixo de 4 bytes indicando seu tamanho
 * em bytes (big-endian), seguido do conteúdo em UTF-8.
 */
public final class MessageFraming {
    // 64 KB por bloco: bom equilíbrio entre desempenho na rede, baixo uso de memória e atualização fluida da barra de progresso.
    public static final int FILE_BUFFER_SIZE = 64 * 1024;

    // Limite de segurança para frames de controle (1 MB)
    public static final int MAX_FRAME_SIZE = 1024 * 1024;

    private MessageFraming() {
    }

    public static void writeMessage(DataOutputStream out, ProtocolMessage message) throws IOException {
        byte[] payload = message.serialize().getBytes(StandardCharsets.UTF_8);
        if (payload.length > MAX_FRAME_SIZE) {
            throw new IOException("Mensagem excede o tamanho máximo permitido de frame.");
        }
        out.writeInt(payload.length);
        out.write(payload);
        out.flush();
    }

    public static ProtocolMessage readMessage(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length <= 0 || length > MAX_FRAME_SIZE) {
            throw new IOException("Tamanho de frame inválido: " + length);
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        String text = new String(payload, StandardCharsets.UTF_8);
        return ProtocolMessage.deserialize(text);
    }

    /**
     * Lê exatamente 'expectedBytes' ou lança EOFException se a conexão cair antes do fim.
     */
    public static void readExactChunk(DataInputStream in, byte[] buffer, int bytesToRead) throws IOException {
        int offset = 0;
        while (offset < bytesToRead) {
            int read = in.read(buffer, offset, bytesToRead - offset);
            if (read == -1) {
                throw new EOFException("Conexão encerrada durante transferência de arquivo.");
            }
            offset += read;
        }
    }
}
