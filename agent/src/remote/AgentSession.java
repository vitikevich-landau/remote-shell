package remote;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import static remote.SessionProtocol.Type.STDERR;
import static remote.SessionProtocol.Type.STDOUT;

/**
 * Локальное упражнение с потоками в одном подключении. Поток сессии продолжает читать сетевые
 * кадры, пока отдельный виртуальный поток выполняет активный запрос. Поэтому
 * клиент может одновременно получать вывод и передавать ввод. Следующий
 * запрос принимается после освобождения места активного запроса.
 */
public final class AgentSession {
    private static final int OUTPUT_CHUNK_SIZE = 16 * 1024;
    private static final int REJECTED_EXIT_CODE = 2;
    private static final int FAILED_EXIT_CODE = 1;

    private final CommandHandler handler;

    public AgentSession(CommandHandler handler) {
        this.handler = Objects.requireNonNull(handler);
    }

    /**
     * Обслуживает и закрывает переданный сокет. При завершении чтения
     * останавливает приём ввода активного запроса и подаёт сигнал прерывания
     * его обработчику.
     *
     * @param socket принятое подключение
     * @throws IOException при нарушении протокола или ошибке соединения
     */
    public void run(Socket socket) throws IOException {
        try (socket;
             DataInputStream in = new DataInputStream(socket.getInputStream());
             DataOutputStream out = new DataOutputStream(socket.getOutputStream())) {
            Connection connection = new Connection(socket, out);
            try {
                while (true) {
                    // Приём ждёт полного кадра. Обработчик запроса в это время
                    // может читать уже полученный ввод и отправлять свой вывод.
                    connection.receive(SessionProtocol.receive(in));
                }
            } catch (EOFException ignored) {
                // Клиент закрыл подключение.
            } finally {
                connection.cancel();
            }
        }
    }

    private final class Connection {
        private final Socket socket;
        private final DataOutputStream out;
        // Поток сессии назначает и отменяет запрос, а поток обработчика
        // освобождает его место. Проверка ссылки сохраняет запись о новом запросе,
        // если старый обработчик ещё завершает работу.
        private final AtomicReference<ActiveCommand> active = new AtomicReference<>();

        private Connection(Socket socket, DataOutputStream out) {
            this.socket = socket;
            this.out = out;
        }

        private void receive(SessionProtocol.Frame frame) throws IOException {
            switch (frame.type()) {
                case REQUEST -> start(new CommandRequest(frame.text()));
                case INPUT -> {
                    ActiveCommand command = active.get();
                    if (command != null) {
                        command.input.append(frame.payload());
                    }
                }
                case INPUT_END -> {
                    ActiveCommand command = active.get();
                    if (command != null) {
                        // Уже принятые байты остаются доступными перед EOF.
                        command.input.end();
                    }
                }
                default -> throw new IOException("Недопустимый кадр от клиента: " + frame.type());
            }
        }

        private void start(CommandRequest request) throws IOException {
            ActiveCommand command = new ActiveCommand(request);
            if (!active.compareAndSet(null, command)) {
                throw new IOException("Предыдущий запрос ещё выполняется");
            }
            command.worker.start();
        }

        private void execute(CommandRequest request, ActiveCommand command) {
            try {
                int exitCode;
                try {
                    exitCode = handler.handle(request, command.input, new NetworkOutput());
                } catch (IllegalArgumentException e) {
                    // Отказ самого обработчика становится ответом запроса.
                    // Соединение остаётся открытым для следующего запроса.
                    String message = e.getMessage();
                    SessionProtocol.sendText(out, STDERR, message == null ? "Запрос отклонён" : message);
                    exitCode = REJECTED_EXIT_CODE;
                } catch (IOException | RuntimeException e) {
                    SessionProtocol.sendText(out, STDERR, "Ошибка обработки запроса");
                    exitCode = FAILED_EXIT_CODE;
                }

                synchronized (out) {
                    // Освобождаем место до FINISHED, чтобы клиент мог отправить
                    // следующий запрос сразу после получения статуса. Запись
                    // любого его кадра ждёт освобождения того же монитора out.
                    if (active.compareAndSet(command, null)) {
                        SessionProtocol.sendFinished(out, exitCode);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                closeSocket();
            } catch (IOException ignored) {
                closeSocket();
            } finally {
                if (active.compareAndSet(command, null)) {
                    // Если запрос всё ещё числится активным, штатное завершение
                    // не состоялось. Закрытие сокета выводит читателя из ожидания.
                    closeSocket();
                }
                command.input.close();
            }
        }

        private void closeSocket() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Соединение уже непригодно для обмена кадрами.
            }
        }

        private void cancel() {
            ActiveCommand previous = active.getAndSet(null);
            if (previous != null) {
                // close() будит читателя буфера ввода, а interrupt() сообщает
                // об отмене обработчику, если он ждёт другую операцию.
                previous.input.close();
                previous.worker.interrupt();
            }
        }

        private final class ActiveCommand {
            private final RequestInputStream input = new RequestInputStream();
            private final Thread worker;

            private ActiveCommand(CommandRequest request) {
                worker = Thread.ofVirtual().unstarted(() -> execute(request, this));
            }
        }

        private final class NetworkOutput implements CommandOutput {
            @Override
            public void stdout(byte[] bytes) throws IOException {
                send(STDOUT, bytes);
            }

            @Override
            public void stderr(byte[] bytes) throws IOException {
                send(STDERR, bytes);
            }

            private void send(SessionProtocol.Type type, byte[] bytes) throws IOException {
                // Большой фрагмент делим на кадры с ограниченным размером.
                // Границы кадров не обязаны совпадать с границами символов.
                for (int offset = 0; offset < bytes.length;) {
                    int end = offset + Math.min(bytes.length - offset, OUTPUT_CHUNK_SIZE);
                    byte[] chunk = offset == 0 && end == bytes.length
                            ? bytes
                            : Arrays.copyOfRange(bytes, offset, end);
                    SessionProtocol.send(out, type, chunk);
                    offset = end;
                }
            }
        }
    }
}
