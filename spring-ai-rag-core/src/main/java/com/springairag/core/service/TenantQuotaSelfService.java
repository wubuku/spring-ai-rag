package com.springairag.core.service;

import com.springairag.core.tenant.TenantQuotaPolicy;
import com.springairag.core.tenant.TenantQuotaPolicyRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

/**
 * 租户自助只读配额查询。tenantId 由 controller 从 TenantContext 取得后传入，
 * 本服务只执行带 tenant_id 谓词的有界读取。
 */
@Service
public class TenantQuotaSelfService {

    private final TenantQuotaPolicyRepository policyRepository;
    private final JdbcTemplate jdbcTemplate;

    public TenantQuotaSelfService(
            TenantQuotaPolicyRepository policyRepository,
            JdbcTemplate jdbcTemplate) {
        this.policyRepository = policyRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    public TenantQuotaView load(String tenantId, Instant now) {
        TenantQuotaPolicy policy = policyRepository.load(tenantId);
        if (!policy.enabled()) {
            return TenantQuotaView.disabled(tenantId);
        }
        Instant dayStart = ZonedDateTime.ofInstant(now, ZoneOffset.UTC)
                .toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant monthStart = ZonedDateTime.ofInstant(now, ZoneOffset.UTC)
                .withDayOfMonth(1).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
        return new TenantQuotaView(
                tenantId,
                true,
                policy.dailyTokenLimit(),
                policy.monthlyTokenLimit(),
                loadWindow(tenantId, "DAY", dayStart),
                loadWindow(tenantId, "MONTH", monthStart));
    }

    private Window loadWindow(String tenantId, String kind, Instant start) {
        List<Window> rows = jdbcTemplate.query("""
                        SELECT reserved_tokens, settled_tokens
                        FROM rag_tenant_quota_window
                        WHERE tenant_id = ? AND window_kind = ? AND window_start = ?
                        """,
                (rs, rowNum) -> new Window(
                        rs.getLong("reserved_tokens"),
                        rs.getLong("settled_tokens")),
                tenantId, kind, Timestamp.from(start));
        return rows.isEmpty() ? new Window(0L, 0L) : rows.getFirst();
    }

    public record TenantQuotaView(
            String tenantId,
            boolean enabled,
            Long dailyTokenLimit,
            Long monthlyTokenLimit,
            Window day,
            Window month) {

        public static TenantQuotaView disabled(String tenantId) {
            return new TenantQuotaView(tenantId, false, null, null, null, null);
        }
    }

    public record Window(long reservedTokens, long settledTokens) {
    }
}
