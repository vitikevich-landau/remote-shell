package remote;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Обработчик в рабочем JAR. Каждый запрос завершается исключением,
 * а AgentSession передаёт клиенту сообщение об отказе и код завершения.
 */
public final class RejectingCommandHandler implements CommandHandler {
    @Override
    public int handle(CommandRequest request, InputStream input, CommandOutput output) throws IOException {
        CommandResult result = handle(request);
        output.stdout(result.stdout().getBytes(StandardCharsets.UTF_8));
        output.stderr(result.stderr().getBytes(StandardCharsets.UTF_8));
        return 0;
    }

    CommandResult handle(CommandRequest request) {
        // Это входные данные сети. Здесь действует отказ для всех запросов.
        String command = request.command();
        throw new IllegalArgumentException("Произвольные команды запрещены");
    }

    record CommandResult(String stdout, String stderr) {}
}
