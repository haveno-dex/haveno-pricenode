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
import org.springframework.core.env.StandardEnvironment;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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

    private void assertPrice(String expected, Ticker ticker) {
        assertEquals(0, new BigDecimal(expected).compareTo(provider.getPrice(ticker)));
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
