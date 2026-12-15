package medical;

import com.google.gson.Gson;
import medical.model.Batch;
import medical.service.EquipmentSelection;
import medical.service.MaterialCheck;
import medical.service.ProductionData;
import medical.service.ProductionService;
import medical.service.Requirement;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProductionServiceTest {
    private ProductionService service;
    private Batch batch;

    @BeforeEach
    void loadDemoData() throws IOException {
        try (Reader reader = Files.newBufferedReader(Paths.get("src/demo_data.json"), StandardCharsets.UTF_8)) {
            service = new ProductionService(new Gson().fromJson(reader, ProductionData.class));
        }
        batch = service.registerBatch(1, 1000, "2026-11-03", 1);
    }

    @Test
    void calculatesMaterialRequirementsFromSpecification() {
        List<Requirement> requirements = service.calculateRequirements(batch);

        assertEquals(3, requirements.size());
        assertEquals(2000.0, requirements.get(0).getAmount());
        assertEquals(1000.0, requirements.get(1).getAmount());
        assertEquals(1000.0, requirements.get(2).getAmount());
    }

    @Test
    void acceptsSufficientMaterialStock() {
        assertTrue(service.checkMaterials(service.calculateRequirements(batch)).isReady());
    }

    @Test
    void reportsFullDeficitForUnknownMaterial() {
        MaterialCheck result = service.checkMaterials(Collections.singletonList(new Requirement(999, 10)));

        assertFalse(result.isReady());
        assertEquals(10.0, result.getItems().get(0).getDeficit());
    }

    @Test
    void rejectsEmptyRequirements() {
        assertThrows(IllegalArgumentException.class, () -> service.checkMaterials(Collections.emptyList()));
    }

    @Test
    void selectsEquipmentOnlyOnceForRepeatedType() {
        EquipmentSelection result = service.selectEquipment(Arrays.asList("Литьё", "Литьё"), batch.getId());

        assertFalse(result.isReady());
        assertEquals(Collections.singletonList(1), result.getSelected());
    }

    @Test
    void rejectsDuplicateEquipmentAssignmentWithoutChanges() {
        assertThrows(IllegalArgumentException.class,
                () -> service.assignEquipment(batch.getId(), Arrays.asList(1, 1)));
        assertTrue(service.assignmentsFor(batch.getId()).isEmpty());
    }

    @Test
    void rejectsLaunchWhenLastProtocolAtSameTimeIsNegative() {
        service.assignEquipment(batch.getId(), Arrays.asList(1, 2));
        service.addControlProtocol(batch.getId(), 3, "2026-11-03T09:30:00", "Соответствует", "");
        service.addControlProtocol(batch.getId(), 3, "2026-11-03T09:30", "Не соответствует", "");

        assertThrows(IllegalArgumentException.class,
                () -> service.recordBatchLaunch(batch.getId(), "2026-11-03T10:00:00"));
        assertEquals("Подготовка", batch.getStatus());
    }

    @Test
    void releasesAssignedEquipmentWhenBatchIsDelayed() {
        service.assignEquipment(batch.getId(), Arrays.asList(1, 2));

        service.recordDelay(batch.getId(), 3, "2026-11-03T10:00:00", "Контроль не пройден", "2026-11-04");

        assertTrue(service.assignmentsFor(batch.getId()).isEmpty());
        assertEquals("Перенесена", batch.getStatus());
    }
}
