package remote;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Кодирование событий локального упражнения с байтовыми потоками.
 * В теле внешнего кадра сначала идёт тег события, затем его данные.
 */
public final class SessionProtocol {
    private static final int TYPE_TAG_OFFSET = 0;
    private static final int TYPE_TAG_BYTES = Byte.BYTES;

    private SessionProtocol() {}

    /** Числовые теги согласованы между клиентом и агентом и записываются в протокол. */
    public enum Type {
        REQUEST(1), INPUT(2), INPUT_END(3), STDOUT(4), STDERR(5), FINISHED(6);

        private final int tag;

        Type(int tag) {
            this.tag = tag;
        }

        private static Type fromTag(int tag) throws IOException {
            for (Type type : values()) {
                if (type.tag == tag) {
                    return type;
                }
            }
            throw new IOException("Неизвестный тип сообщения: " + tag);
        }
    }

    public record Frame(Type type, byte[] payload) {
        /** Декодирует целое текстовое сообщение, например REQUEST. */
        public String text() {
            return new String(payload, StandardCharsets.UTF_8);
        }

        /** Читает четырёхбайтовый код завершения из события FINISHED. */
        public int exitCode() {
            if (type != Type.FINISHED) {
                throw new IllegalStateException("Код завершения присутствует только в FINISHED");
            }
            return ByteBuffer.wrap(payload).getInt();
        }
    }

    public static Frame receive(DataInputStream in) throws IOException {
        byte[] bytes = Protocol.receiveFrame(in);
        if (bytes.length < TYPE_TAG_BYTES) {
            throw new IOException("В сообщении отсутствует тип");
        }
        Type type = Type.fromTag(Byte.toUnsignedInt(bytes[TYPE_TAG_OFFSET]));
        checkPayload(type, bytes.length - TYPE_TAG_BYTES);
        // Для ввода и вывода сохраняем байты. Символ UTF-8 может пересечь границу кадра.
        return new Frame(type, Arrays.copyOfRange(bytes, TYPE_TAG_BYTES, bytes.length));
    }

    public static void send(DataOutputStream out, Type type, byte[] payload) throws IOException {
        checkPayload(type, payload.length);
        byte[] bytes = new byte[payload.length + TYPE_TAG_BYTES];
        bytes[TYPE_TAG_OFFSET] = (byte) type.tag;
        System.arraycopy(payload, 0, bytes, TYPE_TAG_BYTES, payload.length);
        Protocol.sendFrame(out, bytes);
    }

    public static void sendText(DataOutputStream out, Type type, String text) throws IOException {
        send(out, type, text.getBytes(StandardCharsets.UTF_8));
    }

    public static void sendFinished(DataOutputStream out, int exitCode) throws IOException {
        send(out, Type.FINISHED, ByteBuffer.allocate(Integer.BYTES).putInt(exitCode).array());
    }

    private static void checkPayload(Type type, int length) throws IOException {
        // Конец ввода передаётся пустым событием. Завершение запроса несёт целое число.
        if ((type == Type.INPUT_END && length != 0)
                || (type == Type.FINISHED && length != Integer.BYTES)) {
            throw new IOException("Недопустимая длина сообщения " + type);
        }
    }
}
