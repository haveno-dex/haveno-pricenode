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
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Component
class Htx extends ExchangeRateProvider {

    private static final List<String> SUPPORTED_SYMBOLS = List.of("btcusdt", "xmrusdt");
    private static final String HTX_URL = "https://api.huobi.pro/market/detail/merged?symbol=";

    public Htx(Environment env) {
        super(env, "HTX", "htx", Duration.ofMinutes(1));
    }

    @Override
    public Set<ExchangeRate> doGet() {
        return doGet(() -> SUPPORTED_SYMBOLS.stream()
                .map(symbol -> WebClient.create()
                        .get()
                        .uri(HTX_URL + symbol)
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .bodyToMono(HtxTicker.class)
                        .block(Duration.ofSeconds(30))
                        .toTicker(symbol))
                .collect(Collectors.toList()));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private static class HtxTicker {
        public Date ts;
        public Tick tick;

        public Ticker toTicker(String symbol) {
            // btcusdt, xmrusdt
            return new Ticker.Builder()
                    .instrument(new CurrencyPair(symbol.substring(0, 3).toUpperCase(Locale.ROOT), symbol.substring(3).toUpperCase(Locale.ROOT)))
                    .bid(tick.bid.get(0))
                    .ask(tick.ask.get(0))
                    .timestamp(ts)
                    .build();
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        private static class Tick {
            public List<BigDecimal> bid; // price and amount
            public List<BigDecimal> ask;
        }
    }
}
