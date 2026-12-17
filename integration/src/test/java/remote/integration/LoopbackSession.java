package remote.integration;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import remote.AgentSession;
import remote.ClientSession;
import remote.CommandHandler;
import remote.RelayServer;

/**
 * Поднимает цепочку Client, Relay и Agent в одном тестовом процессе.
 * Реальные TCP-сокеты слушают только loopback. Номер каждого порта
 * выбирает операционная система, поэтому тесту не нужны свободные порты 9000 и 9001.
 */
final class LoopbackSession implements AutoCloseable {
    private static final String HOST = "127.0.0.1";
    private static final String SECRET = "integration-test-only";

    private final ExecutorService workers;
    private final ServerSocket agentListener;
    private final ServerSocket relayListener;
    private final Future<Void> agentTask;
    private final Future<Void> relayTask;
    final ClientSession client;

    LoopbackSession(CommandHandler handler) throws IOException {
        InetAddress loopback = InetAddress.getByName(HOST);
        // Порт 0 просит ОС выделить свободный порт. Оба слушателя открываются до запуска клиента.
        agentListener = new ServerSocket(0, 1, loopback);
        try {
            relayListener = new ServerSocket(0, 1, loopback);
        } catch (IOException failure) {
            agentListener.close();
            throw failure;
        }

        int agentPort = agentListener.getLocalPort();
        workers = Executors.newVirtualThreadPerTaskExecutor();
        // В AgentSession подставляется обработчик из конкретного теста. Relay выполняет обычный обмен с Client.
        agentTask = workers.submit(() -> {
            try (Socket socket = agentListener.accept()) {
                new AgentSession(handler).run(socket);
            }
            return null;
        });
        relayTask = workers.submit(() -> {
            RelayServer.serve(relayListener.accept(), HOST, agentPort, SECRET);
            return null;
        });
        try {
            client = new ClientSession(HOST, relayListener.getLocalPort(), SECRET);
        } catch (IOException failure) {
            try {
                closeListeners();
            } finally {
                workers.shutdownNow();
            }
            throw failure;
        }
    }

    Future<Integer> receive(OutputStream stdout, OutputStream stderr) {
        // Получение ответа ждёт FINISHED в отдельной задаче. Сам тест в это время может передавать ввод.
        return workers.submit(() -> client.receive(stdout, stderr));
    }

    @Override
    public void close() throws Exception {
        try {
            // Сначала закрываем клиента, чтобы чтение в Relay и Agent могло завершиться.
            // Ограниченное ожидание покажет, если один из обработчиков остался заблокирован.
            client.close();
            relayTask.get(5, TimeUnit.SECONDS);
            agentTask.get(5, TimeUnit.SECONDS);
        } finally {
            try {
                closeListeners();
            } finally {
                workers.shutdownNow();
            }
        }
    }

    private void closeListeners() throws IOException {
        try {
            relayListener.close();
        } finally {
            agentListener.close();
        }
    }
}
