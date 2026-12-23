package fu.se184491.loadmaster_be.security;

import fu.se184491.loadmaster_be.controller.optimization.LoadingOptimizationController;
import fu.se184491.loadmaster_be.service.optimization.*;
import fu.se184491.loadmaster_be.service.optimization.capacity.TripCapacityCheck;
import fu.se184491.loadmaster_be.client.OptimizationClient;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.constant.optimization.*;
import fu.se184491.loadmaster_be.exception.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(LoadingOptimizationController.class)
@Import({TestJwtSupport.class,OptimizationSubmissionService.class})
class OptimizationSubmissionSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean LoadingOptimizationService loading;
    @MockitoBean LoadPlanQueryService plans;
    @MockitoBean OptimizationAdmissionService admission;
    @MockitoBean OptimizationAccess optimizationAccess;
    @MockitoBean OptimizationClient client;
    @MockitoBean OptimizationTimeLimitPolicy timeLimits;
    @org.junit.jupiter.api.BeforeEach void sixtySecondsPerRun() { when(timeLimits.secondsForTrip(anyLong())).thenReturn(60); }
    @Test void anonymousCannotCreateAnAction() throws Exception {
        mvc.perform(post("/api/trips/7/optimize-loading")).andExpect(status().isUnauthorized());
        verifyNoInteractions(admission,client);
    }
    @Test void driverCannotCreateAnAction() throws Exception {
        mvc.perform(post("/api/trips/7/optimize-loading").header("Idempotency-Key","driver-action")
            .header("Authorization","Bearer "+TestJwtSupport.userToken("u","DRIVER")))
            .andExpect(status().isForbidden());
        verifyNoInteractions(admission,client);
    }
    @Test void dispatcherPassesIdempotencyKeyAndReceivesSameContractJobId() throws Exception {
        when(admission.reserve(7L,null,OptimizationObjective.MAX_VOLUME,60,null,"retry-key"))
            .thenReturn(OptimizationJob.builder().jobUuid("authorized-job").status(OptimizationJobStatus.PENDING).build());
        mvc.perform(post("/api/trips/7/optimize-loading").header("Idempotency-Key","retry-key")
            .header("Authorization","Bearer "+TestJwtSupport.userToken("u","DISPATCHER")))
            .andExpect(status().isAccepted()).andExpect(header().string("Idempotency-Key","retry-key"))
            .andExpect(jsonPath("$.data.job_id").value("authorized-job"));
        verify(admission).reserve(7L,null,OptimizationObjective.MAX_VOLUME,60,null,"retry-key");
    }
    @Test void insufficientCreditsReturns402WithoutCallingPython() throws Exception {
        when(admission.reserve(anyLong(),isNull(),any(),anyInt(),isNull(),anyString()))
            .thenThrow(new InsufficientCreditsException());
        mvc.perform(post("/api/trips/7/optimize-loading").header("Idempotency-Key","poor")
            .header("Authorization","Bearer "+TestJwtSupport.userToken("u","DISPATCHER")))
            .andExpect(status().isPaymentRequired());
        verifyNoInteractions(client);
    }
    @Test void expiredSubscriptionReturns403WithoutCallingPython() throws Exception {
        when(admission.reserve(anyLong(),isNull(),any(),anyInt(),isNull(),anyString()))
            .thenThrow(new AppException(ErrorCode.OPTIMIZATION_ENTITLEMENT_REQUIRED));
        mvc.perform(post("/api/trips/7/optimize-loading").header("Idempotency-Key","expired")
            .header("Authorization","Bearer "+TestJwtSupport.userToken("u","DISPATCHER")))
            .andExpect(status().isForbidden());
        verifyNoInteractions(client);
    }
    @Test void deterministicRejectionUsesExisting400EnvelopeThroughSecurityFilters() throws Exception {
        when(admission.reserve(7L,null,OptimizationObjective.MAX_VOLUME,60,null,"orientation-key"))
            .thenReturn(OptimizationJob.builder().jobUuid("cb12e122-1469-490b-ae8c-4203b82f24e9").status(OptimizationJobStatus.PENDING).build());
        when(client.createJob(any())).thenThrow(new fu.se184491.loadmaster_be.client.OptimizationDispatchRejectedException());
        mvc.perform(post("/api/trips/7/optimize-loading").header("Idempotency-Key","orientation-key")
            .header("Authorization","Bearer "+TestJwtSupport.userToken("u","DISPATCHER")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.code").value("PACKING_PROFILE_ORIENTATION_INVALID"))
            .andExpect(jsonPath("$.data").doesNotExist());
        verify(admission,times(1)).reserve(7L,null,OptimizationObjective.MAX_VOLUME,60,null,"orientation-key");
    }
    @Test void invalidPackageOrientationPreflightReturnsPackageListWithoutCallingPython() throws Exception {
        // Lỗi dựng bằng chính lớp kiểm của máy chủ, trên dữ liệu giả.
        var packages=mock(fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository.class);
        var profiles=mock(fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository.class);
        var bad=fu.se184491.loadmaster_be.entity.cargo.CargoPackage.builder().id(52L).packageCode("PKG-52").build();
        var noCode=fu.se184491.loadmaster_be.entity.cargo.CargoPackage.builder().id(9L).build();
        when(packages.findByRequirementTripId(7L)).thenReturn(java.util.List.of(bad,noCode));
        when(profiles.findByCargoPackageIdIn(anyCollection())).thenReturn(java.util.List.of(
            fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile.builder().cargoPackage(bad).orientation("LWH|WLH").build(),
            fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile.builder().cargoPackage(noCode).orientation("0;1").build()));
        var preflight=new OptimizationOrientationPreflight(packages,profiles);
        when(admission.reserve(7L,null,OptimizationObjective.MAX_VOLUME,60,null,"bad-orientation"))
            .thenAnswer(call->{preflight.check(7L);return null;});
        mvc.perform(post("/api/trips/7/optimize-loading").header("Idempotency-Key","bad-orientation")
            .header("Authorization","Bearer "+TestJwtSupport.userToken("u","DISPATCHER")))
            .andExpect(status().isBadRequest())
            .andExpect(content().json("""
                {"success":false,"code":"PACKAGE_ORIENTATION_INVALID",
                 "errors":{"tripId":7,"packageIds":[9,52],"packageCodes":["9","PKG-52"],"invalidCount":2}}
                """))
            .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(client);
    }
    @Test void mustLoadExceedingVehicleReturnsWholeCapacityCheckWithoutCallingPython() throws Exception {
        // Kiểm sức chở nay không đọc cờ của hồ sơ (itemOf luôn trả false), nên dựng thẳng kiện có cờ từ chuyến 22 để
        // giữ hợp đồng 400: errors là toàn bộ kết quả kiểm.
        var trip22=new fu.se184491.loadmaster_be.service.optimization.capacity.Trip22Fixture();
        var items=trip22.items();
        var flagged=new java.util.ArrayList<TripCapacityCheck.Item>();
        for(int i=0;i<items.size();i++) {
            var read=items.get(i);
            var profile=i<trip22.profiles.size()?trip22.profiles.get(i):null; // hồ sơ thứ i là của kiện thứ i
            flagged.add(new TripCapacityCheck.Item(read.volumeCm3(),read.weightKg(),
                profile!=null&&profile.getMustLoad(),profile!=null&&!profile.getStackable(),read.minFootprintCm2()));
        }
        var result=TripCapacityCheck.evaluate(22L,trip22.vehicle,flagged);
        when(admission.reserve(22L,null,OptimizationObjective.MAX_VOLUME,60,null,"too-much"))
            .thenThrow(new AppException(ErrorCode.MUST_LOAD_EXCEEDS_VEHICLE,result));
        mvc.perform(post("/api/trips/22/optimize-loading").header("Idempotency-Key","too-much")
            .header("Authorization","Bearer "+TestJwtSupport.userToken("u","DISPATCHER")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.data").doesNotExist())
            .andExpect(content().json("""
                {"success":false,"code":"MUST_LOAD_EXCEEDS_VEHICLE","errors":{
                 "tripId":22,"vehicleId":4,"vehicleName":"Isuzu NQR 550",
                 "vehicleVolumeM3":25.74,"vehiclePayloadKg":5500.0,"floorAreaM2":11.97,
                 "cargoCount":872,"cargoVolumeM3":75.7,"cargoWeightKg":6432.0,
                 "mustLoadCount":460,"mustLoadVolumeM3":32.2,"mustLoadWeightKg":3220.0,
                 "nonStackableCount":816,"nonStackableFootprintM2":181.0,"mustLoadNonStackableFootprintM2":92.0,
                 "issues":[
                  {"code":"MUST_LOAD_VOLUME_EXCEEDS","severity":"BLOCKING","mustLoadVolumeM3":32.2,"vehicleVolumeM3":25.74,"overM3":6.46},
                  {"code":"MUST_LOAD_FLOOR_EXCEEDS","severity":"WARNING","mustLoadNonStackableFootprintM2":92.0,"floorAreaM2":11.97,"overM2":80.03},
                  {"code":"CARGO_VOLUME_EXCEEDS","severity":"WARNING","cargoVolumeM3":75.7,"vehicleVolumeM3":25.74,"overM3":49.96},
                  {"code":"CARGO_WEIGHT_EXCEEDS","severity":"WARNING","cargoWeightKg":6432.0,"vehiclePayloadKg":5500.0,"overKg":932.0},
                  {"code":"NON_STACKABLE_FLOOR_EXCEEDS","severity":"WARNING","nonStackableFootprintM2":181.0,"floorAreaM2":11.97,"overM2":169.03}]}}
                """))
            .andExpect(jsonPath("$.errors.length()").value(16))
            .andExpect(jsonPath("$.errors.issues.length()").value(5));
        verifyNoInteractions(client);
    }
    @Test void cargoExceedingVehicleIsOnlyAWarningSoTheRunIsAccepted() throws Exception {
        // Chuyến 22 qua chính lớp kiểm của máy chủ: hồ sơ còn cờ bắt buộc xếp nhưng không còn chặn lần chạy.
        var trip22=new fu.se184491.loadmaster_be.service.optimization.capacity.Trip22Fixture();
        var packages=mock(fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository.class);
        var profiles=mock(fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository.class);
        when(packages.findByRequirementTripId(22L)).thenReturn(trip22.packages);
        when(profiles.findByCargoPackageIdIn(anyCollection())).thenReturn(trip22.profiles);
        var capacity=new fu.se184491.loadmaster_be.service.optimization.capacity.TripCapacityCheckService(
            mock(fu.se184491.loadmaster_be.repository.trip.TripRepository.class),packages,profiles,
            mock(fu.se184491.loadmaster_be.helpers.CurrentUserService.class));
        when(admission.reserve(22L,null,OptimizationObjective.MAX_VOLUME,60,null,"over-capacity"))
            .thenAnswer(call->{
                capacity.requireNoBlocking(trip22.trip);
                return OptimizationJob.builder().jobUuid("trip-22-job").status(OptimizationJobStatus.PENDING).build();
            });
        mvc.perform(post("/api/trips/22/optimize-loading").header("Idempotency-Key","over-capacity")
            .header("Authorization","Bearer "+TestJwtSupport.userToken("u","DISPATCHER")))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.data.job_id").value("trip-22-job"));
    }
}
