package depchain.client;

import java.util.concurrent.CompletableFuture;

/**
 * Client-side library API (Step 6).
 *
 * Provides a simple interface <append, string> that applications use to
 * submit requests to the service and wait for confirmation.
 */
public interface ClientLibrary {

    /**
     * Asynchronously append a string to the blockchain.
     * The returned future should complete when the request is decided.
     */
    CompletableFuture<Void> append(String value);
}

