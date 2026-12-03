package br.com.chat.server;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.file.Path;
import java.util.Enumeration;

public class ServerMain {
    private static final int DEFAULT_PORT = 5000;
    private static final String DEFAULT_STORAGE_DIR = "servidor_arquivos";
    private static final String DEFAULT_LOG_FILE = "log_servidor.txt";

    public static void main(String[] args) {
        int port = DEFAULT_PORT;
        Path storageDir = Path.of(DEFAULT_STORAGE_DIR);
        Path logFile = Path.of(DEFAULT_LOG_FILE);

        // Permite trocar a porta e a pasta de arquivos via linha de comando, caso precise testar em outro ambiente
        if (args.length >= 1) {
            try {
                port = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                System.err.println("Porta inválida: " + args[0] + ". Usando porta padrão " + DEFAULT_PORT + ".");
            }
        }
        if (args.length >= 2) {
            storageDir = Path.of(args[1]);
        }

        try {
            ChatServer server = new ChatServer(port, storageDir, logFile);

            // Garante que, ao apertar Ctrl+C no terminal, as conexões e sockets sejam fechados direito
            Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "server-shutdown"));

            System.out.println("=== Servidor de Chat e Arquivos TCP ===");
            System.out.println("Porta: " + port);
            printLocalIps();
            System.out.println("Pasta de arquivos: " + storageDir.toAbsolutePath());
            System.out.println("Arquivo de log: " + logFile.toAbsolutePath());
            System.out.println("Pressione Ctrl+C para encerrar.\n");

            // Bloqueia aqui escutando e aceitando novos clientes até o servidor ser parado
            server.start();
        } catch (IOException e) {
            System.err.println("Não foi possível iniciar o servidor na porta " + port + ": " + e.getMessage());
            System.exit(1);
        }
    }

    // Mostra os IPs da máquina na rede local para facilitar quando for conectar de outro computador
    private static void printLocalIps() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface netIf = interfaces.nextElement();
                if (!netIf.isUp() || netIf.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addresses = netIf.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (addr instanceof Inet4Address) {
                        System.out.println("IP na rede (" + netIf.getDisplayName() + "): " + addr.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }
}
