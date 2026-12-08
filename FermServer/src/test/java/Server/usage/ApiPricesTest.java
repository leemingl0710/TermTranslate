package Server.usage;

import com.termtranslator.llm.LlmClient.Usage;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 예상 비용 계산 (100만 토큰당 단가) */
class ApiPricesTest {

    private static final ApiPrices PRICES = new ApiPrices(
            new BigDecimal("0.40"), new BigDecimal("0.10"), new BigDecimal("1.60"));

    @Test
    void cachedInputIsBilledSeparately() {
        // (1200 - 200) × 0.40 + 200 × 0.10 + 300 × 1.60 = 400 + 20 + 480 = 900 → 0.000900 USD
        assertEquals(new BigDecimal("0.00090000"), PRICES.estimateUsd(new Usage(1200L, 200L, 300L)));
    }

    @Test
    void largeCountsStayExact() {
        assertEquals(new BigDecimal("2.00000000"), PRICES.estimateUsd(new Usage(5_000_000L, 0L, 0L)));
    }

    @Test
    void unknownTokensGiveNull() {
        assertNull(PRICES.estimateUsd(new Usage(null, 0L, 10L)));
        assertNull(PRICES.estimateUsd(new Usage(10L, 0L, null)));
        assertNull(PRICES.estimateUsd(Usage.UNKNOWN));
        assertNull(PRICES.estimateUsd(null));
    }

    @Test
    void missingCachedCountMeansNoCache() {
        // 캐시 정보를 주지 않는 서버: 입력 전체를 일반 단가로 (1000 × 0.40 + 100 × 1.60 = 560)
        assertEquals(new BigDecimal("0.00056000"), PRICES.estimateUsd(new Usage(1000L, null, 100L)));
    }

    @Test
    void missingPricesGiveNull() {
        Usage u = new Usage(1000L, 0L, 100L);
        assertNull(ApiPrices.NONE.estimateUsd(u));
        assertNull(new ApiPrices(new BigDecimal("1"), null, null).estimateUsd(u), "출력 단가 없음");
        assertNull(new ApiPrices(null, null, new BigDecimal("1")).estimateUsd(u), "입력 단가 없음");
    }

    @Test
    void cachedPriceDefaultsToInputPrice() {
        ApiPrices noCachedPrice = new ApiPrices(new BigDecimal("0.40"), null, new BigDecimal("1.60"));
        assertEquals(new BigDecimal("0.00088000"), noCachedPrice.estimateUsd(new Usage(1200L, 200L, 250L)));
    }

    @Test
    void readsSettingsAndIgnoresBadValues() {
        Map<String, String> env = Map.of(
                "LLM_PRICE_INPUT_PER_M", " 0.40 ",
                "LLM_PRICE_CACHED_INPUT_PER_M", "free",
                "LLM_PRICE_OUTPUT_PER_M", "1.6");
        ApiPrices p = ApiPrices.from(env::get);
        assertEquals(new BigDecimal("0.40"), p.inputPerM());
        assertNull(p.cachedInputPerM(), "숫자가 아니면 무시");
        assertEquals(new BigDecimal("1.6"), p.outputPerM());

        assertFalse(ApiPrices.from(key -> null).configured(), "설정이 없으면 비용 NULL");
        assertNull(ApiPrices.from(key -> "-1").inputPerM(), "음수는 무시");
    }
}
