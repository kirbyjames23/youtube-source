package dev.lavalink.youtube.exceptions;

import dev.lavalink.youtube.clients.skeleton.Client;
import org.jetbrains.annotations.NotNull;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Wraps an exception with client context
 */
public class ClientException extends RuntimeException {
    private final Client client;

    public ClientException(@NotNull String message, @NotNull Client client, @NotNull Throwable cause) {
        super(String.format("Client [%s] failed: %s", client.getIdentifier(), message), cause);
        this.client = client;
    }

    @NotNull
    public boolean isForbidden() {
        return isForbidden(getCause());
    }

    public static boolean isForbidden(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            String message = cause.getMessage();
            if (message != null && (message.contains("status code: 403") ||
                message.contains("status code for search response: 403") ||
                message.contains("status code for search music response: 403"))) {
                return true;
            }
        }
        return false;
    }

    public Client getClient() {
        return client;
    }

    @NotNull
    public String getFormattedMessage() {
        StringWriter writer = new StringWriter();
        try (PrintWriter printer = new PrintWriter(writer)) {
            printer.print(this.getMessage());
            writeException(printer, this.getCause(), 3);
        }
        return writer.toString();
    }

    // Recursively iterate down the causes to our stored exceptions
    private void writeException(@NotNull PrintWriter printer, @NotNull Throwable throwable, int maxDepth) {
        StackTraceElement[] stackTrace = throwable.getStackTrace();

        for (int i = 0; i < Math.min(5, stackTrace.length); i++) {
            printer.println();
            printer.format("\tat %s", stackTrace[i]);
        }

        if (throwable.getCause() != null && maxDepth > 0) {
            printer.println();
            printer.print("Caused by: ");
            writeException(printer, throwable.getCause(), maxDepth - 1);
        }
    }
}