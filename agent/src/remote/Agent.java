package remote;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import javax.net.ssl.SSLSocket;

import static remote.AvailabilityProtocol.*;

/** Агент сам открывает защищённое соединение с Relay и отвечает на проверки в этом же сокете. */
public final class Agent {
    private Agent() {}

    public static void main(String[] args) {
        try {
            Config config = new Config(Path.of("."));
            try (SSLSocket socket = connect(config, AGENT)) {
                System.out.println("Агент " + config.get("agent.id") + " подключён к Relay");
                run(socket);
            }
        } catch (Exception failure) {
            System.err.println("Ошибка агента: " + failure.getMessage());
            System.exit(1);
        }
    }

    /** Проверка связи и демонстрация отказа имеют фиксированные ответы без полезной нагрузки. */
    public static void run(SSLSocket socket) throws IOException {
        socket.setSoTimeout(3 * TIMEOUT_MS);
        DataInputStream in = new DataInputStream(socket.getInputStream());
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        RejectingCommandHandler handler = new RejectingCommandHandler();
        while (true) {
            switch (in.read()) {
                case -1 -> throw new IOException("Relay закрыл соединение");
                case PING -> out.writeByte(PING);
                case CHECK -> {
                    // Испытываем штатный отказ на пустом запросе. Сеть передаёт только тип проверки.
                    try {
                        handler.handle(new CommandRequest(""));
                        throw new IOException("Обработчик не вернул ожидаемый отказ");
                    } catch (IllegalArgumentException rejected) {
                        out.writeByte(DENIED);
                    }
                }
                default -> throw new IOException("Неизвестный тип проверки");
            }
            out.flush();
        }
    }
}
