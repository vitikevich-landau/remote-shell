package remote;

import java.io.IOException;

/**
 * Раздельные каналы вывода обработчика. Сессия отправляет полученные байты
 * в кадрах STDOUT и STDERR по мере записи. Выбор тега кадра, завершение
 * запроса и запись в сокет берёт на себя сессия.
 */
public interface CommandOutput {
    /** Передаёт очередную порцию обычного вывода. */
    void stdout(byte[] bytes) throws IOException;

    /** Передаёт очередную порцию диагностического вывода. */
    void stderr(byte[] bytes) throws IOException;
}
