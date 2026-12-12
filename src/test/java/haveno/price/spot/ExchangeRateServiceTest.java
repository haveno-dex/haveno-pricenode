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

package haveno.price.spot;

import haveno.core.locale.CurrencyUtil;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.google.common.collect.Sets;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.HttpStatus;

import javax.annotation.Nullable;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

import static java.lang.Thread.sleep;
import static java.util.Arrays.asList;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

public class ExchangeRateServiceTest {

    /**
     * Logback version of the Slf4j logger used by {@link ExchangeRateService}. This
     * allows us to test if specific messages were logged.
     * See https://stackoverflow.com/a/52229629
     */
    private static Logger exchangeRateServiceLogger;
    private static final String LIST_APPENDER_NAME = "testListAppender";

    @BeforeAll
    static void setup() {
        // Get the logger object for logs in ExchangeRateService
        exchangeRateServiceLogger = (Logger) LoggerFactory.getLogger(ExchangeRateService.class);
        exchangeRateServiceLogger.info("Setup started");

        // Initiate and append a ListAppender, which allows us to programmatically inspect
        // log messages
        ListAppender<ILoggingEvent> listAppender = new ListAppender<>();
        listAppender.setName(LIST_APPENDER_NAME);
        listAppender.start();
        exchangeRateServiceLogger.info("Setup finished");
        exchangeRateServiceLogger.addAppender(listAppender);
    }

    @Test
    public void getAllMarketPrices_withNoExchangeRates_logs_Exception() {
        int numberOfCurrencyPairsOnExchange = 0;
        ExchangeRateProvider dummyProvider = buildDummyExchangeRateProvider(numberOfCurrencyPairsOnExchange);
        Map<String, Object> retrievedData = new ExchangeRateService(
                new StandardEnvironment(), Collections.singletonList(dummyProvider), Collections.emptyList()).getAllMarketPrices();
        doSanityChecksForRetrievedDataSingleProvider(retrievedData, dummyProvider, numberOfCurrencyPairsOnExchange);

        // No exchange rates provided by this exchange, two things should happen
        // A) the timestamp should be set to 0
        // B) an error should be logged

        // A) Check that timestamp was set to 0
        // This allows Haveno clients to eventually disregard data from this provider
        assertEquals(0L, retrievedData.get(dummyProvider.getPrefix() + "Ts"));

        // B) Check that an error is logged
        // Log msg has the format: java.lang.IllegalStateException: No exchange rate data
        // found for ExchangeName-JzfP1
        List<ILoggingEvent> logsList = ((ListAppender) exchangeRateServiceLogger.getAppender(LIST_APPENDER_NAME)).list;
        logsList.stream().reduce((first, second) -> second).ifPresentOrElse(loggingEvent -> {
            assertEquals(Level.ERROR, loggingEvent.getLevel());
            assertTrue(loggingEvent.getMessage().endsWith("No exchange rate data found for " + dummyProvider.getName()));
        }, () -> fail("Expected exception log message not found"));
    }

    @Test
    public void getAllMarketPrices_withSingleExchangeRate() {
        int numberOfCurrencyPairsOnExchange = 1;
        ExchangeRateProvider dummyProvider = buildDummyExchangeRateProvider(numberOfCurrencyPairsOnExchange);
        Map<String, Object> retrievedData = new ExchangeRateService(
                new StandardEnvironment(), Collections.singletonList(dummyProvider), Collections.emptyList()).getAllMarketPrices();
        doSanityChecksForRetrievedDataSingleProvider(retrievedData, dummyProvider, 0); // one exchange cannot price xmr

        // One rate was provided by this provider, so the timestamp should not be 0
        assertNotEquals(0L, retrievedData.get(dummyProvider.getPrefix() + "Ts"));
    }

    @Test
    public void getAllMarketPrices_withMultipleProviders_differentCurrencyCodes() {
        int numberOfCurrencyPairsOnExchange = 1;
        List<ExchangeRateProvider> providers = withXmrPrice(
            buildDummyExchangeRateProvider(numberOfCurrencyPairsOnExchange),
            buildDummyExchangeRateProvider(numberOfCurrencyPairsOnExchange));
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();

        doSanityChecksForRetrievedDataMultipleProviders(retrievedData, providers);
        checkHavenoIndexCalculationNoOutliers(validateAndGetRetrievedRates(retrievedData), providers);

        // One rate was provided by each provider in this service, so the timestamp
        // (for both providers) should not be 0
        assertNotEquals(0L, retrievedData.get(providers.get(0).getPrefix() + "Ts"));
        assertNotEquals(0L, retrievedData.get(providers.get(1).getPrefix() + "Ts"));
    }

    /**
     * Test scenario
     */
    @Test
    public void getAllMarketPrices_oneProvider_considerBlueUpdates() {
        String excludedCcvString = "LBP";
        Set<String> rateCurrencyCodes = Sets.newHashSet("ARS", "USD", "LBP", "EUR");
        String providerExcludedCcvString = "HUOBI:BRL,BINANCE:GBP,BINANCE:SEK";
        Environment mockedEnvironment = mock(Environment.class);
        when(mockedEnvironment.getProperty(eq("haveno.price.cryptocurrency.excluded"), anyString())).thenReturn("");
        when(mockedEnvironment.getProperty(eq("haveno.price.fiatcurrency.excluded"), anyString())).thenReturn(excludedCcvString);
        when(mockedEnvironment.getProperty(eq("haveno.price.currency.excludedByProvider"), anyString())).thenReturn(providerExcludedCcvString);
        ExchangeRateProvider dummyProvider = buildDummyExchangeRateProvider(rateCurrencyCodes, mockedEnvironment);
        ExchangeRateService service = new ExchangeRateService(mockedEnvironment, List.of(dummyProvider), List.of());

        Map<String, Object> retrievedData = service.getAllMarketPrices();

        doSanityChecksForRetrievedDataMultipleProviders(retrievedData, List.of(dummyProvider));

    }

    /**
     * Tests the scenario when multiple providers have rates for the same currencies
     */
    @Test
    public void getAllMarketPrices_withMultipleProviders_overlappingCurrencyCodes() {

        // List of currencies for which multiple providers will have exchange rates
        Set<String> rateCurrencyCodes = Sets.newHashSet("AUD", "CAD", "CHF");

        // Create several dummy providers, each providing their own rates for the same set of currencies
        List<ExchangeRateProvider> providers = withXmrPrice(
                buildDummyExchangeRateProvider(rateCurrencyCodes, null),
                buildDummyExchangeRateProvider(rateCurrencyCodes, null));
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();
        doSanityChecksForRetrievedDataMultipleProviders(retrievedData, providers);
        checkHavenoIndexCalculationNoOutliers(validateAndGetRetrievedRates(retrievedData), providers);

        // At least one rate was provided by each provider in this service, so the
        // timestamp (for both providers) should not be 0
        assertNotEquals(0L, retrievedData.get(providers.get(0).getPrefix() + "Ts"));
        assertNotEquals(0L, retrievedData.get(providers.get(1).getPrefix() + "Ts"));
    }

    @Test
    public void testStaleRatesRemoved() {
        String fiatCoin = "BRL";
        // insert a stale rate
        long staleTimestamp = 10000L;
        Long validTimestamp = System.currentTimeMillis();
        List<ExchangeRateProvider> providers = withXmrPrice(
                buildDummyExchangeRateProviderWithRateAndTimestamp("mercadoBitcoin", fiatCoin, 129000.0, staleTimestamp),
                buildDummyExchangeRateProviderWithRateAndTimestamp("coinGecko", fiatCoin, 129000.0, validTimestamp),
                buildDummyExchangeRateProviderWithRateAndTimestamp("binance", fiatCoin, 131000.0, validTimestamp));
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();
        doSanityChecksForRetrievedDataMultipleProviders(retrievedData, providers);
        // check that the provider's stale rate was excluded resulting in 0 rates and a 0 timestamp
        assertEquals("0", retrievedData.get("mercadoBitcoinTs").toString());
        assertEquals("0", retrievedData.get("mercadoBitcoinCount").toString());
        // check that other providers are unaffected
        assertEquals("1", retrievedData.get("coinGeckoCount").toString());
        assertEquals("1", retrievedData.get("binanceCount").toString());
        assertEquals(validTimestamp.toString(), retrievedData.get("coinGeckoTs").toString());
        assertEquals(validTimestamp.toString(), retrievedData.get("binanceTs").toString());
        // exclude the stale rate without writing back to the provider cache
        assertEquals(Map.of("BTC/XMR", 1.0, "XMR/BRL", 130000.0), getPricesByPair(retrievedData));
        assertEquals(1, providers.get(0).get().size());
    }

    /**
     * Tests that the XMR price is the median of the exchanges, where the price at each
     * exchange is the median of its XMR markets, and that all prices are derived from it
     */
    @Test
    public void getAllMarketPrices_xmrPriceIsMedianOfMarketsAndExchanges() {
        List<ExchangeRateProvider> providers = asList(
                buildDummyExchangeRateProviderWithRates("kraken", Map.of(
                        "XMR/USD", 290.0, // 0.0058 btc
                        "USDT/XMR", 1 / 295.0, // 0.0059 btc
                        "XMR/EUR", 240.0, // 0.0060 btc
                        "XMR/BTC", 0.008,
                        "BTC/USD", 50000.0,
                        "BTC/EUR", 40000.0,
                        "USDT/BTC", 1 / 50000.0,
                        "ETH/BTC", 0.05)),
                buildDummyExchangeRateProviderWithRates("bitfinex", Map.of("XMR/BTC", 0.0062)),
                buildDummyExchangeRateProviderWithRates("poloniex", Map.of("XMR/BTC", 0.0061)),
                buildDummyExchangeRateProviderWithRates("whitebit", Map.of("XMR/BTC", 0.0063)),
                buildDummyExchangeRateProviderWithRates("coingecko", Map.of("BTC/USD", 0.0)), // invalid price
                buildDummyExchangeRateProviderWithRates("htx", Map.of("USDT/XMR", 1 / 320.0, "USDT/BTC", 1 / 50000.0))); // 0.0064 btc
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();

        // kraken's median market is 0.00595 btc, so the median of the exchanges is 0.0062 btc, whereas
        // it is 0.0063 btc with kraken's mean market and the median of all markets is 0.00615 btc
        Map<String, Double> prices = getPricesByPair(retrievedData);
        assertEquals(5, prices.size());
        assertEquals(1 / 0.0062, prices.get("BTC/XMR"), 1e-9);
        assertEquals(310.0, prices.get("XMR/USD"), 1e-9);
        assertEquals(248.0, prices.get("XMR/EUR"), 1e-9);
        assertEquals(1 / 310.0, prices.get("USDT/XMR"), 1e-12);
        assertEquals(0.05 / 0.0062, prices.get("ETH/XMR"), 1e-9);
    }

    /**
     * Tests that the XMR market of an exchange is converted to BTC with the BTC price of
     * the same exchange, not with the aggregate BTC price
     */
    @Test
    public void getAllMarketPrices_xmrMarketUsesBtcPriceOfSameExchange() {
        List<ExchangeRateProvider> providers = asList(
                buildDummyExchangeRateProviderWithRates("kraken", Map.of("XMR/USD", 300.0, "BTC/USD", 50000.0)), // 0.0060 btc
                buildDummyExchangeRateProviderWithRates("bitfinex", Map.of("XMR/USD", 306.0, "BTC/USD", 51000.0)), // 0.0060 btc
                buildDummyExchangeRateProviderWithRates("htx", Map.of("XMR/USD", 330.0, "BTC/USD", 55000.0))); // 0.0060 btc
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();

        // the aggregate btc price is 50500 usd, without the outlier
        Map<String, Double> prices = getPricesByPair(retrievedData);
        assertEquals(2, prices.size());
        assertEquals(1 / 0.0060, prices.get("BTC/XMR"), 1e-9);
        assertEquals(303.0, prices.get("XMR/USD"), 1e-9);
    }

    /**
     * Tests that prices are derived without an XMR/BTC market, and that an XMR market
     * is not published when its price cannot be derived
     */
    @Test
    public void getAllMarketPrices_withoutXmrBtcMarket() {
        List<ExchangeRateProvider> providers = asList(
                buildDummyExchangeRateProviderWithRates("kraken", Map.of(
                        "XMR/USD", 300.0, // 0.0060 btc
                        "XMR/BRL", 1500.0,
                        "BTC/USD", 50000.0,
                        "BTC/EUR", 40000.0)),
                buildDummyExchangeRateProviderWithRates("bitfinex", Map.of("XMR/USD", 310.0, "BTC/USD", 50000.0)), // 0.0062 btc
                buildDummyExchangeRateProviderWithRates("htx", Map.of("USDT/XMR", 1 / 300.0, "USDT/BTC", 1 / 50000.0)),
                buildDummyExchangeRateProviderWithRates("whitebit", Map.of("USDT/XMR", 1 / 310.0, "USDT/BTC", 1 / 50000.0)));
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();

        // the median of the exchanges is 0.0061 btc
        Map<String, Double> prices = getPricesByPair(retrievedData);
        assertEquals(4, prices.size());
        assertEquals(1 / 0.0061, prices.get("BTC/XMR"), 1e-9);
        assertEquals(305.0, prices.get("XMR/USD"), 1e-9);
        assertEquals(1 / 305.0, prices.get("USDT/XMR"), 1e-12);
        assertEquals(244.0, prices.get("XMR/EUR"), 1e-9);
    }

    @Test
    public void getAllMarketPrices_requiresThreeExchangesInAgreementToDerivePrices() {
        ExchangeRateProvider first = buildDummyExchangeRateProviderWithRates("first", Map.of(
                "XMR/BTC", 0.006, "XMR/USD", 300.0, "BTC/USD", 50000.0, "BTC/EUR", 40000.0));
        ExchangeRateProvider second = buildDummyExchangeRateProviderWithRates("second", Map.of("XMR/BTC", 0.06, "XMR/USD", 3000.0));
        ExchangeRateProvider third = buildDummyExchangeRateProviderWithRates("third", Map.of("XMR/BTC", 0.006));
        ExchangeRateProvider fourth = buildDummyExchangeRateProviderWithRates("fourth", Map.of("XMR/BTC", 0.006));
        ExchangeRateService service = new ExchangeRateService(new StandardEnvironment(), List.of(first, second, third, fourth), List.of());
        Map<String, Double> prices = getPricesByPair(service.getAllMarketPrices());
        assertEquals(240.0, prices.get("XMR/EUR"), 1e-9);
        assertEquals(1 / 0.006, prices.get("BTC/XMR"), 1e-9);

        // two exchanges in agreement publish no prices, whether the others are far off or stale
        third.put(Set.of(new ExchangeRate("XMR", "BTC", 0.06, System.currentTimeMillis(), "third")));
        assertTrue(getPricesByPair(service.getAllMarketPrices()).isEmpty());
        third.put(Set.of(new ExchangeRate("XMR", "BTC", 0.006, 10000L, "third")));
        assertTrue(getPricesByPair(service.getAllMarketPrices()).isEmpty());
        second.put(Set.of());
        assertTrue(getPricesByPair(service.getAllMarketPrices()).isEmpty());

        // an exchange agrees with the median when it is within 2.5% of it
        second.put(Set.of(new ExchangeRate("XMR", "BTC", 0.00613, System.currentTimeMillis(), "second")));
        assertEquals(240.0, getPricesByPair(service.getAllMarketPrices()).get("XMR/EUR"), 1e-9);
        second.put(Set.of(new ExchangeRate("XMR", "BTC", 0.00616, System.currentTimeMillis(), "second")));
        assertTrue(getPricesByPair(service.getAllMarketPrices()).isEmpty());
    }

    @Test
    public void getAllMarketPrices_signalsMissingAgreementToClients() {
        ExchangeRateProvider first = buildDummyExchangeRateProviderWithRates("first", Map.of("XMR/BTC", 0.005, "XMR/BRL", 1500.0));
        ExchangeRateProvider second = buildDummyExchangeRateProviderWithRates("second", Map.of("XMR/BTC", 0.005));
        ExchangeRateProvider third = buildDummyExchangeRateProviderWithRates("third", Map.of());
        ExchangeRateService service = new ExchangeRateService(new StandardEnvironment(), List.of(first, second, third), List.of());
        ExchangeRateController controller = new ExchangeRateController(service);

        // an xmr market alone is not published
        var response = controller.getAllMarketPrices();
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertTrue(getPricesByPair(response.getBody()).isEmpty());

        third.put(Set.of(new ExchangeRate("XMR", "BTC", 0.005, System.currentTimeMillis(), "third")));
        response = controller.getAllMarketPrices();
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(Map.of("BTC/XMR", 200.0), getPricesByPair(response.getBody()));
    }

    @Test
    public void getAllMarketPrices_doesNotReuseOneBtcQuoteAcrossExchanges() {
        List<ExchangeRateProvider> providers = List.of(
                buildDummyExchangeRateProviderWithRates("first", Map.of("XMR/BTC", 0.006)),
                buildDummyExchangeRateProviderWithRates("second", Map.of("USDT/XMR", 1 / 300.0)),
                buildDummyExchangeRateProviderWithRates("third", Map.of("USDT/XMR", 1 / 300.0)),
                buildDummyExchangeRateProviderWithRates("fourth", Map.of("USDT/BTC", 1 / 50000.0)));
        ExchangeRateService service = new ExchangeRateService(new StandardEnvironment(), providers, List.of());
        assertTrue(getPricesByPair(service.getAllMarketPrices()).isEmpty());
    }

    @Test
    public void havenoIndexCalculation_oneOutlierPriceWideRange() {
        String fiatCoin = "BRL";
        List<ExchangeRateProvider> providers = withXmrPrice(
                buildDummyExchangeRateProviderWithRate("mercadoBitcoin", fiatCoin, 1.0),  // outlier - low
                buildDummyExchangeRateProviderWithRate("coinGecko", fiatCoin, 129000.0),
                buildDummyExchangeRateProviderWithRate("binance", fiatCoin, 131000.0));
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();
        doSanityChecksForRetrievedDataMultipleProviders(retrievedData, providers);
        checkHavenoIndexCalculationWithOutlier(validateAndGetRetrievedRates(retrievedData), providers, Collections.singletonList("mercadoBitcoin"));
    }

    @Test
    public void havenoIndexCalculation_oneOutlierPriceCloseRange() {
        String fiatCoin = "BRL";
        List<ExchangeRateProvider> providers = withXmrPrice(
                buildDummyExchangeRateProviderWithRate("mercadoBitcoin", fiatCoin, 124545.5),
                buildDummyExchangeRateProviderWithRate("coinGecko", fiatCoin, 124083.752),
                buildDummyExchangeRateProviderWithRate("binance", fiatCoin, 124726.0));
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();
        doSanityChecksForRetrievedDataMultipleProviders(retrievedData, providers);
        checkHavenoIndexCalculationWithOutlier(validateAndGetRetrievedRates(retrievedData), providers, Collections.singletonList("coinGecko"));
    }

    @Test
    public void havenoIndexCalculation_twoOutlierPrices() {
        String fiatCoin = "GBP";
        List<ExchangeRateProvider> providers = withXmrPrice(
                buildDummyExchangeRateProviderWithRate("bitstamp", fiatCoin, 20788.0),
                buildDummyExchangeRateProviderWithRate("bitfinex", fiatCoin, 19780.0), // outlier - low
                buildDummyExchangeRateProviderWithRate("kraken", fiatCoin, 20795.0),
                buildDummyExchangeRateProviderWithRate("kucoin", fiatCoin, 20695.0),
                buildDummyExchangeRateProviderWithRate("coinGecko", fiatCoin, 20774.0),
                buildDummyExchangeRateProviderWithRate("binance", fiatCoin, 21361.48), // outlier - high
                buildDummyExchangeRateProviderWithRate("coinbasePro", fiatCoin, 20798.25));
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();
        doSanityChecksForRetrievedDataMultipleProviders(retrievedData, providers);
        checkHavenoIndexCalculationWithOutlier(validateAndGetRetrievedRates(retrievedData), providers, List.of("binance", "bitfinex"));
    }

    @Test
    public void havenoIndexCalculation_altcoinOutlierPrices() {
        String altcoin = "ETH";
        List<ExchangeRateProvider> providers = withXmrPrice(
                buildDummyExchangeRateProviderWithRate("bitflyer", altcoin, 0.06262),
                buildDummyExchangeRateProviderWithRate("bitstamp", altcoin, 0.0625939),
                buildDummyExchangeRateProviderWithRate("kraken", altcoin, 0.06259),
                buildDummyExchangeRateProviderWithRate("kucoin", altcoin, 0.06258),
                buildDummyExchangeRateProviderWithRate("coinGecko", altcoin, 0.06264487),
                buildDummyExchangeRateProviderWithRate("binance", altcoin, 0.05),   // outlier - low
                buildDummyExchangeRateProviderWithRate("poloniex", altcoin, 0.07),  // outlier - high
                buildDummyExchangeRateProviderWithRate("coinbasePro", altcoin, 0.06259));
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();
        doSanityChecksForRetrievedDataMultipleProviders(retrievedData, providers);
        checkHavenoIndexCalculationWithOutlier(validateAndGetRetrievedRates(retrievedData), providers, List.of("binance", "poloniex"));
    }

    @Test
    public void havenoIndexCalculation_allSamePricesAltcoin() {
        String altcoin = "DOGE";
        List<ExchangeRateProvider> providers = withXmrPrice(
                buildDummyExchangeRateProviderWithRate("bitfinex", altcoin, 2.37E-6),
                buildDummyExchangeRateProviderWithRate("kraken", altcoin, 2.37E-6),
                buildDummyExchangeRateProviderWithRate("coinbasePro", altcoin, 2.37E-6));
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();
        doSanityChecksForRetrievedDataMultipleProviders(retrievedData, providers);
        checkHavenoIndexCalculationNoOutliers(validateAndGetRetrievedRates(retrievedData), providers);
    }

    @Test
    public void havenoIndexCalculation_allSamePricesFiat() {
        String fiat = "USD";
        List<ExchangeRateProvider> providers = withXmrPrice(
                buildDummyExchangeRateProviderWithRate("bitfinex", fiat, 10000.0),
                buildDummyExchangeRateProviderWithRate("kraken", fiat, 10000.0),
                buildDummyExchangeRateProviderWithRate("coinbasePro", fiat, 10000.0));
        Map<String, Object> retrievedData = new ExchangeRateService(new StandardEnvironment(), providers, Collections.emptyList()).getAllMarketPrices();
        doSanityChecksForRetrievedDataMultipleProviders(retrievedData, providers);
        checkHavenoIndexCalculationNoOutliers(validateAndGetRetrievedRates(retrievedData), providers);
    }

    /**
     * Tests the scenario when currencies are excluded from the PriceNode feed via configuration settings
     */
    @Test
    public void getAllMarketPrices_withMultipleProviders_excludedCurrencyCodes() {
        String excludedCcyString = "USD,EUR";
        String providerExcludedCcyString = "HUOBI:BRL,BINANCE:GBP,BINANCE:SEK";
        Environment mockedEnvironment = mock(Environment.class);
        when(mockedEnvironment.getProperty(eq("haveno.price.fiatcurrency.excluded"), anyString())).thenReturn(excludedCcyString);
        when(mockedEnvironment.getProperty(eq("haveno.price.currency.excludedByProvider"), anyString())).thenReturn(providerExcludedCcyString);

        class MockedExchangeRateProvider extends ExchangeRateProvider {
            MockedExchangeRateProvider() {
                super(mockedEnvironment, "ExchangeName", "EXCH", Duration.ofDays(1));
            }

            @Override
            public boolean isRunning() {
                return true;
            }

            @Override
            public Set<ExchangeRate> doGet() {
                HashSet<ExchangeRate> exchangeRates = new HashSet<>();
                // Simulate rates for all the supported ccys
                for (String rateCurrencyCode : getSupportedFiatCurrencies()) {
                    exchangeRates.add(new ExchangeRate(
                            "XMR",
                            rateCurrencyCode,
                            ThreadLocalRandom.current().nextDouble(1, 1000), // random price
                            System.currentTimeMillis(),
                            getName())); // ExchangeRateProvider name
                }
                return exchangeRates;
            }
        }

        Logger exchangeRateProviderLogger;
        String LIST_APPENDER_NAME2 = "testListAppender2";
        exchangeRateProviderLogger = (Logger) LoggerFactory.getLogger(MockedExchangeRateProvider.class);
        ListAppender<ILoggingEvent> listAppender2 = new ListAppender<>();
        listAppender2.setName(LIST_APPENDER_NAME2);
        listAppender2.start();
        exchangeRateProviderLogger.addAppender(listAppender2);

        // we request rates for all currencies, and check that:
        //   (a) the provider supplies more currency rates than the number of currencies we are trying to exclude (sanity test),
        //   (b) the number of missing currency rates equals the number of currencies we told PriceNode to exclude,
        //   (c) none of the rates supplied are for an excluded currency.

        Set<String> excludedFiatCurrencies = new HashSet<>(asList(excludedCcyString.split(",")));
        MockedExchangeRateProvider mockedExchangeRateProvider = new MockedExchangeRateProvider();
        Set<ExchangeRate> exchangeRates = mockedExchangeRateProvider.doGet();
        assertTrue(exchangeRates.size() > excludedFiatCurrencies.size());
        int numSortedFiatCurrencies = CurrencyUtil.getAllSortedFiatCurrencies().size();
        int numCurrenciesFromProvider = mockedExchangeRateProvider.getSupportedFiatCurrencies().size();
        int missingCurrencyCount = numSortedFiatCurrencies - numCurrenciesFromProvider;
        assertEquals(missingCurrencyCount, excludedFiatCurrencies.size());
        for (ExchangeRate exchangeRate : exchangeRates) {
            assertFalse(excludedCcyString.contains(exchangeRate.getCounterCurrency()));
        }
        List<ILoggingEvent> logsList = ((ListAppender) exchangeRateProviderLogger.getAppender(LIST_APPENDER_NAME2)).list;
        assertEquals(3, logsList.size());
        assertEquals(Level.INFO, logsList.get(1).getLevel());
        assertTrue(logsList.get(0).getFormattedMessage().endsWith("will refresh every PT24H"));
        assertTrue(logsList.get(1).getFormattedMessage().endsWith("fiat currencies excluded: [USD, EUR]"));
        assertTrue(logsList.get(2).getFormattedMessage().endsWith("fiat currencies supported: " + numCurrenciesFromProvider));
    }

    /**
     * Performs generic sanity checks on the response format and contents.
     *
     * @param retrievedData                   Response data retrieved from the {@link ExchangeRateService}
     * @param provider                        {@link ExchangeRateProvider} available to the
     *                                        {@link ExchangeRateService}
     * @param numberOfCurrencyPairsOnExchange Number of currency pairs this exchange was
     *                                        initiated with
     */
    private void doSanityChecksForRetrievedDataSingleProvider(Map<String, Object> retrievedData,
                                                              ExchangeRateProvider provider,
                                                              int numberOfCurrencyPairsOnExchange) {
        // Check response structure
        doSanityChecksForRetrievedDataMultipleProviders(retrievedData, asList(provider));

        // Check that the amount of provided exchange rates matches expected value
        // For one provider, the amount of rates of that provider should be the total
        // amount of rates in the response
        List<ExchangeRate> retrievedRates = (List<ExchangeRate>) retrievedData.get("data");
        assertEquals(numberOfCurrencyPairsOnExchange, retrievedRates.size());
    }


    private List<ExchangeRate> validateAndGetRetrievedRates(Map<String, Object> retrievedData) {
        // Check validity of the data field
        List<ExchangeRate> retrievedRates = (List<ExchangeRate>) retrievedData.get("data");
        assertNotNull(retrievedRates);

        // It should contain no duplicate ExchangeRate objects
        int uniqueRates = Sets.newHashSet(retrievedRates).size();
        int totalRates = retrievedRates.size();
        assertEquals(uniqueRates, totalRates, "Found duplicate rates in data field");

        // Test that each pair is unique
        Set<List<String>> seenPairs = new HashSet<List<String>>();
        for (ExchangeRate retrievedRate : retrievedRates) {
            List<String> pair = Arrays.asList(retrievedRate.getBaseCurrency(), retrievedRate.getCounterCurrency());
            assertFalse(seenPairs.contains(pair), "Found duplicate pair " + pair);
            seenPairs.add(pair);
        }

        return retrievedRates;
    }

    private Map<String, Double> getPricesByPair(Map<String, Object> retrievedData) {
        Map<String, Double> prices = new HashMap<>();
        for (ExchangeRate rate : validateAndGetRetrievedRates(retrievedData)) {
            prices.put(rate.getBaseCurrency() + "/" + rate.getCounterCurrency(), rate.getPrice());
        }
        return prices;
    }

    /**
     * Performs generic sanity checks on the response format and contents.
     *
     * @param retrievedData Response data retrieved from the {@link ExchangeRateService}
     * @param providers     List of all {@link ExchangeRateProvider#getPrefix()} the
     *                      {@link ExchangeRateService} uses
     */
    private void doSanityChecksForRetrievedDataMultipleProviders(Map<String, Object> retrievedData,
                                                                 List<ExchangeRateProvider> providers) {
        // Check the correct amount of entries were present in the service response:
        // The timestamp and the count fields are per provider, so N providers means N
        // times those fields timestamp (x N) + count (x N) + price data (stored as a list
        // under the key "data"). So expected size is Nx2 + 1.
        int n = providers.size();
        assertEquals(n * 2 + 1, retrievedData.size());
        for (ExchangeRateProvider provider : providers) {
            String providerPrefix = provider.getPrefix();
            assertNotNull(retrievedData.get(providerPrefix + "Ts"));
            assertNotNull(retrievedData.get(providerPrefix + "Count"));
        }
    }

    private void checkHavenoIndexCalculationNoOutliers(List<ExchangeRate> retrievedData,
                                                      List<ExchangeRateProvider> providers) {
        checkHavenoIndexCalculation(retrievedData, providers, Collections.emptyList());
    }

    private void checkHavenoIndexCalculationWithOutlier(List<ExchangeRate> retrievedData,
                                           List<ExchangeRateProvider> providers,
                                           List<String> outlierProviderNames) {
        checkHavenoIndexCalculation(retrievedData, providers, outlierProviderNames);
    }

    // checks that the haveno index equals the average of all retrieved btc quotes, with xmr priced at 1 btc
    private void checkHavenoIndexCalculation(List<ExchangeRate> retrievedRates,
                                           List<ExchangeRateProvider> providers,
                                           List<String> optionalOutlierProviderNames) {
        Map<String, ExchangeRate> currencyCodeToExchangeRateFromService = new HashMap<>();
        for (ExchangeRate retrievedRate : retrievedRates) {
            String otherCurrency = "XMR".equals(retrievedRate.getBaseCurrency()) ? retrievedRate.getCounterCurrency() : retrievedRate.getBaseCurrency();
            if (currencyCodeToExchangeRateFromService.containsKey(otherCurrency)) throw new RuntimeException("Found duplicate rates for currency code " + otherCurrency);
            currencyCodeToExchangeRateFromService.put(otherCurrency, retrievedRate);
        }

        Map<String, List<ExchangeRate>> currencyCodeToExchangeRatesFromProviders = new HashMap<>();
        for (ExchangeRateProvider p : providers) {
            for (ExchangeRate exchangeRate : p.get()) {
                if ("XMR".equals(exchangeRate.getBaseCurrency())) continue;
                String currencyCode = "BTC".equals(exchangeRate.getBaseCurrency()) ? exchangeRate.getCounterCurrency() : exchangeRate.getBaseCurrency();
                if (currencyCodeToExchangeRatesFromProviders.containsKey(currencyCode)) {
                    List<ExchangeRate> l = new ArrayList<>(currencyCodeToExchangeRatesFromProviders.get(currencyCode));
                    l.add(exchangeRate);
                    currencyCodeToExchangeRatesFromProviders.put(currencyCode, l);
                } else {
                    currencyCodeToExchangeRatesFromProviders.put(currencyCode, Collections.singletonList(exchangeRate));
                }
            }
        }
        // For each ExchangeRate which is covered by multiple providers, ensure the rate
        // value is an average
        currencyCodeToExchangeRatesFromProviders.forEach((currencyCode, exchangeRateList) -> {
            ExchangeRate actualHavenoIndex = currencyCodeToExchangeRateFromService.get(currencyCode);
            OptionalDouble testHavenoIndex = exchangeRateList.stream()
                    .filter(e -> !optionalOutlierProviderNames.contains(e.getProvider()))
                    .mapToDouble(ExchangeRate::getPrice)
                    .average();


            // Ensure that the ExchangeRateService correctly aggregates exchange rates
            // from multiple providers. If multiple providers contain rates for a
            // currency, the service should return a single aggregate rate
            // Expected value for aggregate rate = avg(provider rates)
            // This formula works for any number of providers for a specific currency
            assertEquals(testHavenoIndex.getAsDouble(), actualHavenoIndex.getPrice(), 1e-12, "Service returned incorrect aggregate rate");
        });
    }


    /**
     * @param numberOfRatesAvailable Number of exchange rates this provider returns
     * @return Dummy {@link ExchangeRateProvider} providing rates for
     * "numberOfRatesAvailable" random currency codes
     */
    private ExchangeRateProvider buildDummyExchangeRateProvider(int numberOfRatesAvailable) {
        ExchangeRateProvider dummyProvider = new ExchangeRateProvider(
                new StandardEnvironment(),
                "ExchangeName-" + getRandomAlphaNumericString(5),
                "EXCH-" + getRandomAlphaNumericString(3),
                Duration.ofDays(1)) {

            @Override
            public boolean isRunning() {
                return true;
            }

            @Override
            protected Set<ExchangeRate> doGet() {
                HashSet<ExchangeRate> exchangeRates = new HashSet<>();

                // Simulate the required amount of rates
                for (int i = 0; i < numberOfRatesAvailable; i++) {
                    exchangeRates.add(new ExchangeRate(
                            // random symbol, avoid duplicates
                            "DUM-" + getRandomAlphaNumericString(3),
                            "BTC",
                            ThreadLocalRandom.current().nextDouble(1, 1000), // random price
                            System.currentTimeMillis(),
                            getName())); // ExchangeRateProvider name
                }

                return exchangeRates;
            }
        };

        // Initialize provider
        dummyProvider.start();
        try {
            sleep(1000);
        } catch (InterruptedException e) {
        }
        dummyProvider.stop();

        return dummyProvider;
    }

    private ExchangeRateProvider buildDummyExchangeRateProvider(Set<String> rateCurrencyCodes, @Nullable Environment env) {
        ExchangeRateProvider dummyProvider = new ExchangeRateProvider(
                env == null ? new StandardEnvironment() : env,
                "ExchangeName-" + getRandomAlphaNumericString(5),
                "EXCH-" + getRandomAlphaNumericString(3),
                Duration.ofDays(1)) {

            @Override
            public boolean isRunning() {
                return true;
            }

            @Override
            protected Set<ExchangeRate> doGet() {
                HashSet<ExchangeRate> exchangeRates = new HashSet<>();

                // Simulate the required amount of rates
                for (String rateCurrencyCode : rateCurrencyCodes) {
                    exchangeRates.add(new ExchangeRate(
                            "BTC",
                            rateCurrencyCode,
                            ThreadLocalRandom.current().nextDouble(1, 1000), // random price
                            System.currentTimeMillis(),
                            getName())); // ExchangeRateProvider name
                }

                return exchangeRates;
            }
        };

        // Initialize provider
        dummyProvider.start();
        try {
            sleep(1000);
        } catch (InterruptedException e) {
        }
        dummyProvider.stop();

        return dummyProvider;
    }

    private ExchangeRateProvider buildDummyExchangeRateProviderWithRate(
            String providerName, String currencyCode, Double rate) {
        return buildDummyExchangeRateProviderWithRateAndTimestamp(
                providerName, currencyCode, rate, System.currentTimeMillis());
    }
    private ExchangeRateProvider buildDummyExchangeRateProviderWithRateAndTimestamp(
            String providerName, String currencyCode, Double rate, long timestamp) {
        ExchangeRateProvider dummyProvider = new ExchangeRateProvider(
                new StandardEnvironment(),
                providerName,
                providerName,
                Duration.ofDays(1)) {

            @Override
            public boolean isRunning() {
                return true;
            }

            @Override
            protected Set<ExchangeRate> doGet() {
                HashSet<ExchangeRate> exchangeRates = new HashSet<>();
                boolean isFiat = CurrencyUtil.isFiatCurrency(currencyCode);
                exchangeRates.add(new ExchangeRate(
                        isFiat ? "BTC" : currencyCode,
                        isFiat ? currencyCode : "BTC",
                        rate,
                        timestamp,
                        getName())); // ExchangeRateProvider name
                return exchangeRates;
            }
        };

        // Initialize provider
        dummyProvider.start();
        try {
            sleep(1000);
        } catch (InterruptedException e) {
        }
        dummyProvider.stop();
        return dummyProvider;
    }

    private ExchangeRateProvider buildDummyExchangeRateProviderWithRates(String providerName, Map<String, Double> pricesByPair) {
        var dummyProvider = new ExchangeRateProvider(
                new StandardEnvironment(),
                providerName,
                providerName,
                Duration.ofDays(1)) {

            @Override
            protected Set<ExchangeRate> doGet() {
                HashSet<ExchangeRate> exchangeRates = new HashSet<>();
                pricesByPair.forEach((pair, price) -> exchangeRates.add(new ExchangeRate(
                        pair.split("/")[0],
                        pair.split("/")[1],
                        price,
                        System.currentTimeMillis(),
                        getName()))); // ExchangeRateProvider name
                return exchangeRates;
            }
        };

        dummyProvider.put(dummyProvider.doGet());
        dummyProvider.stop();
        return dummyProvider;
    }

    // adds three exchanges which price xmr at 1 btc, so that the xmr price of a currency equals its btc price
    private List<ExchangeRateProvider> withXmrPrice(ExchangeRateProvider... providers) {
        List<ExchangeRateProvider> result = new ArrayList<>(asList(providers));
        for (String name : List.of("xmr1", "xmr2", "xmr3")) result.add(buildDummyExchangeRateProviderWithRates(name, Map.of("XMR/BTC", 1.0)));
        return result;
    }

    private static String getRandomAlphaNumericString(int length) {
        if (length <= 0) {
            throw new IllegalArgumentException("Length must be positive");
        }

        String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder(length);

        for (int i = 0; i < length; i++) {
            int index = random.nextInt(chars.length());
            sb.append(chars.charAt(index));
        }

        return sb.toString();
    }
}
