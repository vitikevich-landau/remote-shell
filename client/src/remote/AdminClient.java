package remote;

import java.io.BufferedReader;
import java.io.Console;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import javax.net.ssl.SSLSocket;

import static remote.AvailabilityProtocol.*;

/** Консоль проверки доступности агентов и штатного отказа. */
public final class AdminClient {
    private AdminClient() {}

    public static void main(String[] args) {
        try {
            int code = run(args);
            if (code != 0) {
                System.exit(code);
            }
        } catch (IOException | GeneralSecurityException | IllegalArgumentException failure) {
            System.err.println("Ошибка клиента: " + failure.getMessage());
            System.exit(1);
        }
    }

    private static int run(String[] args) throws IOException, GeneralSecurityException {
        String id = "";
        int position = 0;
        if (args.length >= 2 && args[0].equals("--agent") && validId(args[1])) {
            id = args[1];
            position = 2;
        }
        boolean single = args.length == position + 2 && args[position].equals("--interactive");
        if (!single && args.length != position) {
            System.err.println("Использование: AdminClient [--agent <ID>] [--interactive <запрос>]");
            return 2;
        }

        try (SSLSocket socket = connect(new Config(Path.of(".")), CLIENT)) {
            socket.setSoTimeout(2 * TIMEOUT_MS);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            if (single) {
                return request(in, out, id, args[position + 1]);
            }

            Console console = System.console();
            BufferedReader lines = new BufferedReader(new InputStreamReader(System.in));
            if (console != null) {
                console.printf("Клиент подключён. /agents — список агентов, exit — выход.%n");
            }
            int code = 0;
            while (true) {
                String line = console == null ? lines.readLine() : console.readLine("> ");
                if (line == null || line.strip().equalsIgnoreCase("exit") || line.strip().equalsIgnoreCase("quit")) {
                    return code;
                }
                if (!line.isBlank()) {
                    code = request(in, out, id, line);
                }
            }
        }
    }

    /** Обычная строка запускает проверку отказа. Её текст и содержимое stdin остаются локальными. */
    private static int request(DataInputStream in, DataOutputStream out, String id, String line) throws IOException {
        if (line.strip().equals("/agents")) {
            out.writeByte(LIST);
            out.flush();
            int count = in.readUnsignedByte();
            if (count > MAX_AGENTS) {
                throw new IOException("Некорректный размер списка агентов");
            }
            for (int i = 0; i < count; i++) {
                String name = in.readUTF();
                if (!validId(name)) {
                    throw new IOException("Недопустимый ID агента");
                }
                System.out.println(name + (in.readBoolean() ? " online" : " offline"));
            }
            return 0;
        }
        out.writeByte(CHECK);
        out.writeUTF(id);
        out.flush();
        switch (in.read()) {
            case DENIED -> {
                System.err.println("Произвольные команды запрещены");
                return 2;
            }
            case UNAVAILABLE -> System.err.println("Агент недоступен. Проверьте /agents");
            case AMBIGUOUS -> System.err.println("На связи несколько агентов. Укажите --agent <ID>");
            default -> throw new IOException("Не удалось получить ответ от Relay");
        }
        return 1;
    }
}
