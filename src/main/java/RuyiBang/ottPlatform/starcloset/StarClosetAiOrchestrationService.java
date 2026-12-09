package RuyiBang.ottPlatform.starcloset;

import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;

/**
 * StarCloset-only outbound cost gate. No external request may be made without
 * a committed reservation. A configured API key is not spending authorization.
 */
@Service
public class StarClosetAiOrchestrationService {
    public enum Provider { GEMINI, GROQ, OPENROUTER, OPENAI, ANTHROPIC, BRAVE }
    public enum Capability { VISION, TEXT, SEARCH }
    public record Route(Provider provider, String model, Capability capability) {}
    private final Environment env;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate reservations;

    public StarClosetAiOrchestrationService(Environment env, JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.env = env;
        this.jdbc = jdbc;
        this.reservations = new TransactionTemplate(manager);
        this.reservations.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private String setting(Provider provider, String suffix) {
        return env.getProperty("STAR_CLOSET_" + provider.name() + "_" + suffix, "").strip();
    }
    String credential(Provider provider) {
        String key = setting(provider, "API_KEY");
        if (!key.isEmpty()) return key;
        return switch (provider) {
            case OPENAI -> env.getProperty("OPENAI_API_KEY", "").strip();
            case BRAVE -> env.getProperty("STAR_CLOSET_BRAVE_SEARCH_API_KEY", "").strip();
            default -> "";
        };
    }
    private int limit(Provider provider, String name) {
        try { return Math.max(0, Integer.parseInt(setting(provider, name))); }
        catch (NumberFormatException ignored) { return 0; }
    }
    static boolean zeroCostModel(Provider provider, String model) {
        // Ordinary OpenAI and Anthropic API access is metered; no paid fallback
        // is supported in this version, regardless of credentials.
        return switch (provider) {
            case OPENAI, ANTHROPIC -> false;
            case OPENROUTER -> model.endsWith(":free");
            case GEMINI, GROQ -> !model.isBlank();
            case BRAVE -> model.isEmpty();
        };
    }

    private boolean verifiedFreeAccount(Provider provider) {
        // Operator must verify commercial use, no paid overage and the exact
        // model/account quota. Expiring attestation avoids silently stale plans.
        try {
            return Boolean.parseBoolean(setting(provider, "ENABLED"))
                && Boolean.parseBoolean(setting(provider, "NO_OVERAGE_VERIFIED"))
                && !LocalDate.parse(setting(provider, "VERIFIED_UNTIL")).isBefore(LocalDate.now(ZoneOffset.UTC))
                && !credential(provider).isBlank();
        } catch (DateTimeException ignored) { return false; }
    }

    public List<Route> routes(Capability capability) {
        List<Route> routes = new ArrayList<>();
        List<Provider> order = capability == Capability.SEARCH ? List.of(Provider.BRAVE)
            : List.of(Provider.GEMINI, Provider.GROQ, Provider.OPENROUTER, Provider.OPENAI, Provider.ANTHROPIC);
        for (Provider provider : order) {
            String model = capability == Capability.SEARCH ? "" : setting(provider, capability.name() + "_MODEL");
            if (verifiedFreeAccount(provider) && zeroCostModel(provider, model)
                && limit(provider, "DAILY_LIMIT") > 0 && limit(provider, "MONTHLY_LIMIT") > 0)
                routes.add(new Route(provider, model, capability));
        }
        return List.copyOf(routes);
    }

    /** Counts attempts, not successful responses. No refund on timeout or failure. */
    public boolean reserve(Route route) {
        if (!routes(route.capability()).contains(route)) return false;
        Provider provider = route.provider();
        int daily = limit(provider, "DAILY_LIMIT"), monthly = limit(provider, "MONTHLY_LIMIT");
        if (daily <= 0 || monthly <= 0) return false;
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        try {
            return Boolean.TRUE.equals(reservations.execute(status -> {
                if (!increment(provider, "MONTH", today.withDayOfMonth(1), monthly)
                    || !increment(provider, "DAY", today, daily)) {
                    status.setRollbackOnly();
                    return false;
                }
                return true;
            }));
        } catch (DataAccessException | TransactionException ex) {
            // Missing schema, unavailable DB, or failed reservation: never call a provider.
            return false;
        }
    }

    private boolean increment(Provider provider, String period, LocalDate start, int cap) {
        return jdbc.update("""
            INSERT INTO starcloset_ai_usage(provider, period, period_start, attempts)
            VALUES (?, ?, ?, 1)
            ON CONFLICT (provider, period, period_start) DO UPDATE
            SET attempts = starcloset_ai_usage.attempts + 1
            WHERE starcloset_ai_usage.attempts < ?
            """, provider.name(), period, start, cap) == 1;
    }
}
