package Server.usage;

import com.termtranslator.llm.LlmClient.Usage;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.function.Function;

/**
 * 100만 토큰당 단가 (USD). 내부 LLM 서버는 정해진 가격이 없으므로 .env 에서 받는다.
 * <ul>
 *   <li>LLM_PRICE_INPUT_PER_M — 일반 입력</li>
 *   <li>LLM_PRICE_CACHED_INPUT_PER_M — 캐시 입력 (비우면 일반 입력 단가)</li>
 *   <li>LLM_PRICE_OUTPUT_PER_M — 출력</li>
 * </ul>
 * 일반 입력·출력 단가가 없으면 예상 비용은 계산하지 않는다 (null).
 */
public record ApiPrices(BigDecimal inputPerM, BigDecimal cachedInputPerM, BigDecimal outputPerM) {

    public static final ApiPrices NONE = new ApiPrices(null, null, null);

    /** get: 설정 이름 → 값 (보통 Config::get). 숫자가 아니거나 음수면 그 단가는 없는 것으로 본다. */
    public static ApiPrices from(Function<String, String> get) {
        return new ApiPrices(price(get, "LLM_PRICE_INPUT_PER_M"),
                price(get, "LLM_PRICE_CACHED_INPUT_PER_M"),
                price(get, "LLM_PRICE_OUTPUT_PER_M"));
    }

    public boolean configured() {
        return inputPerM != null && outputPerM != null;
    }

    /**
     * 예상 비용 = (입력 − 캐시 입력) × 입력 단가 + 캐시 입력 × 캐시 단가 + 출력 × 출력 단가, 모두 100만 토큰당.
     * 입력·출력 토큰 수나 단가를 모르면 null.
     * 캐시 토큰 수를 주지 않는 서버(vLLM 등)는 캐시 0 으로, 캐시 단가가 없으면 일반 입력 단가로 계산한다.
     */
    public BigDecimal estimateUsd(Usage usage) {
        if (!configured() || usage == null || usage.promptTokens() == null || usage.completionTokens() == null) {
            return null;
        }
        long input = usage.promptTokens();
        long cached = usage.cachedPromptTokens() == null ? 0 : Math.min(input, usage.cachedPromptTokens());
        BigDecimal cachedPrice = cachedInputPerM == null ? inputPerM : cachedInputPerM;
        return inputPerM.multiply(BigDecimal.valueOf(input - cached))
                .add(cachedPrice.multiply(BigDecimal.valueOf(cached)))
                .add(outputPerM.multiply(BigDecimal.valueOf(usage.completionTokens())))
                .movePointLeft(6)
                .setScale(8, RoundingMode.HALF_UP);   // api_logs.estimated_cost_usd NUMERIC(20, 8)
    }

    @Override
    public String toString() {
        return configured()
                ? "입력 $" + inputPerM.toPlainString() + " / 캐시 입력 $"
                        + (cachedInputPerM == null ? inputPerM : cachedInputPerM).toPlainString()
                        + " / 출력 $" + outputPerM.toPlainString() + " (100만 토큰당)"
                : "단가 없음 (예상 비용 NULL)";
    }

    private static BigDecimal price(Function<String, String> get, String key) {
        String raw = get.apply(key);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            BigDecimal value = new BigDecimal(raw.strip());
            if (value.signum() >= 0) {
                return value;
            }
        } catch (NumberFormatException e) {
            // 아래에서 알린다
        }
        System.out.println("[사용량] " + key + " 값이 올바른 숫자가 아니라 무시합니다: " + raw);
        return null;
    }
}
