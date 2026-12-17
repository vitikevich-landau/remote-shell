package remote.integration;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Накопитель байтов для теста, который наблюдает за выводом, пока запрос ещё выполняется.
 * Поток приёма пополняет буфер, а поток теста ждёт появления нужного фрагмента.
 */
final class ObservedOutput extends OutputStream {
    private final ByteArrayOutputStream contents = new ByteArrayOutputStream();

    @Override
    public synchronized void write(int value) {
        contents.write(value);
        notifyAll();
    }

    @Override
    public synchronized void write(byte[] buffer, int offset, int length) {
        contents.write(buffer, offset, length);
        notifyAll();
    }

    synchronized byte[] bytes() {
        return contents.toByteArray();
    }

    synchronized int await(String text, int start) throws InterruptedException {
        // Срок ожидания один на всю операцию. Новые порции данных не продлевают его.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        byte[] expected = text.getBytes(StandardCharsets.UTF_8);
        while (true) {
            byte[] observed = contents.toByteArray();
            int position = indexOf(observed, expected, start);
            if (position >= 0) {
                // Следующий поиск можно начать после найденного фрагмента и дождаться новой перерисовки.
                return position + expected.length;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return fail("Did not receive " + text + " after byte " + start
                        + " in " + contents.toString(StandardCharsets.UTF_8));
            }
            // Ожидание освобождает монитор. Запись вызывает notifyAll(), после чего проверка повторяется.
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle, int start) {
        for (int position = start; position <= haystack.length - needle.length; position++) {
            int length = 0;
            while (length < needle.length && haystack[position + length] == needle[length]) {
                length++;
            }
            if (length == needle.length) {
                return position;
            }
        }
        return -1;
    }
}
