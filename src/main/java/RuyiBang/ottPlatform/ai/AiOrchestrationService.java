package RuyiBang.ottPlatform.ai;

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
 * Shared OTTPlatform outbound cost gate for new opt-in AI workflows. No external request may be made without
 * a committed reservation. A configured API key is not spending authorization.
 */
@Service
public class AiOrchestrationService {
    public enum Provider { GEMINI, GROQ, OPENROUTER, OPENAI, ANTHROPIC, BRAVE, CLOUDFLARE }
    public enum Capability { VISION, TEXT, SEARCH, IMAGE }
    public static final String FLUX_MODEL="@cf/black-forest-labs/flux-1-schnell";
    public record Route(Provider provider, String model, Capability capability) {}
    private final Environment env;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate reservations;

    public AiOrchestrationService(Environment env, JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.env = env;
        this.jdbc = jdbc;
        this.reservations = new TransactionTemplate(manager);
        this.reservations.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private String setting(Provider provider, String suffix) {
        return env.getProperty("AI_" + provider.name() + "_" + suffix, env.getProperty("STAR_CLOSET_" + provider.name() + "_" + suffix, "")).strip();
    }
    public String credential(Provider provider) {
        String key = setting(provider, "API_KEY");
        if (!key.isEmpty()) return key;
        String shared = env.getProperty(provider == Provider.BRAVE ? "BRAVE_SEARCH_API_KEY" : provider == Provider.CLOUDFLARE ? "CLOUDFLARE_API_TOKEN" : provider.name()+"_API_KEY", "").strip();
        if (!shared.isEmpty()) return shared;
        return switch (provider) {
            case OPENAI -> env.getProperty("OPENAI_API_KEY", "").strip();
            case BRAVE -> env.getProperty("STAR_CLOSET_BRAVE_SEARCH_API_KEY", "").strip();
            default -> "";
        };
    }
    private int verifiedLimit(Provider provider,String name){
        try{return Math.max(0,Integer.parseInt(setting(provider,name)));}
        catch(NumberFormatException ignored){return 0;}
    }
    /** Editable local caps can only reduce a separately verified operator ceiling. */
    public static boolean editableAllowance(Provider provider){
        return provider!=null;
    }
    public static int cappedAllowance(int ceiling,String local){
        if(ceiling<=0)return 0;
        if(local==null)return ceiling;
        if(!local.matches("0|[1-9][0-9]{0,8}"))return 0;
        try{return Math.min(ceiling,Integer.parseInt(local));}
        catch(NumberFormatException ignored){return 0;}
    }
    private int limit(Provider provider,String name){
        int ceiling=verifiedLimit(provider,name);
        if(!editableAllowance(provider))return ceiling;
        return cappedAllowance(ceiling,env.getProperty("AI_"+provider.name()+"_LOCAL_"+name));
    }
    public static boolean zeroCostModel(Provider provider, String model) {
        // Ordinary OpenAI and Anthropic API access is metered; no paid fallback
        // is supported in this version, regardless of credentials.
        return switch (provider) {
            case OPENAI, ANTHROPIC -> false;
            case CLOUDFLARE -> FLUX_MODEL.equals(model);
            case OPENROUTER -> model.endsWith(":free");
            case GEMINI, GROQ -> !model.isBlank();
            case BRAVE -> model.isEmpty();
        };
    }

    /** Search results may be sent to another provider only when the account's terms permit it. */
    public boolean searchResultTransferAllowed(){
        return Boolean.parseBoolean(setting(Provider.BRAVE,"ALLOW_TEXT_PROVIDER_TRANSFER"));
    }

    public String cloudflareAccountId(){
        return env.getProperty("CLOUDFLARE_ACCOUNT_ID", "").strip();
    }

    private boolean verifiedFreeAccount(Provider provider) {
        // Operator must verify commercial use, no paid overage and the exact
        // model/account quota. Expiring attestation avoids silently stale plans.
        try {
            return Boolean.parseBoolean(setting(provider, "ENABLED"))
                && Boolean.parseBoolean(setting(provider, "NO_OVERAGE_VERIFIED"))
                && !LocalDate.parse(setting(provider, "VERIFIED_UNTIL")).isBefore(LocalDate.now(ZoneOffset.UTC))
                && !credential(provider).isBlank()
                && (provider!=Provider.CLOUDFLARE || (cloudflareAccountId().matches("[a-fA-F0-9]{32}")
                    && "WORKERS_FREE".equals(setting(provider,"ACCOUNT_PLAN"))));
        } catch (DateTimeException ignored) { return false; }
    }

    public List<Route> routes(Capability capability) {
        if (!enabled()) return List.of();
        List<Route> routes = new ArrayList<>();
        List<Provider> order = switch(capability){
            case SEARCH -> List.of(Provider.BRAVE);
            case IMAGE -> List.of(Provider.CLOUDFLARE);
            case VISION -> List.of(Provider.GEMINI, Provider.GROQ, Provider.OPENROUTER, Provider.OPENAI, Provider.ANTHROPIC);
            case TEXT -> List.of(Provider.GEMINI, Provider.GROQ, Provider.OPENROUTER, Provider.OPENAI, Provider.ANTHROPIC);
        };
        for (Provider provider : order) {
            String model = capability == Capability.SEARCH ? "" : setting(provider, capability.name() + "_MODEL");
            if (verifiedFreeAccount(provider) && zeroCostModel(provider, model)
                && limit(provider, "DAILY_LIMIT") > 0 && limit(provider, "MONTHLY_LIMIT") > 0)
                routes.add(new Route(provider, model, capability));
        }
        return List.copyOf(routes);
    }

    public boolean enabled() {
        return Boolean.parseBoolean(env.getProperty("AI_SERVICE_ENABLED", "false"));
    }

    public record ProviderStatus(Provider provider, boolean credentialConfigured, boolean enabled,
        String verificationUntil, int dailyLimit, int monthlyLimit, Integer dailyAttempts,
        Integer monthlyAttempts, List<Route> routes, String status,int verifiedDailyLimit,int verifiedMonthlyLimit,boolean localAllowanceEditable) {}
    public static final int TEST_BUDGET_MAX_CENTS=500;
    public record TestingBudget(int limitCents,Integer reservedCents,Integer remainingCents,boolean paidTextReady,String status,Integer perRequestCeilingCents,boolean paidResearchEnabled,boolean paidTestingEnabled){}
    public record Overview(boolean serviceEnabled, boolean freeTierOnly, double monthlyBudgetUsd,
        boolean ledgerAvailable, List<ProviderStatus> providers,TestingBudget testingBudget) {}

    public boolean paidResearchEnabled(){
        return Boolean.parseBoolean(env.getProperty("AI_PAID_RESEARCH_ENABLED","false"));
    }
    private boolean paidTestingEnabled(){
        return Boolean.parseBoolean(env.getProperty("AI_PAID_TEST_ENABLED","false"));
    }
    private boolean paidTextEnabled(){return paidResearchEnabled()||paidTestingEnabled();}
    // Legacy setting and table names are retained for compatibility. Both modes share this one ceiling.
    private int testingBudgetLimit(){
        return cappedAllowance(TEST_BUDGET_MAX_CENTS,env.getProperty("AI_LOCAL_TEST_BUDGET_CENTS"));
    }
    private int testRequestCeiling(){
        String raw=env.getProperty("AI_OPENAI_TEST_MAX_REQUEST_CENTS","0");
        if(!raw.matches("[1-9][0-9]{0,2}"))return 0;
        int cents=Integer.parseInt(raw);
        return cents<=TEST_BUDGET_MAX_CENTS?cents:0;
    }
    private Optional<Route> configuredPaidTextTest(){
        // Protected operator settings are separate from editable caps. No implicit fallback.
        String model=setting(Provider.OPENAI,"TEXT_MODEL");
        try{
            if(!enabled()||!paidTextEnabled()||
                !Boolean.parseBoolean(setting(Provider.OPENAI,"ENABLED"))||
                !Boolean.parseBoolean(setting(Provider.OPENAI,"TEST_COST_VERIFIED"))||
                LocalDate.parse(setting(Provider.OPENAI,"VERIFIED_UNTIL")).isBefore(LocalDate.now(ZoneOffset.UTC))||
                credential(Provider.OPENAI).isBlank()||!model.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")||
                limit(Provider.OPENAI,"DAILY_LIMIT")<=0||limit(Provider.OPENAI,"MONTHLY_LIMIT")<=0||
                testRequestCeiling()<=0||testRequestCeiling()>testingBudgetLimit())return Optional.empty();
            return Optional.of(new Route(Provider.OPENAI,model,Capability.TEXT));
        }catch(DateTimeException ex){return Optional.empty();}
    }
    public TestingBudget testingBudget(){
        int cap=testingBudgetLimit(),ceiling=testRequestCeiling();
        Integer used;
        try{
            used=jdbc.queryForObject("SELECT coalesce(max(reserved_cents),0) FROM starcloset_ai_test_budget WHERE month_start=?",Integer.class,LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1));
        }catch(DataAccessException ex){return new TestingBudget(cap,null,null,false,"LEDGER_UNAVAILABLE",ceiling>0?ceiling:null,paidResearchEnabled(),paidTestingEnabled());}
        int remaining=Math.max(0,cap-used);
        boolean ready=configuredPaidTextTest().isPresent()&&remaining>=ceiling&&metricsTableAvailable();
        String status=!paidTextEnabled()?"DISABLED":configuredPaidTextTest().isEmpty()?"NOT_VERIFIED":remaining<ceiling?"BUDGET_EXHAUSTED":ready?"READY":"LEDGER_UNAVAILABLE";
        return new TestingBudget(cap,used,remaining,ready,status,ceiling>0?ceiling:null,paidResearchEnabled(),paidTestingEnabled());
    }
    public Optional<Route> paidTextTestRoute(){
        return testingBudget().paidTextReady()?configuredPaidTextTest():Optional.empty();
    }

    /** Read-only; no external calls, credentials, or raw payloads. */
    public Overview overview() {
        Map<String,Integer> counts = new HashMap<>();
        boolean available = true;
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        try {
            jdbc.query("SELECT provider, period, attempts FROM starcloset_ai_usage WHERE (period='DAY' AND period_start=?) OR (period='MONTH' AND period_start=?)",
                rs -> { counts.put(rs.getString("provider")+":"+rs.getString("period"), rs.getInt("attempts")); },
                today, today.withDayOfMonth(1));
        } catch (DataAccessException ex) { available = false; }
        boolean metricsAvailable=available&&metricsTableAvailable();
        List<ProviderStatus> providers = new ArrayList<>();
        for (Provider provider : Provider.values()) {
            List<Route> active = Arrays.stream(Capability.values()).flatMap(c -> routes(c).stream())
                .filter(r -> r.provider()==provider).toList();
            boolean key = !credential(provider).isBlank();
            String status = !key ? "NOT_CONFIGURED" : !enabled() ? "SERVICE_DISABLED" :
                provider==Provider.OPENAI ? (paidTextEnabled()?"PAID_RESEARCH_SEPARATE":"PAID_BLOCKED") : provider==Provider.ANTHROPIC ? "PAID_BLOCKED" :
                active.isEmpty() ? "NOT_VERIFIED" : !available ? "LEDGER_UNAVAILABLE" : !metricsAvailable ? "METRICS_LEDGER_UNAVAILABLE" : "ELIGIBLE";
            providers.add(new ProviderStatus(provider,key,Boolean.parseBoolean(setting(provider,"ENABLED")),
                setting(provider,"VERIFIED_UNTIL"),limit(provider,"DAILY_LIMIT"),limit(provider,"MONTHLY_LIMIT"),
                available?counts.getOrDefault(provider.name()+":DAY",0):null,
                available?counts.getOrDefault(provider.name()+":MONTH",0):null,active,status,verifiedLimit(provider,"DAILY_LIMIT"),verifiedLimit(provider,"MONTHLY_LIMIT"),editableAllowance(provider)));
        }
        return new Overview(enabled(),!paidResearchEnabled(),paidResearchEnabled()?testingBudgetLimit()/100.0:0,available,List.copyOf(providers),testingBudget());
    }

    private boolean metricsTableAvailable(){
        try{jdbc.queryForObject("SELECT count(*) FROM (SELECT id FROM starcloset_ai_attempt LIMIT 1) AS ledger",Long.class);return true;}
        catch(DataAccessException ex){return false;}
    }

    /** Counts attempts, not successful responses. No refund on timeout or failure. */
    public boolean reserve(Route route) { return reserve(route,null,false); }

    /** Reserve quota and a durable attempt together; missing metrics schema fails closed. */
    public Optional<UUID> reserveTracked(Route route){
        UUID id=UUID.randomUUID();
        return reserve(route,id,false)?Optional.of(id):Optional.empty();
    }

    public Optional<UUID> reservePaidTextTest(Route route){
        UUID id=UUID.randomUUID();
        return reserve(route,id,true)?Optional.of(id):Optional.empty();
    }
    private boolean reserve(Route route,UUID attemptId,boolean paidTest) {
        if(paidTest){
            if(attemptId==null||!configuredPaidTextTest().filter(route::equals).isPresent())return false;
        }else if (!routes(route.capability()).contains(route)) return false;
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
                if(paidTest&&!reserveTestCents(today.withDayOfMonth(1),testRequestCeiling(),testingBudgetLimit())){
                    status.setRollbackOnly();return false;
                }
                if(attemptId!=null){
                    jdbc.update("""
                        INSERT INTO starcloset_ai_attempt(id,provider,capability,model,started_at,outcome)
                        VALUES (?,?,?,?,CURRENT_TIMESTAMP,'RESERVED')
                        """,attemptId,route.provider().name(),route.capability().name(),route.model());
                }
                return true;
            }));
        } catch (DataAccessException | TransactionException ex) {
            // Missing schema, unavailable DB, or failed reservation: never call a provider.
            return false;
        }
    }

    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(AiOrchestrationService.class);

    /** Store only bounded accounting metadata. A failed write leaves a visible unresolved reservation. */
    public void finishTracked(UUID id,String outcome,long elapsedMs,Long inputTokens,Long outputTokens,Integer returnedImages,Integer httpStatus){
        try{
            reservations.executeWithoutResult(status->jdbc.update("""
                UPDATE starcloset_ai_attempt SET finished_at=CURRENT_TIMESTAMP,outcome=?,duration_ms=?,
                    input_tokens=?,output_tokens=?,returned_images=?,http_status=?
                WHERE id=? AND outcome='RESERVED'
                """,outcome,Math.max(0,Math.min(elapsedMs,86400000L)),inputTokens,outputTokens,returnedImages,httpStatus,id));
        }catch(DataAccessException|TransactionException ex){log.warn("AI attempt completion not persisted: {}",ex.getClass().getSimpleName());}
    }

    public record UsageRow(String provider,String capability,String model,long attempts,long responses,long failures,long unresolved,
        Long inputTokens,Long outputTokens,long inputReports,long outputReports,Long returnedImages,Double averageLatencyMs) {}
    public record UsageMetrics(boolean available,String since,String checkedAt,List<UsageRow> rows) {}

    /** Rolling 30 days, grouped by provider, capability and model; provider responses are not editorial acceptance or invoices. */
    public UsageMetrics metrics(){
        Instant now=Instant.now(),since=now.minus(Duration.ofDays(30));
        try{
            var rows=jdbc.query("""
                SELECT provider,capability,model,count(*) AS attempts,
                  count(*) FILTER(WHERE outcome='RESPONSE_RECEIVED') AS responses,
                  count(*) FILTER(WHERE outcome NOT IN ('RESERVED','RESPONSE_RECEIVED')) AS failures,
                  count(*) FILTER(WHERE outcome='RESERVED') AS unresolved,
                  sum(input_tokens)::bigint AS input_tokens,sum(output_tokens)::bigint AS output_tokens,
                  count(input_tokens) AS input_reports,count(output_tokens) AS output_reports,
                  sum(returned_images) AS returned_images,avg(duration_ms)::double precision AS average_latency
                FROM starcloset_ai_attempt WHERE started_at>=?
                GROUP BY provider,capability,model ORDER BY attempts DESC,provider,capability,model
                """,(rs,n)->new UsageRow(rs.getString("provider"),rs.getString("capability"),rs.getString("model"),
                    rs.getLong("attempts"),rs.getLong("responses"),rs.getLong("failures"),rs.getLong("unresolved"),
                    rs.getObject("input_tokens",Long.class),rs.getObject("output_tokens",Long.class),
                    rs.getLong("input_reports"),rs.getLong("output_reports"),rs.getObject("returned_images",Long.class),
                    rs.getObject("average_latency",Double.class)),java.sql.Timestamp.from(since));
            return new UsageMetrics(true,since.toString(),now.toString(),rows);
        }catch(DataAccessException ex){return new UsageMetrics(false,since.toString(),now.toString(),List.of());}
    }

    private boolean reserveTestCents(LocalDate month,int cents,int cap){
        if(cents<=0||cap>TEST_BUDGET_MAX_CENTS||cents>cap)return false;
        return jdbc.update("""
            INSERT INTO starcloset_ai_test_budget(month_start,reserved_cents) VALUES (?,?)
            ON CONFLICT(month_start) DO UPDATE SET reserved_cents=starcloset_ai_test_budget.reserved_cents+excluded.reserved_cents
            WHERE starcloset_ai_test_budget.reserved_cents<=?
            """,month,cents,cap-cents)==1;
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
