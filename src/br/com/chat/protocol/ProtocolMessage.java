package br.com.chat.protocol;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Representa uma mensagem estruturada do protocolo de aplicação.
 * Formato serializado: COMANDO|campo1|campo2|... com escape para '\', '|', '\n' e '\r'.
 */
public class ProtocolMessage {
    private final Command command;
    private final List<String> fields;

    public ProtocolMessage(Command command, String... fields) {
        this.command = command;
        this.fields = fields == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(Arrays.asList(fields));
    }

    public ProtocolMessage(Command command, List<String> fields) {
        this.command = command;
        this.fields = fields == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(fields));
    }

    public Command getCommand() {
        return command;
    }

    public List<String> getFields() {
        return fields;
    }

    public String getField(int index) {
        if (index < 0 || index >= fields.size()) {
            return "";
        }
        return fields.get(index);
    }

    public int getFieldCount() {
        return fields.size();
    }

    /**
     * Serializa a mensagem para texto pronto para envio no frame TCP.
     */
    public String serialize() {
        StringBuilder sb = new StringBuilder(command.name());
        for (String field : fields) {
            sb.append('|').append(escape(field == null ? "" : field));
        }
        return sb.toString();
    }

    /**
     * Reconstrói uma ProtocolMessage a partir do texto recebido de um frame TCP.
     */
    public static ProtocolMessage deserialize(String raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("Frame de mensagem vazio.");
        }

        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean escaping = false;

        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (escaping) {
                switch (c) {
                    case '\\' -> current.append('\\');
                    case '|' -> current.append('|');
                    case 'n' -> current.append('\n');
                    case 'r' -> current.append('\r');
                    default -> current.append(c);
                }
                escaping = false;
            } else if (c == '\\') {
                escaping = true;
            } else if (c == '|') {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        parts.add(current.toString());

        Command cmd = Command.fromString(parts.get(0));
        List<String> args = parts.size() > 1 ? parts.subList(1, parts.size()) : Collections.emptyList();
        return new ProtocolMessage(cmd, args);
    }

    private static String escape(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '|' -> sb.append("\\|");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return serialize();
    }
}
