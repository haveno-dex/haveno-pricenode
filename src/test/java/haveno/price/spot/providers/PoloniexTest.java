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

package haveno.price.spot.providers;

import haveno.price.AbstractExchangeRateProviderTest;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.knowm.xchange.dto.marketdata.Ticker;
import org.springframework.core.env.StandardEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Slf4j
public class PoloniexTest extends AbstractExchangeRateProviderTest {

    @Test
    public void doGet_successfulCall() {
        doGet_successfulCall(new Poloniex(new StandardEnvironment()));
    }

    @Test
    public void toTicker_preservesBidAskAndRecordTime() throws Exception {
        String json = """
                {"symbol":"XMR_BTC","bid":"0.007051","ask":"0.00717","close":"0.00704","ts":1797098333555}
                """;
        Ticker ticker = new ObjectMapper().readValue(json, Poloniex.PoloniexTicker.class).toTicker();
        assertEquals("XMR/BTC", ticker.getInstrument().toString());
        assertEquals("0.007051", ticker.getBid().toPlainString());
        assertEquals("0.00717", ticker.getAsk().toPlainString());
        assertEquals(1797098333555L, ticker.getTimestamp().getTime());
    }
}
