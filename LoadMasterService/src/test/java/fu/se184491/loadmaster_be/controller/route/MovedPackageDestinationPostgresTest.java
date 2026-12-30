package fu.se184491.loadmaster_be.controller.route;

import com.jayway.jsonpath.JsonPath;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus;
import fu.se184491.loadmaster_be.entity.Customer;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.optimization.LoadPlan;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.entity.optimization.PackagePlacement;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementDestination;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Kiện đổi yêu cầu giao thì điểm đến của nó đổi theo, nên vào chuyến vẫn ghép đúng một điểm giao. */
class MovedPackageDestinationPostgresTest extends StopOrderPostgresTestBase {

    @Autowired
    CargoPackageRepository cargoPackageRepository;
    @Autowired
    LoadPlanRepository loadPlanRepository;

    @Test
    void aPackageMovedToAnotherRequirementFollowsItsDestination() throws Exception {
        Fixture fixture = draftTrip(0);
        Long first = requirement(fixture, "Kho A");
        Long second = requirement(fixture, "Kho B");
        Long cargo = cargoAt(fixture, first, "Kho A");

        setPackages(fixture, first, List.of()).andExpect(status().isOk());
        assertThat(destinationOf(cargo)).isNull();
        setPackages(fixture, second, List.of(cargo)).andExpect(status().isOk());
        assertThat(destinationOf(cargo)).isEqualTo(destinationIds(second).get(0));
        assignRequirement(fixture, second).andExpect(status().is2xxSuccessful());

        assertCargoOfOnlyStop(fixture, cargo);
        Long plan = planOf(fixture, cargo);
        assertThat(inTransaction(() -> loadPlanRepository.markStaleWhereTripDiffers(fixture.tripId()))).isZero();
        assertThat(loadPlanStale(plan)).isFalse();
    }

    /** Yêu cầu mới tạo từ kiện từng thuộc yêu cầu khác. */
    @Test
    void aRequirementCreatedWithAMovedPackageTakesOverItsDestination() throws Exception {
        Fixture fixture = draftTrip(0);
        Long first = requirement(fixture, "Kho A");
        Long cargo = cargoAt(fixture, first, "Kho A");
        jdbc.update("delete from delivery_requirement_packages where package_id = ?", cargo);

        Long created = createRequirement(fixture, "Kho C", cargo);

        assertThat(destinationOf(cargo)).isEqualTo(destinationIds(created).get(0));
    }

    /** Yêu cầu nhiều điểm: kiện ghép theo địa chỉ ghi trên kiện. */
    @Test
    void aPackageJoiningARequirementWithSeveralDestinationsIsMatchedByAddress() throws Exception {
        Fixture fixture = draftTrip(0);
        Long first = requirement(fixture, "Kho A");
        Long second = requirement(fixture, "Kho B", "Kho C");
        Long cargo = cargoAt(fixture, first, "kho c");

        setPackages(fixture, first, List.of()).andExpect(status().isOk());
        setPackages(fixture, second, List.of(cargo)).andExpect(status().isOk());

        assertThat(destinationOf(cargo)).isEqualTo(destinationIds(second).get(1));
    }

    /** Sửa tập kiện mà kiện vẫn ở lại: điểm đến giữ nguyên, kể cả khi địa chỉ trên kiện không khớp điểm nào. */
    @Test
    void aPackageStayingInItsRequirementKeepsItsDestination() throws Exception {
        Fixture fixture = draftTrip(0);
        Long requirement = requirement(fixture, "Kho A", "Kho B");
        Long cargo = cargoAt(fixture, requirement, "địa chỉ khác");
        Long kept = destinationIds(requirement).get(1);
        jdbc.update("update packages set requirement_destination_id = ? where id = ?", kept, cargo);
        Long added = freeCargo(fixture, "Kho A");

        setPackages(fixture, requirement, List.of(cargo, added)).andExpect(status().isOk());

        assertThat(destinationOf(cargo)).isEqualTo(kept);
        assertThat(destinationOf(added)).isEqualTo(destinationIds(requirement).get(0));
    }

    /** Kiện đã chuyển từ trước còn mang điểm của yêu cầu cũ: sửa yêu cầu, hoặc đưa vào chuyến, là ghép lại. */
    @Test
    void aPackageLeftWithAnotherRequirementsDestinationIsRepaired() throws Exception {
        Fixture fixture = draftTrip(0);
        Long old = destinationIds(requirement(fixture, "Kho A")).get(0);
        Long edited = requirement(fixture, "Kho B");
        Long assigned = requirement(fixture, "Kho C");
        Long cargoOfEdited = cargoAt(fixture, edited, "Kho A");
        Long cargoOfAssigned = cargoAt(fixture, assigned, "Kho A");
        jdbc.update("update packages set requirement_destination_id = ? where id in (?, ?)", old, cargoOfEdited,
                cargoOfAssigned);

        edit(fixture, edited, "{\"note\":\"Gọi trước\"}").andExpect(status().isOk());
        assignRequirement(fixture, assigned).andExpect(status().is2xxSuccessful());

        assertThat(destinationOf(cargoOfEdited)).isEqualTo(destinationIds(edited).get(0));
        assertThat(destinationOf(cargoOfAssigned)).isEqualTo(destinationIds(assigned).get(0));
        assertCargoOfOnlyStop(fixture, cargoOfAssigned);
    }

    /** Gỡ yêu cầu khỏi chuyến không đổi kiện của yêu cầu, nên điểm đến của kiện cũng giữ nguyên. */
    @Test
    void aRequirementTakenOffTheTripKeepsItsPackagesDestination() throws Exception {
        Fixture fixture = draftTrip(0);
        Long requirement = requirement(fixture, "Kho A");
        Long cargo = cargoAt(fixture, requirement, "Kho A");
        assignRequirement(fixture, requirement).andExpect(status().is2xxSuccessful());

        mockMvc.perform(delete("/api/trips/{trip}/delivery-requirements/{requirement}", fixture.tripId(), requirement)
                .with(as(fixture.dispatcher(), "DISPATCHER"))).andExpect(status().is2xxSuccessful());

        assertThat(destinationOf(cargo)).isEqualTo(destinationIds(requirement).get(0));
    }

    // ---------- dữ liệu ----------

    /** Yêu cầu giao đang chờ, mỗi địa chỉ một điểm đến theo đúng thứ tự. */
    private Long requirement(Fixture fixture, String... addresses) {
        return inTransaction(() -> {
            DeliveryRequirement added = DeliveryRequirement.builder()
                    .company(entityManager.getReference(Company.class, fixture.companyId())).region(Region.I)
                    .destination(addresses[0]).deadline(DEPARTURE.plusDays(1)).expectedPackageCount(1).build();
            for (String address : addresses) {
                added.getDestinations().add(DeliveryRequirementDestination.builder().requirement(added)
                        .sequenceNo(added.getDestinations().size() + 1).stopName(address).address(address).build());
            }
            entityManager.persist(added);
            return added.getId();
        });
    }

    private Long freeCargo(Fixture fixture, String address) {
        return inTransaction(() -> {
            CargoPackage cargo = CargoPackage.builder().company(entityManager.getReference(Company.class, fixture.companyId()))
                    .trackingBarcode("MPD-" + UUID.randomUUID().toString().substring(0, 12)).destination(address)
                    .actualLength(new BigDecimal("1000")).actualWidth(new BigDecimal("1000"))
                    .actualHeight(new BigDecimal("1000")).actualWeightKg(new BigDecimal("100"))
                    .status(PackageStatus.PENDING).build();
            entityManager.persist(cargo);
            return cargo.getId();
        });
    }

    /** Một kiện của yêu cầu, gắn điểm đến đầu tiên của yêu cầu đó. */
    private Long cargoAt(Fixture fixture, Long requirement, String address) {
        Long cargo = freeCargo(fixture, address);
        jdbc.update("insert into delivery_requirement_packages (delivery_requirement_id, package_id) values (?, ?)",
                requirement, cargo);
        jdbc.update("update packages set requirement_destination_id = ? where id = ?", destinationIds(requirement).get(0),
                cargo);
        return cargo;
    }

    private Long createRequirement(Fixture fixture, String destination, Long cargo) throws Exception {
        Long customer = inTransaction(() -> {
            Customer added = Customer.builder().company(entityManager.getReference(Company.class, fixture.companyId()))
                    .name("Siêu thị Minh Phát").contactPhone("0900000000").address(destination).build();
            entityManager.persist(added);
            return added.getId();
        });
        String body = "{\"customerId\":" + customer + ",\"destination\":\"" + destination
                + "\",\"deadline\":\"2099-10-04T08:00:00\",\"priority\":\"NORMAL\",\"expectedPackageCount\":1,"
                + "\"packageIds\":[" + cargo + "]}";
        String response = mockMvc.perform(post("/api/delivery-requirements")
                        .with(jwt().jwt(token -> token.subject(fixture.dispatcher()))
                                .authorities(() -> "DELIVERY_DEMAND_MANAGE"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is2xxSuccessful()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(response, "$.data.id")).longValue();
    }

    private ResultActions setPackages(Fixture fixture, Long requirement, List<Long> packages) throws Exception {
        return edit(fixture, requirement, "{\"packageIds\":" + packages + "}");
    }

    private ResultActions edit(Fixture fixture, Long requirement, String body) throws Exception {
        return mockMvc.perform(patch("/api/delivery-requirements/{id}", requirement)
                .with(as(fixture.dispatcher(), "DISPATCHER")).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    // ---------- đọc lại ----------

    private Long destinationOf(Long cargo) {
        return jdbc.queryForObject("select requirement_destination_id from packages where id = ?", Long.class, cargo);
    }

    private List<Long> destinationIds(Long requirement) {
        return jdbc.queryForList("select id from delivery_requirement_destinations where delivery_requirement_id = ? "
                + "order by sequence_no", Long.class, requirement);
    }

    /** Điểm giao duy nhất của chuyến có đúng kiện này, và bộ tối ưu nhận đúng một kiện. */
    private void assertCargoOfOnlyStop(Fixture fixture, Long cargo) {
        assertThat(cargoPackageRepository.findByRequirementStopId(savedOrder(fixture).get(0)))
                .extracting(CargoPackage::getId).containsExactly(cargo);
        assertThat(cargoPackageRepository.countPackagesSentToOptimizer(fixture.tripId())).isEqualTo(1);
    }

    /** Phương án của lần chạy đã xong, xếp kiện vào điểm giao duy nhất của chuyến. */
    private Long planOf(Fixture fixture, Long cargo) {
        Long stop = savedOrder(fixture).get(0);
        return inTransaction(() -> {
            OptimizationJob job = OptimizationJob.builder().trip(entityManager.find(Trip.class, fixture.tripId()))
                    .jobUuid(UUID.randomUUID().toString()).status(OptimizationJobStatus.COMPLETED).build();
            entityManager.persist(job);
            LoadPlan plan = LoadPlan.builder().job(job).planName("Phương án A").approved(false).version(1).build();
            entityManager.persist(plan);
            entityManager.persist(PackagePlacement.builder().loadPlan(plan)
                    .cargoPackage(entityManager.find(CargoPackage.class, cargo))
                    .stopZone(entityManager.find(DeliveryStop.class, stop)).posX(0).posY(0).posZ(0).packedLength(1000)
                    .packedWidth(1000).packedHeight(1000).rotationType(0).stepSequence(1).pinned(false).build());
            return plan.getId();
        });
    }
}
