/*
 * This file is part of Haveno.
 *
 * Haveno is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Haveno is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Haveno. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.price.spot;

import org.junit.jupiter.api.Test;
import org.knowm.xchange.currency.CurrencyPair;
import org.knowm.xchange.dto.marketdata.Ticker;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ExchangeRateProviderTest {

    private final ExchangeRateProvider provider = new ExchangeRateProvider(new StandardEnvironment(), "TEST", "test", Duration.ofMinutes(1)) {
        @Override
        protected Set<ExchangeRate> doGet() {
            return Set.of();
        }
    };

    @Test
    public void getPrice_usesMidpoint() {
        assertPrice("337.35", ticker("337.31", "337.39", "337.00"));
        assertPrice("100", ticker("99", "101", null)); // spread at the limit
    }

    @Test
    public void getPrice_skipsWideSpread() {
        assertNull(provider.getPrice(ticker("310.44", "338.80", "310.00")));
        assertNull(provider.getPrice(ticker("98.99", "101.01", "100"))); // spread over the limit
        assertNull(provider.getPrice(ticker("0", "338.80", "310.00"))); // no bids
    }

    @Test
    public void getPrice_skipsNonPositivePrices() {
        assertNull(provider.getPrice(ticker("0", "0", "310.00")));
        assertNull(provider.getPrice(ticker(null, null, "0")));
        assertNull(provider.getPrice(ticker(null, "310.00", "-1")));
    }

    @Test
    public void getPrice_fallsBackToLast() {
        assertPrice("310.00", ticker(null, null, "310.00"));
        assertPrice("310.00", ticker("310.44", null, "310.00"));
        assertNull(provider.getPrice(ticker(null, null, null)));
    }

    @Test
    public void getAllMarketPrices_skipsInvalidPricesBeforeConversion() {
        String name = provider.getName();
        long now = System.currentTimeMillis();
        ExchangeRate usd = new ExchangeRate("XMR", "USD", 330.0, now, name);
        provider.put(Set.of(usd,
                new ExchangeRate("ETH", "BTC", 0.03, now, name),
                new ExchangeRate("XMR", "BTC", 0.0, now, name),
                new ExchangeRate("XMR", "EUR", -1.0, now, name),
                new ExchangeRate("XMR", "GBP", Double.NaN, now, name),
                new ExchangeRate("XMR", "CAD", Double.POSITIVE_INFINITY, now, name)));

        Map<String, Object> result = new ExchangeRateService(new StandardEnvironment(), List.of(provider), List.of()).getAllMarketPrices();
        assertEquals(2, result.get(provider.getPrefix() + "Count"));
        assertEquals(List.of(), result.get("data")); // one exchange cannot price xmr
    }

    @Test
    public void toExchangeRate_invertsCryptoQuotedLikeFiat() {
        assertRate("USDT", "XMR", 1 / 320.0, ticker("XMR", "USDT", "319", "321"));
        assertRate("USDT", "BTC", 1 / 50000.0, ticker("BTC", "USDT", "49999", "50001"));
        assertRate("XMR", "BTC", 0.0061, ticker("XMR", "BTC", "0.00609", "0.00611"));
        assertRate("XMR", "USD", 320.0, ticker("XMR", "USD", "319", "321"));
        assertRate("ETH", "BTC", 0.05, ticker("ETH", "BTC", "0.0499", "0.0501"));
    }

    @Test
    public void doGet_skipsUndesiredTickers() {
        Ticker ethBtc = ticker("ETH", "BTC", "0.0499", "0.0501");
        Ticker ltcBtc = ticker("LTC", "BTC", "0.00079", "0.00081"); // spread over the limit
        Ticker ethLtc = ticker("ETH", "LTC", "61.9", "62.1"); // pair without BTC or XMR
        Set<ExchangeRate> rates = provider.doGet(() -> List.of(ethBtc, ltcBtc, ethLtc));
        assertEquals(1, rates.size());
        assertEquals("ETH", rates.iterator().next().getBaseCurrency());
    }

    @Test
    public void doGet_skipsCurrenciesExcludedByProvider() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("test", Map.of("haveno.price.currency.excludedByProvider", "TEST:ETH,TEST:XMR")));
        ExchangeRateProvider excludingProvider = new ExchangeRateProvider(env, "TEST", "test", Duration.ofMinutes(1)) {
            @Override
            protected Set<ExchangeRate> doGet() {
                return Set.of();
            }
        };
        Set<ExchangeRate> rates = excludingProvider.doGet(() -> List.of(
                ticker("ETH", "BTC", "0.0499", "0.0501"),
                ticker("XMR", "USDT", "319", "321"),
                ticker("XMR", "BTC", "0.00609", "0.00611"),
                ticker("LTC", "XMR", "0.20", "0.20"),
                ticker("LTC", "BTC", "0.0012", "0.0012")));
        assertEquals(1, rates.size());
        assertEquals("LTC", rates.iterator().next().getBaseCurrency());
        assertEquals("BTC", rates.iterator().next().getCounterCurrency());
    }

    @Test
    public void doGet_returnsNoRatesOnFailure() {
        assertTrue(provider.doGet(() -> {
            throw new IllegalStateException("feed failed");
        }).isEmpty());
    }

    private void assertRate(String expectedBase, String expectedCounter, double expectedPrice, Ticker ticker) {
        ExchangeRate rate = provider.toExchangeRate(ticker);
        assertEquals(expectedBase, rate.getBaseCurrency());
        assertEquals(expectedCounter, rate.getCounterCurrency());
        assertEquals(expectedPrice, rate.getPrice(), 1e-12);
        assertEquals("TEST", rate.getProvider());
    }

    private void assertPrice(String expected, Ticker ticker) {
        assertEquals(0, new BigDecimal(expected).compareTo(provider.getPrice(ticker)));
    }

    private static Ticker ticker(String base, String counter, String bid, String ask) {
        return new Ticker.Builder()
                .instrument(new CurrencyPair(base, counter))
                .bid(new BigDecimal(bid))
                .ask(new BigDecimal(ask))
                .build();
    }

    private static Ticker ticker(String bid, String ask, String last) {
        return new Ticker.Builder()
                .instrument(new CurrencyPair("XMR", "EUR"))
                .bid(bid == null ? null : new BigDecimal(bid))
                .ask(ask == null ? null : new BigDecimal(ask))
                .last(last == null ? null : new BigDecimal(last))
                .build();
    }
}
