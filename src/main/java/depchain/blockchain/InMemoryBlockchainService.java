package depchain.blockchain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Minimal in-memory implementation for stage 1.
 *
 * Real consistency and ordering are delegated to the consensus layer.
 */
public class InMemoryBlockchainService implements BlockchainService {

    private final List<String> log = new ArrayList<>();

    @Override
    public synchronized void append(String value) {
        // TODO: translate this request into a Propose at the consensus layer.
    }

    @Override
    public synchronized void onDecide(String decidedValue) {
        log.add(decidedValue);
    }

    @Override
    public synchronized List<String> getAll() {
        return Collections.unmodifiableList(new ArrayList<>(log));
    }
}

