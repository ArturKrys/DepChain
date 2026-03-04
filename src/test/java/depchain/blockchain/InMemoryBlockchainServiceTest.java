package depchain.blockchain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InMemoryBlockchainServiceTest {

    @Test
    void appendsDecidedValuesInOrder() {
        InMemoryBlockchainService service = new InMemoryBlockchainService();
        service.onDecide("a");
        service.onDecide("b");

        assertEquals(2, service.getAll().size());
        assertEquals("a", service.getAll().get(0));
        assertEquals("b", service.getAll().get(1));
    }
}

