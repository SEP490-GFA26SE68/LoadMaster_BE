package fu.se184491.loadmaster_be.service.assistant.tool.data;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.assistant.AssistantToolCallRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantToolRegistry;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolCallLog;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.trip.TripClaimService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.ai.tool.ToolCallback;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Hai công cụ đọc {@code get_route_options} và {@code list_driver_claims} qua sổ công cụ thật: chỉ điều phối viên và quản lý
 * có, mọi vai trò khác và khách thì không; và hai công cụ này không phụ thuộc {@code supports} của ứng dụng (không cần
 * {@code proposal} hay {@code proposal_v2}): chỉ {@code ref} của đơn mới cần {@code proposal_v2}.
 */
class RouteAndClaimToolsExposureTest {

    private static final List<String> BOTH = List.of("get_route_options", "list_driver_claims");

    private static AssistantToolRegistry registry() {
        return new AssistantToolRegistry(List.of(
                new RouteOptionsTool(mock(CurrentUserService.class), mock(TripLookupHelper.class),
                        mock(RoutePlanRepository.class)),
                new DriverClaimsTool(mock(TripClaimService.class))),
                mock(AssistantToolCallRepository.class), new MutableClock(Instant.parse("2026-11-30T03:00:00Z")));
    }

    /** Mọi tổ hợp {@code supports} và màn của ứng dụng khách mà một vai trò có thể gặp. */
    private static Map<String, ToolScope> scopesOf(UserRole... roles) {
        ToolScope plain = ToolScope.of(roles);
        Map<String, ToolScope> scopes = new LinkedHashMap<>();
        scopes.put("không khai supports", plain);
        scopes.put("proposal", plain.withProposals());
        scopes.put("proposal_v2", plain.withCards());
        scopes.put("mở được màn", plain.withOpenPages());
        scopes.put("khung 3D", plain.withViewer());
        scopes.put("tất cả", plain.withCards().withOpenPages().withViewer());
        return scopes;
    }

    private static Map<String, ToolScope> guestScopes() {
        ToolScope guest = ToolScope.ofGuest();
        Map<String, ToolScope> scopes = new LinkedHashMap<>();
        scopes.put("khách", guest);
        scopes.put("khách + proposal", guest.withProposals());
        scopes.put("khách + proposal_v2", guest.withCards());
        scopes.put("khách + mở màn", guest.withOpenPages());
        return scopes;
    }

    private static List<String> names(AssistantToolRegistry registry, ToolScope scope) {
        return registry.toolsFor(scope, new ToolCallLog()).stream().map(ToolCallback::getToolDefinition)
                .map(definition -> definition.name()).sorted().toList();
    }

    @ParameterizedTest
    @EnumSource(value = UserRole.class, names = {"DISPATCHER", "MANAGER"})
    void dispatchersAndManagersGetBothToolsWhateverTheAppSupports(UserRole role) {
        AssistantToolRegistry registry = registry();

        scopesOf(role).forEach((label, scope) -> assertThat(names(registry, scope)).as("%s, %s", role, label)
                .containsAll(BOTH));
    }

    @ParameterizedTest
    @EnumSource(value = UserRole.class, names = {"DISPATCHER", "MANAGER"}, mode = EnumSource.Mode.EXCLUDE)
    void everyOtherRoleGetsNeitherTool(UserRole role) {
        AssistantToolRegistry registry = registry();

        scopesOf(role).forEach((label, scope) -> assertThat(names(registry, scope)).as("%s, %s", role, label)
                .doesNotContainAnyElementsOf(BOTH));
    }

    @Test
    void driversWarehouseWorkersSupportersAndGuestsGetNeitherTool() {
        AssistantToolRegistry registry = registry();

        for (UserRole role : new UserRole[]{UserRole.DRIVER, UserRole.WAREHOUSE_WORKER, UserRole.SYSTEM_SUPPORTER}) {
            scopesOf(role).forEach((label, scope) -> assertThat(names(registry, scope)).as("%s, %s", role, label)
                    .isEmpty());
        }
        guestScopes().forEach((label, scope) -> assertThat(names(registry, scope)).as(label).isEmpty());
    }

    @Test
    void aUserWhoIsAlsoADispatcherGetsThemEvenWithAnotherRole() {
        AssistantToolRegistry registry = registry();

        scopesOf(UserRole.DRIVER, UserRole.DISPATCHER).forEach((label, scope) ->
                assertThat(names(registry, scope)).as(label).containsAll(BOTH));
    }

    @Test
    void theToolsThemselvesDoNotAskForAnyAppCapability() {
        RouteOptionsTool route = new RouteOptionsTool(mock(CurrentUserService.class), mock(TripLookupHelper.class),
                mock(RoutePlanRepository.class));
        DriverClaimsTool claims = new DriverClaimsTool(mock(TripClaimService.class));

        for (var tool : List.of(route, claims)) {
            assertThat(tool.needsCards()).isFalse();
            assertThat(tool.needsProposal()).isFalse();
            assertThat(tool.needsOpenPage()).isFalse();
            assertThat(tool.needsViewer()).isFalse();
            assertThat(tool.guest()).isFalse();
        }
    }
}
