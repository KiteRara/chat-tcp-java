package br.com.chat.client;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

public class ClientMain {
    public static void main(String[] args) {
        // Usa o visual nativo do sistema operacional (Windows/Linux/macOS) para deixar a janela mais agradável
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }

        // Toda criação de tela no Swing deve rodar na Event Dispatch Thread para evitar travamentos e bugs visuais
        SwingUtilities.invokeLater(() -> {
            ChatWindow window = new ChatWindow();
            window.setVisible(true);
        });
    }
}
