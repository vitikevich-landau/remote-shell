package remote;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * Принимает подключения и передаёт каждый принятый сокет отдельной сессии.
 * Точка входа отвечает за порт и выбор рабочего обработчика, а обмен кадрами
 * происходит в {@link AgentSession}.
 */
public final class Agent {
    private Agent() {}

    public static void main(String[] args) throws IOException {
        Config.load();
        int port = Config.getInt("agent.port");
        CommandHandler handler = new RejectingCommandHandler();

        try (ServerSocket server = new ServerSocket(port)) {
            System.out.println("=== Учебный Agent запущен на порту " + port + " ===");
            while (true) {
                // accept() ждёт нового подключения. Виртуальный поток обслуживает
                // полученный сокет, чтобы цикл мог сразу вернуться к приёму.
                Socket socket = server.accept();
                Thread.ofVirtual().start(() -> serve(socket, handler));
            }
        }
    }

    private static void serve(Socket socket, CommandHandler handler) {
        try {
            new AgentSession(handler).run(socket);
        } catch (IOException e) {
            System.err.println("Сессия закрыта: " + e.getMessage());
        }
    }
}
