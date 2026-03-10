package depchain.blockchain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Minimal in-memory implementation for stage 1 (project_details).
 * Keeps an array of append-only strings; onDecide upcall from consensus (Decide primitive).
 */
public class InMemoryBlockchainService implements BlockchainService {

    private final List<String> log = new ArrayList<>();
    private volatile Consumer<String> proposer;

    /** Set by NodeServer: called when a value should be proposed to consensus. */
    public void setProposer(Consumer<String> proposer) {
        this.proposer = proposer;
    }

    @Override
    public synchronized void append(String value) {
        if (proposer != null) {
            proposer.accept(value);
        }
    }

    @Override
    public synchronized void onDecide(String decidedValue) {
        log.add(decidedValue);
        String s = new String("[DEBUG - onDecide] Blockchain: ");
        for (String l : log) s += l + " ";
        System.out.println(s);
    }

    @Override
    public synchronized List<String> getAll() {
        return Collections.unmodifiableList(new ArrayList<>(log));
    }
}

