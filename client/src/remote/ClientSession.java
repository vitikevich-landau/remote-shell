package remote;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Клиентское соединение с посредником. На запрос допускается один вызов
 * {@link #receive(OutputStream, OutputStream)}. Другой поток может одновременно
 * передавать ввод для этого запроса.
 */
public final class ClientSession implements AutoCloseable {
    private static final String AUTH_PREFIX = "AUTH:";

    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    // Один монитор охраняет флаги запроса и порядок событий от клиента.
    private final Object writeLock = new Object();
    private boolean requestActive;
    private boolean inputEnded;

    public ClientSession(String host, int port, String secret) throws IOException {
        socket = new Socket(host, port);
        try {
            in = new DataInputStream(socket.getInputStream());
            out = new DataOutputStream(socket.getOutputStream());
            String challenge = Protocol.receive(in);
            if (!challenge.startsWith(AUTH_PREFIX)) {
                throw new IOException("Сервер не прислал запрос авторизации");
            }
            // Relay проверяет ответ на одноразовый вызов. Секрет целиком по сети не отправляется.
            String nonce = challenge.substring(AUTH_PREFIX.length());
            Protocol.send(out, sha256(nonce + secret));
        } catch (IOException | RuntimeException e) {
            try {
                socket.close();
            } catch (IOException closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    /** Начинает очередной запрос после FINISHED по предыдущему. */
    public void request(String command) throws IOException {
        synchronized (writeLock) {
            if (requestActive) {
                throw new IllegalStateException("Дождитесь завершения текущего запроса");
            }
            SessionProtocol.sendText(out, SessionProtocol.Type.REQUEST, command);
            requestActive = true;
            inputEnded = false;
        }
    }

    /** Передаёт порцию ввода активному запросу, если его ввод ещё открыт. */
    public void input(byte[] bytes) throws IOException {
        synchronized (writeLock) {
            if (requestActive && !inputEnded && bytes.length != 0) {
                SessionProtocol.send(out, SessionProtocol.Type.INPUT, bytes);
            }
        }
    }

    /** Сообщает обработчику о конце ввода, сохраняя соединение для ответа. */
    public void endInput() throws IOException {
        synchronized (writeLock) {
            if (requestActive && !inputEnded) {
                SessionProtocol.send(out, SessionProtocol.Type.INPUT_END, new byte[0]);
                inputEnded = true;
            }
        }
    }

    /** Читает ответ активного запроса и передаёт порции байтов сразу по мере получения. */
    public int receive(OutputStream stdout, OutputStream stderr) throws IOException {
        synchronized (writeLock) {
            if (!requestActive) {
                throw new IllegalStateException("Нет активного запроса");
            }
        }

        while (true) {
            // Читаем сокет без writeLock, чтобы другой поток мог одновременно отправить INPUT.
            SessionProtocol.Frame frame = SessionProtocol.receive(in);
            switch (frame.type()) {
                case STDOUT -> writeAndFlush(stdout, frame.payload());
                case STDERR -> writeAndFlush(stderr, frame.payload());
                case FINISHED -> {
                    int exitCode = frame.exitCode();
                    synchronized (writeLock) {
                        requestActive = false;
                    }
                    return exitCode;
                }
                default -> throw new IOException("Неожиданный тип ответа: " + frame.type());
            }
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }

    private static void writeAndFlush(OutputStream stream, byte[] bytes) throws IOException {
        // Не декодируем каждый кадр отдельно. Терминал или файл получает исходные байты.
        stream.write(bytes);
        stream.flush();
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 недоступен", e);
        }
    }
}
