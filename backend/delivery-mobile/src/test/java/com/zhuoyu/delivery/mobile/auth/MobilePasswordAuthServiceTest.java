package com.zhuoyu.delivery.mobile.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.project.domain.AccessibleProject;
import com.zhuoyu.delivery.core.rbac.application.PermissionApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.mobile.api.DevicePlatform;
import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileDeviceDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.MobileSessionDto;
import com.zhuoyu.delivery.mobile.api.MobileDtos.PasswordLoginRequest;
import com.zhuoyu.delivery.mobile.security.MobileRequestGuard;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

class MobilePasswordAuthServiceTest {

    private static final String REQUEST_PASSWORD = "request-only-value";
    private static final String UPLOAD_PERMISSION = "DATA_STEWARD_FIELD_UPLOAD";

    @Test
    void issuesTheWechatShapedSessionForTheFirstActiveUploadProject() {
        Fixture fixture = new Fixture();
        UserAccount employee = employee("ACTIVE", UserAccountType.COMPANY);
        PasswordLoginRequest request = request();
        AccessibleProject inactive = project(6L, "INACTIVE");
        AccessibleProject viewOnly = project(7L, "ACTIVE");
        AccessibleProject uploadProject = project(8L, "ACTIVE");
        MobileSessionDto issued = session(request.device(), employee.id(), 8L);
        fixture.acceptsCredentials(employee);
        when(fixture.projects.listAccessibleProjects(employee.id()))
            .thenReturn(List.of(inactive, viewOnly, uploadProject));
        when(fixture.permissions.listPermissionCodes(employee.id(), 7L))
            .thenReturn(List.of("DATA_STEWARD_FILE_READ"));
        when(fixture.permissions.listPermissionCodes(employee.id(), 8L))
            .thenReturn(List.of("DATA_STEWARD_FILE_READ", UPLOAD_PERMISSION));
        when(fixture.sessions.issue(employee.id(), request.device(), 8L))
            .thenReturn(issued);

        MobileSessionDto result = fixture.service().login(request, "127.0.0.1");

        assertThat(result).isSameAs(issued);
        verify(fixture.passwords, times(1))
            .matches(REQUEST_PASSWORD, employee.passwordHash());
        verify(fixture.permissions, never())
            .listPermissionCodes(employee.id(), inactive.id());
        var order = inOrder(
            fixture.projects,
            fixture.permissions,
            fixture.sessions,
            fixture.accounts
        );
        order.verify(fixture.projects).listAccessibleProjects(employee.id());
        order.verify(fixture.permissions).listPermissionCodes(employee.id(), 7L);
        order.verify(fixture.permissions).listPermissionCodes(employee.id(), 8L);
        order.verify(fixture.accounts).findByIdForUpdate(employee.id());
        order.verify(fixture.sessions).issue(employee.id(), request.device(), 8L);
        order.verify(fixture.accounts).updateLastLoginAt(employee.id());
        ArgumentCaptor<String> rateKey = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> failureKey = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Function<MobileSessionDto, MobileRequestGuard.AuditAttribution>>
            successAttribution = ArgumentCaptor.forClass(Function.class);
        verify(fixture.requestGuard).execute(
            eq(MobileRequestGuard.Operation.PASSWORD_LOGIN),
            rateKey.capture(),
            failureKey.capture(),
            isNull(),
            any(),
            successAttribution.capture()
        );
        assertThat(successAttribution.getValue().apply(issued))
            .isEqualTo(new MobileRequestGuard.AuditAttribution(employee.id(), 8L));
        assertThat(rateKey.getValue())
            .contains("127.0.0.1", "password-login")
            .doesNotContain(
                request.loginName().toLowerCase(Locale.ROOT),
                request.device().deviceId(),
                REQUEST_PASSWORD
            );
        assertThat(failureKey.getValue())
            .contains("127.0.0.1", request.loginName())
            .doesNotContain(request.device().deviceId(), REQUEST_PASSWORD);
    }

    @ParameterizedTest
    @EnumSource(AccountRejection.class)
    void accountFailuresNeverInspectProjectsOrCreateAnyLoginSideEffect(AccountRejection rejection) {
        Fixture fixture = new Fixture();
        UserAccount employee = switch (rejection) {
            case UNKNOWN -> null;
            case WRONG_PASSWORD -> employee("ACTIVE", UserAccountType.COMPANY);
            case INACTIVE -> employee("DISABLED", UserAccountType.COMPANY);
            case EXTERNAL -> employee("ACTIVE", UserAccountType.COLLAB_EXTERNAL);
            case LEGACY_NOOP -> new UserAccount(
                42L,
                "admin",
                "{noop}legacy-password",
                "管理员",
                "ACTIVE",
                UserAccountType.COMPANY,
                "13800138000",
                "数字交付部",
                null
            );
        };
        when(fixture.accounts.findByUsernameOrPhoneNumber("admin"))
            .thenReturn(Optional.ofNullable(employee));
        when(fixture.passwords.matches(anyString(), anyString()))
            .thenReturn(rejection == AccountRejection.INACTIVE
                || rejection == AccountRejection.EXTERNAL
                || rejection == AccountRejection.LEGACY_NOOP);

        BusinessException failure = catchThrowableOfType(
            () -> fixture.service().login(request(), "127.0.0.1"),
            BusinessException.class
        );

        assertRejected(failure);
        verify(fixture.passwords, times(1)).matches(anyString(), anyString());
        verifyNoInteractions(fixture.projects, fixture.permissions);
        verify(fixture.sessions, never()).issue(anyLong(), any(), any());
        verify(fixture.accounts, never()).updateLastLoginAt(anyLong());
    }

    @Test
    void noAccessibleProjectUsesTheSameFailureWithoutCreatingASession() {
        Fixture fixture = new Fixture();
        UserAccount employee = employee("ACTIVE", UserAccountType.COMPANY);
        fixture.acceptsCredentials(employee);
        when(fixture.projects.listAccessibleProjects(employee.id())).thenReturn(List.of());

        BusinessException failure = catchThrowableOfType(
            () -> fixture.service().login(request(), "127.0.0.1"),
            BusinessException.class
        );

        assertRejected(failure);
        verifyNoInteractions(fixture.permissions);
        verify(fixture.sessions, never()).issue(anyLong(), any(), any());
        verify(fixture.accounts, never()).updateLastLoginAt(anyLong());
    }

    @Test
    void noUploadQualifiedProjectUsesTheSameFailureWithoutCreatingASession() {
        Fixture fixture = new Fixture();
        UserAccount employee = employee("ACTIVE", UserAccountType.COMPANY);
        fixture.acceptsCredentials(employee);
        when(fixture.projects.listAccessibleProjects(employee.id()))
            .thenReturn(List.of(project(7L, "ACTIVE")));
        when(fixture.permissions.listPermissionCodes(employee.id(), 7L))
            .thenReturn(List.of("DATA_STEWARD_FILE_READ"));

        BusinessException failure = catchThrowableOfType(
            () -> fixture.service().login(request(), "127.0.0.1"),
            BusinessException.class
        );

        assertRejected(failure);
        verify(fixture.sessions, never()).issue(anyLong(), any(), any());
        verify(fixture.accounts, never()).updateLastLoginAt(anyLong());
    }

    @Test
    void guardAndSessionWritesShareThePublicLoginTransactionBoundary() throws NoSuchMethodException {
        Transactional transaction = MobilePasswordAuthService.class
            .getMethod("login", PasswordLoginRequest.class, String.class)
            .getAnnotation(Transactional.class);

        assertThat(transaction).isNotNull();
    }

    private void assertRejected(BusinessException failure) {
        assertThat(failure.getCode()).isEqualTo(MobilePasswordLoginFailure.CODE);
        assertThat(failure.getMessage()).isEqualTo(MobilePasswordLoginFailure.MESSAGE);
        assertThat(failure.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private PasswordLoginRequest request() {
        return new PasswordLoginRequest(
            "admin",
            REQUEST_PASSWORD,
            new MobileDeviceDto(
                "wx-device-1",
                "iPhone",
                DevicePlatform.WECHAT_MINIPROGRAM,
                "iOS 18"
            )
        );
    }

    private UserAccount employee(String status, UserAccountType accountType) {
        return new UserAccount(
            42L,
            "admin",
            "{bcrypt}$2y$10$Vh/6wOmUYDab00uACfkILOM8wepu/B7eUgEFRhFbtTFtB.99wlo/G",
            "管理员",
            status,
            accountType,
            "13800138000",
            "数字交付部",
            null
        );
    }

    private AccessibleProject project(Long id, String status) {
        return new AccessibleProject(
            id,
            "P-" + id,
            "项目" + id,
            "BUILDING",
            status,
            null,
            "DELIVERY_ENGINEER",
            "交付工程师"
        );
    }

    private MobileSessionDto session(MobileDeviceDto device, Long employeeId, Long projectId) {
        return new MobileSessionDto(
            "Bearer",
            "opaque-access",
            Instant.parse("2026-07-25T08:15:00Z"),
            "opaque-refresh",
            Instant.parse("2026-08-24T08:00:00Z"),
            device.deviceId(),
            employeeId,
            projectId
        );
    }

    private enum AccountRejection {
        UNKNOWN,
        WRONG_PASSWORD,
        INACTIVE,
        EXTERNAL,
        LEGACY_NOOP
    }

    private final class Fixture {
        private final UserAccountRepository accounts = mock(UserAccountRepository.class);
        private final PasswordEncoder passwords = mock(PasswordEncoder.class);
        private final ProjectAccessApplicationService projects =
            mock(ProjectAccessApplicationService.class);
        private final PermissionApplicationService permissions =
            mock(PermissionApplicationService.class);
        private final MobileSessionService sessions = mock(MobileSessionService.class);
        private final MobileRequestGuard requestGuard = mock(MobileRequestGuard.class);

        private Fixture() {
            when(requestGuard.execute(
                eq(MobileRequestGuard.Operation.PASSWORD_LOGIN),
                anyString(),
                anyString(),
                isNull(),
                any(),
                any()
            )).thenAnswer(invocation -> {
                @SuppressWarnings("unchecked")
                Supplier<MobileSessionDto> action = invocation.getArgument(4, Supplier.class);
                return action.get();
            });
        }

        private MobilePasswordAuthService service() {
            return new MobilePasswordAuthService(
                new MobilePasswordCredentialVerifier(accounts, passwords),
                projects,
                permissions,
                sessions,
                accounts,
                requestGuard
            );
        }

        private void acceptsCredentials(UserAccount employee) {
            when(accounts.findByUsernameOrPhoneNumber("admin"))
                .thenReturn(Optional.of(employee));
            when(accounts.findByIdForUpdate(employee.id()))
                .thenReturn(Optional.of(employee));
            when(passwords.matches(REQUEST_PASSWORD, employee.passwordHash()))
                .thenReturn(true);
        }
    }
}
