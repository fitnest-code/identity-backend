package az.fitnest.identity.repository;

import az.fitnest.identity.model.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * @author: nijataghayev
 */

@Repository
public interface UserAnalyticsRepository extends JpaRepository<User, Long> {

    // ── KPI: cari ay aktiv user sayı və əvvəlki aya nisbət artım faizi ──────
    @Query(value = """
            WITH current_active AS (
                SELECT COUNT(*) AS cnt
                FROM auth_tokens
                WHERE revoked = false
                  AND access_expires_at > NOW()
            )
            SELECT
                (SELECT cnt FROM current_active) AS current_total,
                0.0 AS percentage_change
            """, nativeQuery = true)
    KpiProjection getActiveUsersKpi();

    // ── Customer Growth: Aylıq bölgü (cari il) ───────────────────────────────
    // users.created_date (BaseAuditableEntity) — not created_at
    @Query(value = """
            SELECT
                to_char(date_trunc('month', u.created_date), 'Mon') AS period_label,
                COUNT(*)::bigint AS new_customers,
                COUNT(*) FILTER (WHERE u.status = 'ACTIVE')::bigint AS active_customers
            FROM users u
            JOIN roles r ON r.id = u.role_id
            WHERE u.created_date >= date_trunc('year', CURRENT_DATE)
              AND r.name = 'ROLE_USER'
            GROUP BY date_trunc('month', u.created_date)
            ORDER BY date_trunc('month', u.created_date)
            """, nativeQuery = true)
    List<GrowthProjection> getMonthlyCustomerGrowth();

    // ── Customer Growth: Həftəlik bölgü (son 12 həftə) ───────────────────────
    @Query(value = """
            SELECT
                'W' || to_char(date_trunc('week', u.created_date), 'IW') AS period_label,
                COUNT(*)::bigint AS new_customers,
                COUNT(*) FILTER (WHERE u.status = 'ACTIVE')::bigint AS active_customers
            FROM users u
            JOIN roles r ON r.id = u.role_id
            WHERE u.created_date >= CURRENT_DATE - INTERVAL '12 weeks'
              AND r.name = 'ROLE_USER'
            GROUP BY date_trunc('week', u.created_date)
            ORDER BY date_trunc('week', u.created_date)
            """, nativeQuery = true)
    List<GrowthProjection> getWeeklyCustomerGrowth();

    // ── Projection interface-ləri ─────────────────────────────────────────────
    interface KpiProjection {
        Long   getCurrentTotal();
        Double getPercentageChange();
    }

    interface GrowthProjection {
        String getPeriodLabel();
        Long   getNewCustomers();
        Long   getActiveCustomers();
    }
}