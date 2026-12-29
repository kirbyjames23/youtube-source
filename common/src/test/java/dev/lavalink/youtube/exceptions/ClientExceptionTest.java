package dev.lavalink.youtube.exceptions;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientExceptionTest {
    @Test
    void identifiesDeniedSearchAndStreamRequestsWithoutConfusingOtherErrors() {
        for (String message : new String[] {
            "Invalid status code for search music response: 403",
            "Invalid status code for search response: 403",
            "Not success status code: 403"
        }) {
            assertTrue(ClientException.isForbidden(new RuntimeException(new IOException(message))));
        }
        assertFalse(ClientException.isForbidden(new IOException("Not success status code: 400")));
        assertFalse(ClientException.isForbidden(new IOException("Video 403 not found")));
    }
}
