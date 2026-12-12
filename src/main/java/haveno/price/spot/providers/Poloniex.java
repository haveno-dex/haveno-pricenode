/*
 * This file is part of Bisq.
 *
 * Bisq is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Bisq is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Bisq. If not, see <http://www.gnu.org/licenses/>.
 */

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

package haveno.price.spot.providers;

import haveno.price.spot.ExchangeRate;
import haveno.price.spot.ExchangeRateProvider;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.knowm.xchange.currency.CurrencyPair;
import org.knowm.xchange.dto.marketdata.Ticker;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Set;

@Component
class Poloniex extends ExchangeRateProvider {

    private static final List<String> SUPPORTED_SYMBOLS = List.of("ETH_BTC", "LTC_BTC", "XMR_BTC", "ZEC_BTC", "BTC_USDT", "XMR_USDT");
    private static final String POLONIEX_URL = "https://api.poloniex.com/markets/ticker24h";
    private static final String PROVIDER_NAME = "POLO";
    public Poloniex(Environment env) {
        super(env, PROVIDER_NAME, "poloniex", Duration.ofMinutes(1));
    }

    @Override
    public Set<ExchangeRate> doGet() {
        return doGet(() -> WebClient.create()
                .get()
                .uri(POLONIEX_URL)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .bodyToFlux(PoloniexTicker.class)
                .filter(PoloniexTicker::isSupportedCurrency)
                .map(PoloniexTicker::toTicker)
                .collectList()
                .block(Duration.ofSeconds(30)));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class PoloniexTicker {
        public String symbol;
        public BigDecimal bid;
        public BigDecimal ask;
        public Date ts;

        public Ticker toTicker() {
            // ETH_BTC, LTC_BTC, XMR_USDT, ...
            String[] currencies = symbol.split("_");
            return new Ticker.Builder()
                    .instrument(new CurrencyPair(currencies[0], currencies[1]))
                    .bid(bid)
                    .ask(ask)
                    .timestamp(ts)
                    .build();
        }

        public boolean isSupportedCurrency() {
            return SUPPORTED_SYMBOLS.contains(symbol);
        }
    }
}
