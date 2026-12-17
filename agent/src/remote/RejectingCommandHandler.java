package remote;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Рабочий агент вызывает этот обработчик для проверки отказа. В локальном
 * упражнении AgentSession тот же отказ преобразуется в STDERR и FINISHED.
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
