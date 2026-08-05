package com.zhuoyu.delivery.datasteward.notification;

import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.notification.dto.DataStewardNotificationDtos.DataStewardNotificationRefreshResponse;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageFileSourceGovernanceApplicationService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.StorageRelocationAmbiguityApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DataStewardNotificationApplicationService {

    private static final Logger log = LoggerFactory.getLogger(DataStewardNotificationApplicationService.class);
    private static final String PAYMENT_RISK_ROOT = "PAYMENT_RISK";
    private static final String OBJECTIFICATION_FAILURE_ROOT = "OBJECTIFICATION_FAILURE";
    private static final int FILE_SOURCE_GOVERNANCE_NOTIFICATION_BATCH_SIZE = 25;
    private static final Set<String> PROJECT_MANAGEMENT_ROLES = Set.of(
        "PROJECT_OWNER", "PROJECT_ADMIN"
    );

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final NotificationApplicationService notificationApplicationService;
    private final StorageRelocationAmbiguityApplicationService relocationAmbiguityApplicationService;
    private final StorageFileSourceGovernanceApplicationService fileSourceGovernanceApplicationService;
    private final SystemRoleApplicationService systemRoles;
    private final boolean enabled;
    private final Clock clock;

    @Autowired
    public DataStewardNotificationApplicationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        NotificationApplicationService notificationApplicationService,
        StorageRelocationAmbiguityApplicationService relocationAmbiguityApplicationService,
        StorageFileSourceGovernanceApplicationService fileSourceGovernanceApplicationService,
        SystemRoleApplicationService systemRoles,
        @Value("${delivery.notification.data-steward.enabled:true}") boolean enabled
    ) {
        this(
            jdbcTemplate,
            notificationApplicationService,
            relocationAmbiguityApplicationService,
            fileSourceGovernanceApplicationService,
            systemRoles,
            enabled,
            Clock.systemDefaultZone()
        );
    }

    DataStewardNotificationApplicationService(
        NamedParameterJdbcTemplate jdbcTemplate,
        NotificationApplicationService notificationApplicationService,
        StorageRelocationAmbiguityApplicationService relocationAmbiguityApplicationService,
        StorageFileSourceGovernanceApplicationService fileSourceGovernanceApplicationService,
        SystemRoleApplicationService systemRoles,
        boolean enabled,
        Clock clock
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.notificationApplicationService = notificationApplicationService;
        this.relocationAmbiguityApplicationService = relocationAmbiguityApplicationService;
        this.fileSourceGovernanceApplicationService = fileSourceGovernanceApplicationService;
        this.systemRoles = systemRoles;
        this.enabled = enabled;
        this.clock = clock;
    }

    public DataStewardNotificationRefreshResponse refreshManually(Long userId) {
        requireSuperAdmin(userId);
        return refreshSystemNotifications();
    }

    @Scheduled(
        initialDelayString = "${delivery.notification.data-steward.initial-delay-ms:180000}",
        fixedDelayString = "${delivery.notification.data-steward.interval-ms:3600000}"
    )
    public void scheduledRefresh() {
        if (!enabled) {
            return;
        }
        try {
            refreshSystemNotifications();
        } catch (Exception exception) {
            log.warn("Data steward notification refresh failed: {}", exception.getMessage());
        }
    }

    @Transactional
    public DataStewardNotificationRefreshResponse refreshSystemNotifications() {
        PaymentRefreshResult payment = refreshPaymentRiskNotifications();
        ObjectificationRefreshResult objectification = refreshObjectificationFailureNotifications();
        relocationAmbiguityApplicationService.refreshAllNotifications();
        fileSourceGovernanceApplicationService.refreshPendingProjectNotifications(
            FILE_SOURCE_GOVERNANCE_NOTIFICATION_BATCH_SIZE);
        return new DataStewardNotificationRefreshResponse(
            payment.projectCount(),
            payment.notificationCount(),
            objectification.projectCount(),
            objectification.notificationCount()
        );
    }

    private PaymentRefreshResult refreshPaymentRiskNotifications() {
        List<PaymentRiskProject> rows = paymentRiskProjects();
        List<String> activePrefixes = new ArrayList<>();
        int notificationCount = 0;
        for (PaymentRiskProject row : rows) {
            PaymentRisk risk = paymentRisk(row);
            if (risk == null) {
                notificationApplicationService.resolveNotificationsByCodePrefix(paymentRiskPrefix(row.projectId()));
                continue;
            }
            String prefix = paymentRiskPrefix(row.projectId(), row.expectedPaymentDate());
            activePrefixes.add(prefix);
            notificationCount += notificationApplicationService.notifyProjectRoleUsers(
                row.projectId(),
                PROJECT_MANAGEMENT_ROLES,
                prefix,
                risk.type(),
                risk.severity(),
                risk.title(),
                risk.message(),
                "project-contract",
                "PROJECT",
                String.valueOf(row.projectId()),
                "查看合同额",
                "/data-steward/assets/" + row.projectId() + "?tab=contract"
            );
        }
        notificationApplicationService.resolveNotificationsExceptPrefixes(PAYMENT_RISK_ROOT, activePrefixes);
        return new PaymentRefreshResult(activePrefixes.size(), notificationCount);
    }

    private ObjectificationRefreshResult refreshObjectificationFailureNotifications() {
        List<ObjectificationFailureProject> rows = objectificationFailureProjects();
        if (rows.isEmpty()) {
            notificationApplicationService.resolveNotificationsByCodePrefix(OBJECTIFICATION_FAILURE_ROOT);
            return new ObjectificationRefreshResult(0, 0);
        }
        long failedItems = rows.stream().mapToLong(ObjectificationFailureProject::failedItems).sum();
        String title = "对象化后台任务存在失败项";
        String message = "当前有 " + failedItems + " 个对象化失败文件，涉及 "
            + rows.size() + " 个项目。请进入对象存储控制台查看失败原因并重试。";
        String prefix = OBJECTIFICATION_FAILURE_ROOT + ":ACTIVE";
        notificationApplicationService.resolveNotificationsByCodePrefix(OBJECTIFICATION_FAILURE_ROOT);
        notificationApplicationService.notifySuperAdmins(
            prefix,
            "OBJECTIFICATION_FAILED",
            "WARNING",
            title,
            message,
            "storage-objectification",
            "OBJECTIFICATION_QUEUE",
            "failed-items",
            "查看对象存储",
            "/data-steward/file-service"
        );
        int adminCount = superAdminCount();
        return new ObjectificationRefreshResult(rows.size(), adminCount);
    }

    private List<PaymentRiskProject> paymentRiskProjects() {
        return jdbcTemplate.query("""
            SELECT p.id AS project_id, p.code AS project_code, p.name AS project_name,
                   bp.contract_amount, bp.received_amount, bp.source_payment_progress_percent,
                   bp.payment_status, bp.expected_payment_date,
                   bp.payment_reminder_lead_days,
                   (
                       SELECT stage.stage_name
                       FROM core_project_payment_stages stage
                       WHERE stage.project_id = bp.project_id
                         AND stage.deleted = 0
                         AND stage.received_percent < stage.planned_percent
                       ORDER BY stage.stage_no
                       LIMIT 1
                   ) AS next_incomplete_stage_name
            FROM core_project_business_profiles bp
            JOIN core_projects p ON p.id = bp.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
                AND COALESCE(p.asset_status, 'ACTIVE') <> 'ARCHIVED'
            WHERE bp.deleted = 0
              AND bp.expected_payment_date IS NOT NULL
            """, new MapSqlParameterSource(), (rs, rowNum) -> new PaymentRiskProject(
            rs.getLong("project_id"),
            rs.getString("project_code"),
            rs.getString("project_name"),
            rs.getBigDecimal("contract_amount"),
            rs.getBigDecimal("received_amount"),
            rs.getBigDecimal("source_payment_progress_percent"),
            rs.getString("payment_status"),
            localDate(rs.getDate("expected_payment_date")),
            rs.getInt("payment_reminder_lead_days"),
            rs.getString("next_incomplete_stage_name")
        ));
    }

    private List<ObjectificationFailureProject> objectificationFailureProjects() {
        return jdbcTemplate.query("""
            SELECT i.project_id, p.name AS project_name, COUNT(1) AS failed_items
            FROM data_objectification_job_items i
            JOIN core_projects p ON p.id = i.project_id
                AND p.deleted = 0
                AND p.status = 'ACTIVE'
            WHERE i.deleted = 0
              AND i.item_status = 'FAILED'
            GROUP BY i.project_id, p.name
            HAVING COUNT(1) > 0
            ORDER BY failed_items DESC, i.project_id
            LIMIT 20
            """, new MapSqlParameterSource(), (rs, rowNum) -> new ObjectificationFailureProject(
            rs.getLong("project_id"),
            rs.getString("project_name"),
            rs.getLong("failed_items")
        ));
    }

    private PaymentRisk paymentRisk(PaymentRiskProject row) {
        if (row.expectedPaymentDate() == null || paymentCompleted(row)) {
            return null;
        }
        long days = ChronoUnit.DAYS.between(LocalDate.now(clock), row.expectedPaymentDate());
        if (days > row.reminderLeadDays()) {
            return null;
        }
        String projectName = blankToDefault(row.projectName(), "项目");
        String dateText = row.expectedPaymentDate().toString();
        String statusLabel = paymentStatusLabel(row.paymentStatus());
        String stageText = row.nextIncompleteStageName() == null
            || row.nextIncompleteStageName().isBlank()
            ? ""
            : "，下一待收阶段为“" + row.nextIncompleteStageName().trim() + "”";
        if (days < 0) {
            long overdueDays = Math.abs(days);
            return new PaymentRisk(
                "PAYMENT_OVERDUE",
                "CRITICAL",
                "项目回款已逾期",
                projectName + " 预计回款日为 " + dateText + "，已逾期 " + overdueDays
                    + " 天，当前状态为" + statusLabel + stageText + "。请尽快跟进催款。"
            );
        }
        return new PaymentRisk(
            "PAYMENT_DUE_SOON",
            "WARNING",
            "项目回款即将到期",
            projectName + " 预计回款日为 " + dateText + "，距离到期还有 " + days
                + " 天，当前状态为" + statusLabel + stageText + "。请提前跟进催款。"
        );
    }

    private boolean paymentCompleted(PaymentRiskProject row) {
        if ("COMPLETED".equalsIgnoreCase(row.paymentStatus())) {
            return true;
        }
        BigDecimal progress = row.paymentProgressPercent();
        if (progress != null && progress.compareTo(BigDecimal.valueOf(100)) >= 0) {
            return true;
        }
        BigDecimal contract = row.contractAmount();
        BigDecimal received = row.receivedAmount();
        return contract != null
            && received != null
            && contract.compareTo(BigDecimal.ZERO) > 0
            && received.compareTo(contract) >= 0;
    }

    private int superAdminCount() {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(DISTINCT employee.id)
            FROM core_users employee
            JOIN core_user_system_roles assignment
              ON assignment.user_id = employee.id
             AND assignment.deleted = 0
            JOIN core_system_roles role
              ON role.id = assignment.system_role_id
             AND role.code = 'SUPER_ADMIN'
             AND role.deleted = 0
            WHERE employee.deleted = 0
              AND employee.status = 'ACTIVE'
            """, new MapSqlParameterSource(), Integer.class);
        return count == null ? 0 : count;
    }

    private void requireSuperAdmin(Long userId) {
        if (!systemRoles.isSuperAdmin(userId)) {
            throw new BusinessException("DATA_STEWARD_NOTIFICATION_FORBIDDEN",
                "只有超级管理员可以刷新系统提醒。", HttpStatus.FORBIDDEN);
        }
    }

    private static String paymentRiskPrefix(Long projectId) {
        return PAYMENT_RISK_ROOT + ":PROJECT:" + projectId;
    }

    private static String paymentRiskPrefix(Long projectId, LocalDate expectedPaymentDate) {
        return paymentRiskPrefix(projectId) + ":DATE:" + expectedPaymentDate;
    }

    private static LocalDate localDate(Date date) {
        return date == null ? null : date.toLocalDate();
    }

    private static String paymentStatusLabel(String status) {
        if (status == null || status.isBlank()) {
            return "未设置";
        }
        return switch (status.trim().toUpperCase(Locale.ROOT)) {
            case "NOT_STARTED" -> "未回款";
            case "PARTIAL" -> "部分回款";
            case "COMPLETED" -> "已回款完成";
            case "OVERDUE" -> "回款逾期";
            default -> status.trim();
        };
    }

    private static String blankToDefault(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    private record PaymentRiskProject(
        Long projectId,
        String projectCode,
        String projectName,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal paymentProgressPercent,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        int reminderLeadDays,
        String nextIncompleteStageName
    ) {
    }

    private record PaymentRisk(
        String type,
        String severity,
        String title,
        String message
    ) {
    }

    private record PaymentRefreshResult(
        int projectCount,
        int notificationCount
    ) {
    }

    private record ObjectificationFailureProject(
        Long projectId,
        String projectName,
        long failedItems
    ) {
    }

    private record ObjectificationRefreshResult(
        int projectCount,
        int notificationCount
    ) {
    }
}
