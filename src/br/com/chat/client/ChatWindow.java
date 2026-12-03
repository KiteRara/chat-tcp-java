package br.com.chat.client;

import br.com.chat.protocol.FileInfo;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import javax.swing.text.BadLocationException;
import javax.swing.text.Style;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Interface gráfica principal do cliente em Java Swing.
 * Todas as atualizações vindas das threads de rede são despachadas para a EDT via SwingUtilities.invokeLater.
 */
public final class ChatWindow extends JFrame implements ClientListener {
    private static final long serialVersionUID = 1L;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final transient ChatClient client;

    // Controles de conexão
    private final JTextField hostField = new JTextField("127.0.0.1", 13);
    private final JTextField portField = new JTextField("5000", 5);
    private final JTextField nickField = new JTextField("", 12);
    private final JButton connectButton = new JButton("Conectar");

    // Área de chat
    private final JTextPane chatPane = new JTextPane();
    private final transient StyledDocument chatDoc = chatPane.getStyledDocument();
    private final JTextField messageField = new JTextField();
    private final JButton sendButton = new JButton("Enviar");
    private final JButton uploadButton = new JButton("Enviar Arquivo...");

    // Painel lateral: usuários e arquivos
    private final JLabel usersHeaderLabel = new JLabel("Usuários Conectados (0)");
    private final DefaultListModel<String> usersModel = new DefaultListModel<>();
    private final JList<String> usersList = new JList<>(usersModel);

    private final JLabel filesHeaderLabel = new JLabel("Arquivos no Servidor (0)");
    private final FileTableModel fileTableModel = new FileTableModel();
    private final JTable filesTable = new JTable(fileTableModel);
    private final JButton downloadButton = new JButton("Baixar Selecionado");

    // Barra de progresso e área de status
    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private final JLabel statusLabel = new JLabel("Desconectado");

    // Controle para evitar inundar a EDT com atualizações de progresso a cada bloco pequeno
    private volatile long lastProgressUpdateMs = 0L;

    public ChatWindow() {
        super("Chat & Compartilhamento de Arquivos TCP");
        this.client = new ChatClient(this);

        initStyles();
        initLayout();
        initActions();
        setConnectedState(false);

        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        setSize(980, 640);
        setMinimumSize(new Dimension(780, 500));
        setLocationRelativeTo(null);
    }

    private void initStyles() {
        Style base = chatPane.addStyle("base", null);
        StyleConstants.setFontFamily(base, "SansSerif");
        StyleConstants.setFontSize(base, 13);

        Style timeStyle = chatPane.addStyle("time", base);
        StyleConstants.setForeground(timeStyle, new Color(120, 125, 135));

        Style ownNick = chatPane.addStyle("ownNick", base);
        StyleConstants.setBold(ownNick, true);
        StyleConstants.setForeground(ownNick, new Color(25, 95, 190));

        Style otherNick = chatPane.addStyle("otherNick", base);
        StyleConstants.setBold(otherNick, true);
        StyleConstants.setForeground(otherNick, new Color(20, 120, 95));

        Style msgText = chatPane.addStyle("msgText", base);
        StyleConstants.setForeground(msgText, new Color(30, 34, 40));

        Style systemStyle = chatPane.addStyle("system", base);
        StyleConstants.setItalic(systemStyle, true);
        StyleConstants.setForeground(systemStyle, new Color(105, 112, 125));

        // Destaque visual obrigatório para avisos de novo arquivo no chat
        Style fileNotice = chatPane.addStyle("fileNotice", base);
        StyleConstants.setBold(fileNotice, true);
        StyleConstants.setForeground(fileNotice, new Color(145, 72, 0));
        StyleConstants.setBackground(fileNotice, new Color(255, 243, 214));

        Style errorNotice = chatPane.addStyle("errorNotice", base);
        StyleConstants.setBold(errorNotice, true);
        StyleConstants.setForeground(errorNotice, new Color(175, 30, 30));
    }

    private void initLayout() {
        setLayout(new BorderLayout(8, 8));
        JPanel root = (JPanel) getContentPane();
        root.setBorder(new EmptyBorder(8, 8, 8, 8));

        // 1. Barra superior de conexão
        JPanel connectionPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        connectionPanel.setBorder(BorderFactory.createTitledBorder("Conexão com o Servidor"));
        connectionPanel.add(new JLabel("IP:"));
        connectionPanel.add(hostField);
        connectionPanel.add(new JLabel("Porta:"));
        connectionPanel.add(portField);
        connectionPanel.add(new JLabel("Nickname:"));
        connectionPanel.add(nickField);
        connectionPanel.add(connectButton);
        add(connectionPanel, BorderLayout.NORTH);

        // 2. Painel esquerdo: chat + entrada de texto
        chatPane.setEditable(false);
        chatPane.setMargin(new java.awt.Insets(8, 8, 8, 8));
        JScrollPane chatScroll = new JScrollPane(chatPane);
        chatScroll.setBorder(BorderFactory.createTitledBorder("Chat em Tempo Real"));

        JPanel inputPanel = new JPanel(new BorderLayout(6, 0));
        inputPanel.setBorder(new EmptyBorder(6, 0, 0, 0));
        inputPanel.add(messageField, BorderLayout.CENTER);

        JPanel inputButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        inputButtons.add(sendButton);
        inputButtons.add(uploadButton);
        inputPanel.add(inputButtons, BorderLayout.EAST);

        JPanel chatPanel = new JPanel(new BorderLayout());
        chatPanel.add(chatScroll, BorderLayout.CENTER);
        chatPanel.add(inputPanel, BorderLayout.SOUTH);

        // 3. Painel direito: usuários conectados (topo) + arquivos no servidor (base)
        usersHeaderLabel.setFont(usersHeaderLabel.getFont().deriveFont(Font.BOLD));
        usersList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JPanel usersPanel = new JPanel(new BorderLayout(4, 4));
        usersPanel.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        usersPanel.add(usersHeaderLabel, BorderLayout.NORTH);
        usersPanel.add(new JScrollPane(usersList), BorderLayout.CENTER);

        filesHeaderLabel.setFont(filesHeaderLabel.getFont().deriveFont(Font.BOLD));
        filesTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        filesTable.setRowHeight(22);
        filesTable.getTableHeader().setReorderingAllowed(false);
        filesTable.getColumnModel().getColumn(0).setPreferredWidth(160);
        filesTable.getColumnModel().getColumn(1).setPreferredWidth(75);
        filesTable.getColumnModel().getColumn(2).setPreferredWidth(90);

        JPanel filesPanel = new JPanel(new BorderLayout(4, 4));
        filesPanel.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        filesPanel.add(filesHeaderLabel, BorderLayout.NORTH);
        filesPanel.add(new JScrollPane(filesTable), BorderLayout.CENTER);
        filesPanel.add(downloadButton, BorderLayout.SOUTH);

        JSplitPane rightSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, usersPanel, filesPanel);
        rightSplit.setResizeWeight(0.38);
        rightSplit.setDividerLocation(200);

        JSplitPane mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, chatPanel, rightSplit);
        mainSplit.setResizeWeight(0.64);
        mainSplit.setDividerLocation(590);
        add(mainSplit, BorderLayout.CENTER);

        // 4. Rodapé: barra de progresso + status
        progressBar.setStringPainted(true);
        progressBar.setString("Nenhuma transferência em andamento");
        progressBar.setPreferredSize(new Dimension(320, 22));

        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.BOLD));
        statusLabel.setBorder(new EmptyBorder(2, 6, 2, 6));

        JPanel footerPanel = new JPanel(new BorderLayout(10, 0));
        footerPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(210, 214, 220)),
                new EmptyBorder(6, 4, 2, 4)));
        footerPanel.add(statusLabel, BorderLayout.CENTER);
        footerPanel.add(progressBar, BorderLayout.EAST);
        add(footerPanel, BorderLayout.SOUTH);
    }

    private void initActions() {
        connectButton.addActionListener(e -> toggleConnection());
        nickField.addActionListener(e -> {
            if (!client.isConnected()) {
                toggleConnection();
            }
        });

        sendButton.addActionListener(e -> sendCurrentMessage());
        messageField.addActionListener(e -> sendCurrentMessage());

        uploadButton.addActionListener(e -> chooseAndUploadFile());
        downloadButton.addActionListener(e -> downloadSelectedFile());

        // Permite baixar com duplo clique na linha da tabela de arquivos
        filesTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && client.isConnected()) {
                    downloadSelectedFile();
                }
            }
        });

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                client.shutdown();
                dispose();
                System.exit(0);
            }
        });
    }

    private void toggleConnection() {
        if (client.isConnected()) {
            client.disconnect();
            return;
        }

        String host = hostField.getText().trim();
        String nick = nickField.getText().trim();
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
        } catch (NumberFormatException ex) {
            setStatus("Erro: porta inválida.", new Color(175, 30, 30));
            JOptionPane.showMessageDialog(this, "Informe um número de porta válido.",
                    "Porta inválida", JOptionPane.WARNING_MESSAGE);
            return;
        }

        connectButton.setEnabled(false);
        hostField.setEnabled(false);
        portField.setEnabled(false);
        nickField.setEnabled(false);
        setStatus("Conectando a " + host + ":" + port + "...", new Color(180, 110, 0));

        client.connect(host, port, nick);
    }

    private void sendCurrentMessage() {
        String text = messageField.getText().trim();
        if (text.isEmpty() || !client.isConnected()) {
            return;
        }
        client.sendChatMessage(text);
        messageField.setText("");
        messageField.requestFocusInWindow();
    }

    private void chooseAndUploadFile() {
        if (!client.isConnected()) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Escolher arquivo para enviar");
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File selected = chooser.getSelectedFile();
            if (selected != null && selected.isFile()) {
                client.uploadFile(selected.toPath());
            }
        }
    }

    private void downloadSelectedFile() {
        if (!client.isConnected()) {
            return;
        }
        int row = filesTable.getSelectedRow();
        if (row < 0) {
            JOptionPane.showMessageDialog(this, "Selecione um arquivo na lista para baixar.",
                    "Nenhum arquivo selecionado", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        FileInfo selected = fileTableModel.getFileAt(row);
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Salvar arquivo como");
        chooser.setSelectedFile(new File(selected.getName()));

        if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            File dest = chooser.getSelectedFile();
            if (dest != null) {
                client.downloadFile(selected.getName(), dest.toPath());
            }
        }
    }

    private void setConnectedState(boolean isConnected) {
        hostField.setEnabled(!isConnected);
        portField.setEnabled(!isConnected);
        nickField.setEnabled(!isConnected);
        connectButton.setEnabled(true);
        connectButton.setText(isConnected ? "Desconectar" : "Conectar");

        messageField.setEnabled(isConnected);
        sendButton.setEnabled(isConnected);
        uploadButton.setEnabled(isConnected);
        downloadButton.setEnabled(isConnected);

        if (!isConnected) {
            usersModel.clear();
            usersHeaderLabel.setText("Usuários Conectados (0)");
            fileTableModel.setFiles(List.of());
            filesHeaderLabel.setText("Arquivos no Servidor (0)");
        }
    }

    private void setStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }

    private void appendStyled(String text, String styleName) {
        try {
            chatDoc.insertString(chatDoc.getLength(), text, chatPane.getStyle(styleName));
            chatPane.setCaretPosition(chatDoc.getLength());
        } catch (BadLocationException ignored) {
        }
    }

    // === Callbacks recebidos da camada de rede (sempre atualizando a tela na EDT) ===

    @Override
    public void onConnected(String nickname, String host, int port) {
        SwingUtilities.invokeLater(() -> {
            setConnectedState(true);
            setTitle("Chat TCP — " + nickname + " (" + host + ":" + port + ")");
            setStatus("Conectado como " + nickname + " em " + host + ":" + port, new Color(20, 125, 65));
            messageField.requestFocusInWindow();
        });
    }

    @Override
    public void onDisconnected(String reason, boolean unexpected) {
        SwingUtilities.invokeLater(() -> {
            setConnectedState(false);
            setTitle("Chat & Compartilhamento de Arquivos TCP");
            if (unexpected) {
                setStatus("Conexão perdida: " + reason, new Color(175, 30, 30));
                appendStyled("[" + LocalTime.now().format(TIME_FORMAT) + "] [AVISO] " + reason + "\n", "errorNotice");
                JOptionPane.showMessageDialog(this, reason, "Conexão perdida", JOptionPane.ERROR_MESSAGE);
            } else {
                setStatus("Desconectado", new Color(90, 96, 106));
                appendStyled("[" + LocalTime.now().format(TIME_FORMAT) + "] Você saiu do chat.\n", "system");
            }
        });
    }

    @Override
    public void onConnectionError(String title, String message) {
        SwingUtilities.invokeLater(() -> {
            setConnectedState(false);
            setStatus(title + ": " + message, new Color(175, 30, 30));
            JOptionPane.showMessageDialog(this, message, title, JOptionPane.ERROR_MESSAGE);
        });
    }

    @Override
    public void onChatMessage(String sender, String timestamp, String text) {
        SwingUtilities.invokeLater(() -> {
            if ("SISTEMA".equals(sender)) {
                appendStyled("[" + timestamp + "] • " + text + "\n", "system");
            } else {
                String nickStyle = sender.equals(client.getNickname()) ? "ownNick" : "otherNick";
                appendStyled("[" + timestamp + "] ", "time");
                appendStyled(sender + ": ", nickStyle);
                appendStyled(text + "\n", "msgText");
            }
        });
    }

    @Override
    public void onNewFileAnnouncement(FileInfo fileInfo) {
        SwingUtilities.invokeLater(() -> {
            String time = LocalTime.now().format(TIME_FORMAT);
            String notice = String.format(" [%s] [NOVO ARQUIVO] %s enviou %s – %s ",
                    time, fileInfo.getAuthor(), fileInfo.getName(), fileInfo.getFormattedSize());
            appendStyled(notice, "fileNotice");
            appendStyled("\n", "msgText");
        });
    }

    @Override
    public void onUsersUpdated(List<String> users) {
        SwingUtilities.invokeLater(() -> {
            usersModel.clear();
            for (String user : users) {
                usersModel.addElement(user);
            }
            usersHeaderLabel.setText("Usuários Conectados (" + users.size() + ")");
        });
    }

    @Override
    public void onFileListUpdated(List<FileInfo> files) {
        SwingUtilities.invokeLater(() -> {
            fileTableModel.setFiles(files);
            filesHeaderLabel.setText("Arquivos no Servidor (" + files.size() + ")");
        });
    }

    @Override
    public void onTransferStarted(String type, String fileName, long totalBytes) {
        lastProgressUpdateMs = 0L;
        SwingUtilities.invokeLater(() -> {
            progressBar.setIndeterminate(false);
            progressBar.setValue(0);
            progressBar.setString(type + ": " + fileName + " — 0%");
            setStatus(type + " em andamento: " + fileName + " (" + FileInfo.formatSize(totalBytes) + ")",
                    new Color(25, 95, 190));
        });
    }

    @Override
    public void onTransferProgress(String type, String fileName, long transferredBytes, long totalBytes) {
        long now = System.currentTimeMillis();
        if (transferredBytes < totalBytes && (now - lastProgressUpdateMs) < 50) {
            return;
        }
        lastProgressUpdateMs = now;

        int percent = totalBytes == 0 ? 100 : (int) Math.min(100, (transferredBytes * 100L) / totalBytes);
        String label = String.format("%s: %s — %d%% (%s / %s)",
                type, fileName, percent,
                FileInfo.formatSize(transferredBytes), FileInfo.formatSize(totalBytes));

        SwingUtilities.invokeLater(() -> {
            progressBar.setValue(percent);
            progressBar.setString(label);
        });
    }

    @Override
    public void onUploadCompleted(String finalFileName, long sizeBytes) {
        SwingUtilities.invokeLater(() -> {
            progressBar.setValue(100);
            progressBar.setString("Upload concluído: " + finalFileName + " (100%)");
            setStatus("Arquivo enviado com sucesso: " + finalFileName + " (" + FileInfo.formatSize(sizeBytes) + ")",
                    new Color(20, 125, 65));
        });
    }

    @Override
    public void onDownloadCompleted(String fileName, Path savedPath, long sizeBytes) {
        SwingUtilities.invokeLater(() -> {
            progressBar.setValue(100);
            progressBar.setString("Download concluído: " + fileName + " (100%)");
            setStatus("Arquivo salvo em: " + savedPath.toAbsolutePath(), new Color(20, 125, 65));
            JOptionPane.showMessageDialog(this,
                    "Download concluído!\nArquivo: " + fileName +
                            "\nTamanho: " + FileInfo.formatSize(sizeBytes) +
                            "\nSalvo em: " + savedPath.toAbsolutePath(),
                    "Download concluído", JOptionPane.INFORMATION_MESSAGE);
        });
    }

    @Override
    public void onTransferError(String type, String fileName, String errorMessage) {
        SwingUtilities.invokeLater(() -> {
            progressBar.setValue(0);
            progressBar.setString("Erro no " + type.toLowerCase() + ": " + fileName);
            setStatus("Erro no " + type.toLowerCase() + ": " + errorMessage, new Color(175, 30, 30));
            appendStyled("[" + LocalTime.now().format(TIME_FORMAT) + "] [ERRO " + type.toUpperCase() + "] "
                    + fileName + ": " + errorMessage + "\n", "errorNotice");
            JOptionPane.showMessageDialog(this, errorMessage, "Erro no " + type, JOptionPane.ERROR_MESSAGE);
        });
    }

    @Override
    public void onProtocolError(String code, String message) {
        SwingUtilities.invokeLater(() -> {
            setStatus("Erro (" + code + "): " + message, new Color(175, 30, 30));
            appendStyled("[" + LocalTime.now().format(TIME_FORMAT) + "] [ERRO] " + message + "\n", "errorNotice");
        });
    }

    /**
     * Modelo de tabela para exibir nome, tamanho formatado e autor dos arquivos disponíveis no servidor.
     */
    private static class FileTableModel extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private static final String[] COLUMNS = {"Arquivo", "Tamanho", "Autor"};
        private final transient List<FileInfo> files = new ArrayList<>();

        public void setFiles(List<FileInfo> updated) {
            files.clear();
            files.addAll(updated);
            fireTableDataChanged();
        }

        public FileInfo getFileAt(int row) {
            return files.get(row);
        }

        @Override
        public int getRowCount() {
            return files.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            FileInfo info = files.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> info.getName();
                case 1 -> info.getFormattedSize();
                case 2 -> info.getAuthor();
                default -> "";
            };
        }
    }
}
