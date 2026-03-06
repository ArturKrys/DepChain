package depchain.client;

import java.util.concurrent.CompletableFuture;

/**
 * Client library (project_details): translates application calls into requests to the service.
 * Interface &lt;append, string&gt;; gap to BFT Init/Propose/Decide is a design decision.
 */
public interface ClientLibrary {

    /**
     * Asynchronously append a string to the blockchain.
     * The returned future should complete when the request is decided.
     */
    CompletableFuture<Void> append(String value);
}

