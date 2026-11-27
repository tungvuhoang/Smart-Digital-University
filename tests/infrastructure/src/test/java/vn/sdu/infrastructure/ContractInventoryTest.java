package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ContractInventoryTest {
    @Test
    void allRequiredContractsPresent() throws Exception {
        Path contracts = Path.of(System.getProperty("sdu.repository.root"), "contracts");
        for (String service : List.of("student", "catalog", "enrollment", "billing", "integration", "analytics")) {
            requireFile(contracts.resolve("openapi/" + service + "-v1.yaml"));
        }
        for (String file : List.of("asyncapi/university-events-v1.yaml", "wsdl/accounting-v1.wsdl", "xsd/accounting-v1.xsd")) {
            requireFile(contracts.resolve(file));
        }
        EventContractTest.verifyInventory();
    }

    private static void requireFile(Path file) throws Exception {
        assertTrue(Files.isRegularFile(file) && Files.size(file) > 0, file::toString);
    }
}
