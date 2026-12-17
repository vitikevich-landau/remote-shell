package remote;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Ограниченный буфер ввода одного запроса. Поток сессии добавляет порции из
 * сети, а поток обработчика читает их как обычный {@link InputStream}.
 * При переполнении буфера добавление завершается ошибкой. Это ограничивает
 * память, пока обработчик читает медленно или занят другой операцией.
 */
final class RequestInputStream extends InputStream {
    private static final int MAX_PENDING_BYTES = 1024 * 1024;
    private static final int MAX_PENDING_CHUNKS = 256;

    // Один lock защищает очередь, позицию чтения, счётчик байтов и признак EOF.
    // Условие inputReady использует тот же lock для проверки и ожидания.
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition inputReady = lock.newCondition();
    private final ArrayDeque<byte[]> chunks = new ArrayDeque<>();
    private int firstOffset;
    private int pendingBytes;
    private boolean ended;

    void append(byte[] bytes) throws IOException {
        lock.lock();
        try {
            if (ended || bytes.length == 0) {
                return;
            }
            if (bytes.length > MAX_PENDING_BYTES - pendingBytes || chunks.size() == MAX_PENDING_CHUNKS) {
                throw new IOException("Буфер ввода запроса переполнен");
            }
            chunks.addLast(bytes);
            pendingBytes += bytes.length;
            inputReady.signal();
        } finally {
            lock.unlock();
        }
    }

    /** Завершает приём ввода, оставляя накопленные байты доступными для чтения. */
    void end() {
        lock.lock();
        try {
            ended = true;
            inputReady.signalAll();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int read() throws IOException {
        byte[] single = new byte[1];
        return read(single, 0, 1) == -1 ? -1 : Byte.toUnsignedInt(single[0]);
    }

    @Override
    public int read(byte[] destination, int offset, int length) throws IOException {
        Objects.checkFromIndexSize(offset, length, destination.length);
        if (length == 0) {
            return 0;
        }
        lock.lock();
        try {
            while (chunks.isEmpty() && !ended) {
                // await() освобождает lock, чтобы поток сессии мог добавить ввод
                // или сообщить об EOF. После пробуждения условие проверяется снова.
                inputReady.await();
            }
            if (chunks.isEmpty()) {
                return -1;
            }
            byte[] first = chunks.getFirst();
            // Если блок прочитан частично, следующий вызов продолжит с firstOffset.
            int count = Math.min(length, first.length - firstOffset);
            System.arraycopy(first, firstOffset, destination, offset, count);
            firstOffset += count;
            pendingBytes -= count;
            if (firstOffset == first.length) {
                chunks.removeFirst();
                firstOffset = 0;
            }
            return count;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Чтение ввода прервано");
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int available() {
        lock.lock();
        try {
            return pendingBytes;
        } finally {
            lock.unlock();
        }
    }

    @Override
    /** При отмене запроса отбрасывает накопленный ввод и будит ожидающего читателя. */
    public void close() {
        lock.lock();
        try {
            chunks.clear();
            firstOffset = 0;
            pendingBytes = 0;
            ended = true;
            inputReady.signalAll();
        } finally {
            lock.unlock();
        }
    }
}
