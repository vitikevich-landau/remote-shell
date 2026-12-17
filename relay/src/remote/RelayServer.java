package remote;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * Посредник между Client и Agent. Проверяет клиента по общему секрету и
 * случайному запросу, затем открывает отдельное подключение к агенту.
 * Проверка относится к соединению Client → Relay. На обеих сторонах
 * используется TCP без TLS, а Agent не выполняет встречную аутентификацию.
 * После проверки Relay пересылает двоичные кадры в обоих направлениях.
 */
public class RelayServer {
    
    // Префикс для текстового обмена до начала пересылки кадров сеанса.
    private static final String AUTH_PREFIX = "AUTH:";
    
    public static void main(String[] args) throws Exception {
        Config.load();
        
        int adminPort = Config.getInt("relay.admin.port");
        String agentHost = Config.get("relay.agent.host");
        int agentPort = Config.getInt("agent.port");
        String secret = Config.get("auth.secret");
        
        System.out.println("=== RelayServer запущен ===");
        System.out.println("Порт для Админа: " + adminPort);
        System.out.println("Агент: " + agentHost + ":" + agentPort);
        System.out.println("Аутентификация: ВКЛЮЧЕНА (Challenge-Response)");
        
        try (ServerSocket adminServer = new ServerSocket(adminPort)) {
            while (true) {
                // accept() ждёт TCP-подключения. Сам сеанс обслуживает
                // виртуальный поток, поэтому следующий клиент может подключиться.
                Socket adminSocket = adminServer.accept();
                System.out.println("\nНовое подключение: " + adminSocket.getRemoteSocketAddress());
                
                Thread.ofVirtual().start(() -> serve(adminSocket, agentHost, agentPort, secret));
            }
        }
    }
    
    /**
     * Обслуживает клиентское подключение и закрывает оба сокета при завершении.
     * Один виртуальный поток пересылает ввод от клиента, а поток сеанса
     * одновременно пересылает ответ агента.
     *
     * @param adminSocket уже принятый клиентский сокет
     * @param agentHost адрес агента из конфигурации Relay
     * @param agentPort порт агента из конфигурации Relay
     * @param secret общий секрет для проверки клиента
     */
    public static void serve(Socket adminSocket, String agentHost, int agentPort, String secret) {
        try (adminSocket;
             DataInputStream adminIn = new DataInputStream(adminSocket.getInputStream());
             DataOutputStream adminOut = new DataOutputStream(adminSocket.getOutputStream())) {
            
            // Сначала проверяем клиента на входящем соединении.
            if (!authenticate(adminIn, adminOut, secret)) {
                System.err.println("❌ Отказано в доступе: " + adminSocket.getRemoteSocketAddress());
                return;  // закрываем соединение, в try-with-resources сокет закроется сам
            }
            System.out.println("✅ Админ авторизован: " + adminSocket.getRemoteSocketAddress());
            
            // Только после проверки Relay открывает исходящее соединение к агенту.
            try (Socket agentSocket = new Socket(agentHost, agentPort);
                 DataInputStream agentIn = new DataInputStream(agentSocket.getInputStream());
                 DataOutputStream agentOut = new DataOutputStream(agentSocket.getOutputStream())) {
                
                System.out.println("🔗 Соединение с агентом установлено");
                
                Thread requests = Thread.ofVirtual().start(() -> forwardRequests(adminIn, agentOut, agentSocket));
                try {
                    forward(agentIn, adminOut);
                } catch (SocketException e) {
                    if (!agentSocket.isClosed()) {
                        throw e;
                    }
                } finally {
                    // Закрытие обоих сокетов освобождает поток, который ждёт
                    // чтения или записи. После этого join() дожидается его выхода.
                    closeSocket(adminSocket);
                    closeSocket(agentSocket);
                    requests.join();
                }
            }
        } catch (EOFException ignored) {
            // Одна сторона завершила сеанс.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("Сессия закончилась: " + e.getMessage());
        }
    }

    private static void forwardRequests(DataInputStream from, DataOutputStream to, Socket agentSocket) {
        try {
            forward(from, to);
        } catch (IOException ignored) {
            // Закрытие соединения с агентом также завершит обратную пересылку.
        } finally {
            closeSocket(agentSocket);
        }
    }

    /**
     * Читает целый кадр по длине и отправляет те же байты получателю.
     * Содержимое кадров разбирают Client и Agent.
     */
    private static void forward(DataInputStream from, DataOutputStream to) throws IOException {
        while (true) {
            Protocol.sendFrame(to, Protocol.receiveFrame(from));
        }
    }

    private static void closeSocket(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Соединение уже закрывается, продолжать пересылку нельзя.
        }
    }

    /**
     * Отправляет случайный запрос и проверяет хеш запроса с общим секретом.
     * Новый случайный запрос меняет ожидаемый ответ для каждого подключения.
     *
     * @return true, если полученный ответ совпал с ожидаемым
     */
    private static boolean authenticate(DataInputStream in, DataOutputStream out, String secret) {
        try {
            String nonce = UUID.randomUUID().toString();
            String challenge = AUTH_PREFIX + nonce;
            
            Protocol.send(out, challenge);

            String response = Protocol.receive(in);
            String expected = sha256(nonce + secret);

            return constantTimeEquals(expected, response);
            
        } catch (Exception e) {
            System.err.println("Ошибка аутентификации: " + e.getMessage());
            return false;
        }
    }
    
    /**
     * Вычисляет SHA-256 хеш строки.
     */
    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 недоступен", e);
        }
    }
    
    /**
     * Для строк одинаковой длины сравнивает все символы, даже если различие
     * найдено в начале. Отсутствие значения и разную длину проверяет до цикла.
     */
    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int result = 0;
        for (int i = 0; i < a.length(); i++) {
            result |= a.charAt(i) ^ b.charAt(i);
        }
        return result == 0;
    }
}
