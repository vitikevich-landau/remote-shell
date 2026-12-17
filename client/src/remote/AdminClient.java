package remote;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Точка входа клиента. Выбирает построчный режим или ввод для одного
 * интерактивного запроса и передаёт сетевой обмен классу ClientSession.
 */
public class AdminClient {
    private static final int CLIENT_ERROR_EXIT_CODE = 1;
    private static final int INVALID_ARGUMENTS_EXIT_CODE = 2;
    private static final int INPUT_CHUNK_SIZE = 4 * 1024;

    public static void main(String[] args) {
        try {
            int exitCode = run(args);
            if (exitCode != 0) {
                System.exit(exitCode);
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("Ошибка клиента: " + e.getMessage());
            System.exit(CLIENT_ERROR_EXIT_CODE);
        }
    }

    private static int run(String[] args) throws IOException {
        boolean interactiveRequest = args.length == 2 && args[0].equals("--interactive");
        if (args.length != 0 && !interactiveRequest) {
            System.err.println("Использование: AdminClient [--interactive <запрос>]");
            return INVALID_ARGUMENTS_EXIT_CODE;
        }

        // Служебное сообщение о конфиге засорило бы stdout при перенаправлении.
        Config.load(false);
        String relayHost = Config.get("admin.relay.host");
        int relayPort = Config.getInt("admin.relay.port");
        String secret = Config.get("auth.secret");
        try (ClientSession session = new ClientSession(relayHost, relayPort, secret)) {
            return interactiveRequest ? runWithInput(session, args[1]) : runCommandLoop(session);
        }
    }

    private static int runCommandLoop(ClientSession session) throws IOException {
        Console console = System.console();
        BufferedReader commands = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        if (console != null) {
            console.printf("Клиент подключён. Команда exit завершает работу.%n");
        }
        int exitCode = 0;
        while (true) {
            String command = console != null ? console.readLine("> ") : commands.readLine();
            if (command == null) {
                return exitCode;
            }
            // Обрезанная копия нужна для местных команд и проверки пустой строки.
            // В сеть отправляем исходный текст с его пробелами.
            String control = command.strip();
            if (control.equalsIgnoreCase("exit") || control.equalsIgnoreCase("quit")) {
                return exitCode;
            }
            if (control.isEmpty()) {
                continue;
            }

            session.request(command);
            // В построчном режиме вся строка уже введена. Дополнительного ввода по запросу нет.
            session.endInput();
            exitCode = session.receive(System.out, System.err);
            if (console != null) {
                console.printf("%n");
            }
        }
    }

    private static int runWithInput(ClientSession session, String command) throws IOException {
        session.request(command);
        AtomicReference<IOException> inputFailure = new AtomicReference<>();
        Thread input = new Thread(() -> forwardInput(session, inputFailure), "client-input");
        // Можно дождаться ответа и закончить процесс, даже если чтение клавиатуры ещё ждёт байты.
        input.setDaemon(true);
        input.start();
        try {
            return session.receive(System.out, System.err);
        } catch (IOException e) {
            // При сбое в потоке ввода показываем первичную причину.
            // Ошибка чтения из закрытого сокета сохраняется как дополнительная.
            IOException failure = inputFailure.get();
            if (failure != null) {
                failure.addSuppressed(e);
                throw failure;
            }
            throw e;
        }
    }

    private static void forwardInput(ClientSession session, AtomicReference<IOException> failure) {
        byte[] buffer = new byte[INPUT_CHUNK_SIZE];
        try {
            int count;
            // Читаем ровно те байты и порции, которые даёт терминал или канал stdin.
            // Когда клавиша становится доступной, определяется настройками терминала.
            while ((count = System.in.read(buffer)) != -1) {
                session.input(Arrays.copyOf(buffer, count));
            }
            session.endInput();
        } catch (IOException e) {
            failure.set(e);
            try {
                // Закрытие сокета выводит основной поток из ожидания следующего кадра.
                session.close();
            } catch (IOException closeError) {
                e.addSuppressed(closeError);
            }
        }
    }
}
