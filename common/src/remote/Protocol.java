package remote;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Кодирование границ сообщений поверх TCP.
 * Каждый кадр содержит четыре байта длины, затем указанное число байтов тела.
 * Соединение может доставить кадр частями, поэтому получатель дочитывает его целиком.
 */
public final class Protocol {

    private static final int MAX_FRAME_LENGTH = 1024 * 1024;
    
    private Protocol() {}
    
    /**
     * Отправляет строку в поток.
     */
    public static void send(DataOutputStream out, String message) throws IOException {
        sendFrame(out, message.getBytes(StandardCharsets.UTF_8));
    }
    
    /**
     * Читает строку из потока.
     */
    public static String receive(DataInputStream in) throws IOException {
        return new String(receiveFrame(in), StandardCharsets.UTF_8);
    }

    public static void sendFrame(DataOutputStream out, byte[] data) throws IOException {
        checkLength(data.length);
        // Блокировка одного сокета охватывает заголовок и тело.
        // Так параллельная запись не вклинится в середину кадра.
        synchronized (out) {
            out.writeInt(data.length);
            out.write(data);
            out.flush();
        }
    }

    public static byte[] receiveFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        // Сначала проверяем длину из сети, затем выделяем память под тело.
        checkLength(length);
        byte[] data = new byte[length];
        // Одно чтение из сокета может вернуть только часть доступных байтов.
        in.readFully(data);
        return data;
    }

    private static void checkLength(int length) throws IOException {
        if (length < 0 || length > MAX_FRAME_LENGTH) {
            throw new IOException("Недопустимый размер сообщения: " + length);
        }
    }
}
