package com.zhuoyu.delivery.datasteward.project.contract.repository;

import com.zhuoyu.delivery.datasteward.nas.metadata.NasManagedProjectWriteGuard;
import org.springframework.beans.factory.annotation.Autowired;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ProjectContractRepository {

    private NasManagedProjectWriteGuard nasMetadataGuard;
    @Autowired
    void configureNasMetadataGuard(NasManagedProjectWriteGuard guard) {
        this.nasMetadataGuard = guard;
    }

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ProjectContractRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<ProjectRow> findProject(Long projectId, boolean forUpdate) {
        String sql = """
            SELECT id, code, name, status
            FROM core_projects
            WHERE id = :projectId
              AND deleted = 0
            """ + (forUpdate ? " FOR UPDATE" : "");
        return jdbcTemplate.query(
            sql,
            new MapSqlParameterSource("projectId", projectId),
            (rs, rowNum) -> new ProjectRow(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("status")
            )
        ).stream().findFirst();
    }

    public Optional<ProfileRow> findProfile(Long projectId, boolean forUpdate) {
        String sql = """
            SELECT project_id, contract_client_name, contract_amount, received_amount,
                   source_payment_progress_percent, payment_status, expected_payment_date,
                   payment_reminder_lead_days, business_remark,
                   stage_payment_summary_json, row_version
            FROM core_project_business_profiles
            WHERE project_id = :projectId
              AND deleted = 0
            """ + (forUpdate ? " FOR UPDATE" : "");
        return jdbcTemplate.query(
            sql,
            new MapSqlParameterSource("projectId", projectId),
            (rs, rowNum) -> new ProfileRow(
                rs.getLong("project_id"),
                rs.getString("contract_client_name"),
                rs.getBigDecimal("contract_amount"),
                rs.getBigDecimal("received_amount"),
                rs.getBigDecimal("source_payment_progress_percent"),
                rs.getString("payment_status"),
                localDate(rs.getDate("expected_payment_date")),
                rs.getInt("payment_reminder_lead_days"),
                rs.getString("business_remark"),
                rs.getString("stage_payment_summary_json"),
                rs.getLong("row_version")
            )
        ).stream().findFirst();
    }

    public List<StageRow> findStages(Long projectId, boolean forUpdate) {
        String sql = """
            SELECT id, project_id, stage_no, stage_name, planned_percent,
                   received_percent, row_version
            FROM core_project_payment_stages
            WHERE project_id = :projectId
              AND deleted = 0
            ORDER BY stage_no
            """ + (forUpdate ? " FOR UPDATE" : "");
        return jdbcTemplate.query(
            sql,
            new MapSqlParameterSource("projectId", projectId),
            (rs, rowNum) -> new StageRow(
                rs.getLong("id"),
                rs.getLong("project_id"),
                rs.getInt("stage_no"),
                rs.getString("stage_name"),
                rs.getBigDecimal("planned_percent"),
                rs.getBigDecimal("received_percent"),
                rs.getLong("row_version")
            )
        );
    }

    public int updateProjectName(Long projectId, String projectName, Long operatorId) {
        if (nasMetadataGuard != null) {
            nasMetadataGuard.requireIdentityUnchanged(projectId,projectName,null);
        }
        return jdbcTemplate.update("""
            UPDATE core_projects
            SET name = :projectName,
                updated_by = :operatorId
            WHERE id = :projectId
              AND deleted = 0
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("projectName", projectName)
            .addValue("operatorId", operatorId));
    }

    public int createProfile(ProfileWrite write) {
        if (nasMetadataGuard != null) {
            nasMetadataGuard.requireExternalWriteAllowed(write.projectId());
        }
        try {
            return jdbcTemplate.update("""
                INSERT INTO core_project_business_profiles (
                    project_id, contract_client_name, contract_amount, received_amount,
                    source_payment_progress_percent, payment_status, expected_payment_date,
                    payment_reminder_lead_days, currency_code, business_remark,
                    stage_payment_summary_json, profile_source, last_sync_direction,
                    row_version, created_by, updated_by, deleted
                ) VALUES (
                    :projectId, :contractClientName, :contractAmount, :receivedAmount,
                    :paymentProgressPercent, :paymentStatus, :expectedPaymentDate,
                    :paymentReminderLeadDays, 'CNY', :businessRemark,
                    :stagePaymentSummaryJson, 'PLATFORM', 'MANUAL',
                    1, :operatorId, :operatorId, 0
                )
                """, profileParams(write));
        } catch (DuplicateKeyException ignored) {
            return 0;
        }
    }

    public int updateProfile(ProfileWrite write, long expectedVersion) {
        if (nasMetadataGuard != null) {
            nasMetadataGuard.requireClientUnchanged(write.projectId(),write.contractClientName());
        }
        return jdbcTemplate.update("""
            UPDATE core_project_business_profiles
            SET contract_client_name = :contractClientName,
                contract_amount = :contractAmount,
                received_amount = :receivedAmount,
                source_payment_progress_percent = :paymentProgressPercent,
                payment_status = :paymentStatus,
                expected_payment_date = :expectedPaymentDate,
                payment_reminder_lead_days = :paymentReminderLeadDays,
                business_remark = :businessRemark,
                stage_payment_summary_json = :stagePaymentSummaryJson,
                profile_source = CASE WHEN profile_source IN ('NAS','NAS_PENDING') THEN profile_source ELSE 'PLATFORM' END,
                last_sync_direction = CASE WHEN profile_source IN ('NAS','NAS_PENDING') THEN last_sync_direction ELSE 'MANUAL' END,
                updated_by = :operatorId,
                row_version = row_version + 1
            WHERE project_id = :projectId
              AND deleted = 0
              AND row_version = :expectedVersion
            """, profileParams(write).addValue("expectedVersion", expectedVersion));
    }

    public int createStage(StageWrite write) {
        try {
            return jdbcTemplate.update("""
                INSERT INTO core_project_payment_stages (
                    project_id, stage_no, stage_name, planned_percent, received_percent,
                    row_version, created_by, updated_by, deleted
                ) VALUES (
                    :projectId, :stageNo, :stageName, :plannedPercent, :receivedPercent,
                    1, :operatorId, :operatorId, 0
                )
                """, stageParams(write));
        } catch (DuplicateKeyException ignored) {
            return 0;
        }
    }

    public int updateStage(StageWrite write, Long stageId, long expectedVersion) {
        return jdbcTemplate.update("""
            UPDATE core_project_payment_stages
            SET stage_name = :stageName,
                planned_percent = :plannedPercent,
                received_percent = :receivedPercent,
                updated_by = :operatorId,
                row_version = row_version + 1
            WHERE id = :stageId
              AND project_id = :projectId
              AND stage_no = :stageNo
              AND row_version = :expectedVersion
              AND deleted = 0
            """, stageParams(write)
            .addValue("stageId", stageId)
            .addValue("expectedVersion", expectedVersion));
    }

    private static MapSqlParameterSource profileParams(ProfileWrite write) {
        return new MapSqlParameterSource()
            .addValue("projectId", write.projectId())
            .addValue("contractClientName", write.contractClientName())
            .addValue("contractAmount", write.contractAmount())
            .addValue("receivedAmount", write.receivedAmount())
            .addValue("paymentProgressPercent", write.paymentProgressPercent())
            .addValue("paymentStatus", write.paymentStatus())
            .addValue("expectedPaymentDate", write.expectedPaymentDate())
            .addValue("paymentReminderLeadDays", write.paymentReminderLeadDays())
            .addValue("businessRemark", write.businessRemark())
            .addValue("stagePaymentSummaryJson", write.stagePaymentSummaryJson())
            .addValue("operatorId", write.operatorId());
    }

    private static MapSqlParameterSource stageParams(StageWrite write) {
        return new MapSqlParameterSource()
            .addValue("projectId", write.projectId())
            .addValue("stageNo", write.stageNo())
            .addValue("stageName", write.stageName())
            .addValue("plannedPercent", write.plannedPercent())
            .addValue("receivedPercent", write.receivedPercent())
            .addValue("operatorId", write.operatorId());
    }

    private static LocalDate localDate(Date date) {
        return date == null ? null : date.toLocalDate();
    }

    public record ProjectRow(Long projectId, String projectCode, String projectName, String status) {
    }

    public record ProfileRow(
        Long projectId,
        String contractClientName,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal paymentProgressPercent,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        Integer paymentReminderLeadDays,
        String businessRemark,
        String stagePaymentSummaryJson,
        Long rowVersion
    ) {
    }

    public record StageRow(
        Long stageId,
        Long projectId,
        Integer stageNo,
        String stageName,
        BigDecimal plannedPercent,
        BigDecimal receivedPercent,
        Long rowVersion
    ) {
    }

    public record ProfileWrite(
        Long projectId,
        String contractClientName,
        BigDecimal contractAmount,
        BigDecimal receivedAmount,
        BigDecimal paymentProgressPercent,
        String paymentStatus,
        LocalDate expectedPaymentDate,
        Integer paymentReminderLeadDays,
        String businessRemark,
        String stagePaymentSummaryJson,
        Long operatorId
    ) {
    }

    public record StageWrite(
        Long projectId,
        Integer stageNo,
        String stageName,
        BigDecimal plannedPercent,
        BigDecimal receivedPercent,
        Long operatorId
    ) {
    }
}
