package remote;

import java.io.IOException;
import java.io.InputStream;

/**
 * Обработчик одного запроса агента. Сессия передаёт ему ввод и два канала
 * вывода. Конкретную реализацию выбирает точка входа приложения или тест.
 */
@FunctionalInterface
public interface CommandHandler {
    /**
     * Обрабатывает запрос и может отправлять вывод порциями до возвращения.
     *
     * @param request текст запроса, полученного от клиента
     * @param input байты ввода клиента для этого запроса
     * @param output каналы обычного вывода и ошибок
     * @return код завершения, который клиент получит в кадре FINISHED
     * @throws IOException при ошибке ввода или вывода
     * @throws InterruptedException при прерывании обработки
     */
    int handle(CommandRequest request, InputStream input, CommandOutput output)
            throws IOException, InterruptedException;
}
