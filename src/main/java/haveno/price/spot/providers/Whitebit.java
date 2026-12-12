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
import java.util.stream.Collectors;

@Component
class Whitebit extends ExchangeRateProvider {

    private static final List<String> SUPPORTED_SYMBOLS = List.of("BTC_USDT", "XMR_USDT");
    private static final String WHITEBIT_URL = "https://whitebit.com/api/v4/public/orderbook/%s?limit=1";

    public Whitebit(Environment env) {
        super(env, "WHITEBIT", "whitebit", Duration.ofMinutes(1));
    }

    @Override
    public Set<ExchangeRate> doGet() {
        return doGet(() -> SUPPORTED_SYMBOLS.stream()
                .map(symbol -> WebClient.create()
                        .get()
                        .uri(String.format(WHITEBIT_URL, symbol))
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .bodyToMono(WhitebitOrderBook.class)
                        .block(Duration.ofSeconds(30))
                        .toTicker(symbol))
                .collect(Collectors.toList()));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private static class WhitebitOrderBook {
        public Long timestamp; // in seconds
        public List<List<BigDecimal>> bids; // price and amount of each order
        public List<List<BigDecimal>> asks;

        public Ticker toTicker(String symbol) {
            // BTC_USDT, XMR_USDT
            String[] currencies = symbol.split("_");
            return new Ticker.Builder()
                    .instrument(new CurrencyPair(currencies[0], currencies[1]))
                    .bid(bids.get(0).get(0))
                    .ask(asks.get(0).get(0))
                    .timestamp(timestamp == null ? null : new Date(timestamp * 1000))
                    .build();
        }
    }
}
