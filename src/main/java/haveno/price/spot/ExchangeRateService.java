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

package haveno.price.spot;

import haveno.common.util.Tuple2;
import haveno.core.locale.CurrencyUtil;
import haveno.core.util.InlierUtil;
import haveno.price.util.GatedLogging;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.stream.Collectors;

/**
 * High-level {@link ExchangeRate} data operations.
 */
@Service
@Slf4j
class ExchangeRateService {
    private final Environment env;
    private final List<ExchangeRateProvider> providers;
    private final List<ExchangeRateTransformer> transformers;
    private final GatedLogging gatedLogging = new GatedLogging();

    private static final String BTC = "BTC";
    private static final String XMR = "XMR";
    private static final String USD = "USD";
    private static final int MIN_XMR_PROVIDERS = 3;
    private static final double MAX_XMR_DEVIATION = 0.025; // max distance from the median for an exchange to agree with it

    /**
     * Construct an {@link ExchangeRateService} with a list of all
     * {@link ExchangeRateProvider} implementations discovered via classpath scanning.
     *
     * @param providers    all {@link ExchangeRateProvider} implementations in ascending
     *                     order of precedence
     * @param transformers all {@link ExchangeRateTransformer} implementations
     */
    public ExchangeRateService(Environment env,
                               List<ExchangeRateProvider> providers,
                               List<ExchangeRateTransformer> transformers) {
        this.env = env;
        this.providers = providers;
        this.transformers = transformers;
    }

    public Map<String, Object> getAllMarketPrices() {

        // use the same provider snapshot for prices and metadata
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Map<String, List<ExchangeRate>>> exchangeRates = getAllExchangeRates(result);

        // get aggregate exchange rates for xmr
        List<ExchangeRate> aggregateExchangeRates = getAggregateExchangeRatesXmr(exchangeRates);
        aggregateExchangeRates.sort(Comparator.comparing(ExchangeRate::getBaseCurrency).thenComparing(ExchangeRate::getCounterCurrency));

        // return result
        result.put("data", aggregateExchangeRates);
        return result;
    }

    private List<ExchangeRate> getAggregateExchangeRatesXmr(Map<String, Map<String, List<ExchangeRate>>> exchangeRates) {

        // fetch all aggregate rates
        boolean maybeLogDetails = gatedLogging.gatingOperation();
        Map<String, Map<String, ExchangeRate>> aggregateRates = getAggregateExchangeRates(exchangeRates, maybeLogDetails);

        // replace the xmr markets with the xmr price which the exchanges agree on
        ExchangeRate xmrBtcRate = getXmrBtcRate(exchangeRates, maybeLogDetails);
        if (xmrBtcRate == null) return new ArrayList<>();
        aggregateRates.values().forEach(m -> m.remove(XMR));
        aggregateRates.put(XMR, Map.of(BTC, xmrBtcRate));

        // translate each rate to xmr
        Map<String, Map<String, ExchangeRate>> xmrAggregateRates = new HashMap<>();
        aggregateRates.values().stream()
                .flatMap(m -> m.values().stream())
                .forEach(r -> {

                    // translate to xmr
                    ExchangeRate xmrRate = translateExchangeRateToXmr(r, aggregateRates);
                    if (xmrRate == null) return;
                    if (!xmrAggregateRates.containsKey(xmrRate.getBaseCurrency())) xmrAggregateRates.put(xmrRate.getBaseCurrency(), new HashMap<String, ExchangeRate>());
                    if (xmrAggregateRates.containsKey(xmrRate.getBaseCurrency()) && xmrAggregateRates.get(xmrRate.getBaseCurrency()).containsKey(xmrRate.getCounterCurrency())) {
                        log.warn("Replacing existing rate for {}: old={}, new={}",
                                xmrRate.getBaseCurrency() + "/" + xmrRate.getCounterCurrency(),
                                xmrAggregateRates.get(xmrRate.getBaseCurrency()).get(xmrRate.getCounterCurrency()),
                                xmrRate);
                    }
                    xmrAggregateRates.get(xmrRate.getBaseCurrency()).put(xmrRate.getCounterCurrency(), xmrRate);
                });

        // return xmr rates
        return xmrAggregateRates.values().stream()
                .flatMap(m -> m.values().stream())
                .collect(Collectors.toList());
    }

    // Returns the XMR price in BTC as the median of the exchanges, where the price at each
    // exchange is the median of its XMR markets.
    private ExchangeRate getXmrBtcRate(Map<String, Map<String, List<ExchangeRate>>> exchangeRates, boolean maybeLogDetails) {

        // group rates by provider
        Map<String, List<ExchangeRate>> ratesByProvider = exchangeRates.values().stream()
                .flatMap(m -> m.values().stream())
                .flatMap(List::stream)
                .collect(Collectors.groupingBy(ExchangeRate::getProvider));

        // get the median price of the xmr markets of each provider
        List<Double> prices = new ArrayList<>();
        long timestamp = 0;
        for (List<ExchangeRate> providerRates : ratesByProvider.values()) {
            Map<String, Map<String, ExchangeRate>> ownRates = providerRates.stream()
                    .collect(Collectors.groupingBy(ExchangeRate::getBaseCurrency, Collectors.toMap(ExchangeRate::getCounterCurrency, r -> r, (r1, r2) -> r1)));
            List<Double> marketPrices = new ArrayList<>();
            for (ExchangeRate rate : providerRates) {
                ExchangeRate market = getXmrBtcMarketRate(rate, ownRates);
                if (market == null) continue;
                marketPrices.add(market.getPrice());
                timestamp = Math.max(timestamp, market.getTimestamp());
            }
            if (!marketPrices.isEmpty()) prices.add(median(marketPrices));
        }
        // without three exchanges in agreement, bad quotes can skew every derived price
        double price = prices.isEmpty() ? 0 : median(prices);
        long agreeing = prices.stream().filter(p -> Math.abs(p - price) <= price * MAX_XMR_DEVIATION).count();
        if (agreeing < MIN_XMR_PROVIDERS) {
            if (maybeLogDetails && !exchangeRates.isEmpty()) log.warn("Only {} of {} XMR providers agree on a price, publishing no prices", agreeing, prices.size());
            return null;
        }
        return new ExchangeRate(XMR, BTC, price, timestamp, "Haveno-Aggregate");
    }

    // Use the same exchange for both legs so one bad BTC quote cannot affect multiple votes.
    private ExchangeRate getXmrBtcMarketRate(ExchangeRate rate, Map<String, Map<String, ExchangeRate>> ownRates) {
        boolean isXmrBase = rate.getBaseCurrency().equals(XMR);
        if (!isXmrBase && !rate.getCounterCurrency().equals(XMR)) return null;
        String currencyCode = isXmrBase ? rate.getCounterCurrency() : rate.getBaseCurrency();
        if (currencyCode.equals(XMR)) return null;
        double price = isXmrBase ? rate.getPrice() : 1 / rate.getPrice();
        long timestamp = rate.getTimestamp();
        if (!currencyCode.equals(BTC)) {
            ExchangeRate btcRate = getBtcRate(currencyCode, ownRates);
            if (btcRate == null) return null;
            price = btcRate.getBaseCurrency().equals(BTC) ? price / btcRate.getPrice() : price * btcRate.getPrice();
            timestamp = Math.min(timestamp, btcRate.getTimestamp());
        }
        return new ExchangeRate(XMR, BTC, price, timestamp, rate.getProvider());
    }

    // Returns the BTC market for the given currency in either direction.
    private ExchangeRate getBtcRate(String currencyCode, Map<String, Map<String, ExchangeRate>> rates) {
        ExchangeRate fiatRate = rates.getOrDefault(BTC, Map.of()).get(currencyCode);
        return fiatRate != null ? fiatRate : rates.getOrDefault(currencyCode, Map.of()).get(BTC);
    }

    private static double median(List<Double> values) {
        values.sort(Double::compare);
        int middle = values.size() / 2;
        double upper = values.get(middle);
        if (values.size() % 2 == 1) return upper;
        double lower = values.get(middle - 1);
        return lower + (upper - lower) / 2;
    }

    private ExchangeRate translateExchangeRateToXmr(ExchangeRate rate, Map<String, Map<String, ExchangeRate>> aggregateRates) {

        // invert XMR/BTC rate because XMR is counter currency for crypto pairs
        if (rate.getBaseCurrency().equals(XMR) && rate.getCounterCurrency().equals(BTC)) {
            ExchangeRate xmrRate = aggregateRates.get(XMR).get(rate.getCounterCurrency());
            BigDecimal rateBD = new BigDecimal(xmrRate.getPrice());
            BigDecimal inverseRate = (rateBD.compareTo(BigDecimal.ZERO) > 0) ? BigDecimal.ONE.divide(rateBD, 12, RoundingMode.HALF_UP) : BigDecimal.ZERO;
            return new ExchangeRate(
                    BTC,
                    XMR,
                    inverseRate.doubleValue(),
                    rate.getTimestamp(),
                    rate.getProvider());
        }

        // translate to xmr
        ExchangeRate xmrBtcRate = aggregateRates.containsKey(XMR) ? aggregateRates.get(XMR).get(BTC) : null;
        ExchangeRate xmrUsdRate = aggregateRates.containsKey(XMR) ? aggregateRates.get(XMR).get(USD) : null;
        boolean isCryptoPair = CurrencyUtil.isCryptoCurrency(rate.getCounterCurrency());
        if (isCryptoPair) {
            ExchangeRate cryptoUsdRate = aggregateRates.get(rate.getBaseCurrency()).get(USD);
            if (cryptoUsdRate == null) {

                // convert xmr to btc to crypto
                ExchangeRate cryptoBtcRate = aggregateRates.get(rate.getBaseCurrency()).get(BTC);
                if (cryptoBtcRate == null) {
                    log.warn("No {}/BTC rate available", rate.getBaseCurrency());
                    return null;
                }
                if (xmrBtcRate == null) {
                    log.warn("No XMR/BTC rate available");
                    return null;
                }
                return new ExchangeRate(
                        rate.getBaseCurrency(),
                        XMR,
                        BigDecimal.valueOf(cryptoBtcRate.getPrice()).divide(BigDecimal.valueOf(xmrBtcRate.getPrice()), 12, RoundingMode.HALF_UP).doubleValue(),
                        rate.getTimestamp(),
                        "Haveno-Aggregate"
                );
            } else {
                
                // convert xmr to usd to crypto
                if (xmrUsdRate == null) {
                    log.warn("No XMR/USD rate available");
                    return null;
                }
                return new ExchangeRate(
                    rate.getBaseCurrency(),
                    XMR,
                    BigDecimal.valueOf(cryptoUsdRate.getPrice()).divide(BigDecimal.valueOf(xmrUsdRate.getPrice()), 12, RoundingMode.HALF_UP).doubleValue(),
                    rate.getTimestamp(),
                    "Haveno-Aggregate"
                );
            }
        } else {
            
            // convert xmr to btc to fiat
            ExchangeRate btcFiatRate = aggregateRates.get(BTC).get(rate.getCounterCurrency());
            if (btcFiatRate == null) {
                log.warn("No BTC/{} rate available", rate.getCounterCurrency());
                return null;
            }
            if (xmrBtcRate == null) {
                log.warn("No XMR/BTC rate available");
                return null;
            }
            return new ExchangeRate(
                    XMR,
                    rate.getCounterCurrency(),
                    xmrBtcRate.getPrice() * btcFiatRate.getPrice(),
                    rate.getTimestamp(),
                    "Haveno-Aggregate"
            );
        }
    }

    /**
     * For each currency, create an aggregate {@link ExchangeRate} based on the currency's
     * rates from all providers. If multiple providers have rates for the currency, then
     * aggregate price = average of retrieved prices. If a single provider has rates for
     * the currency, then aggregate price = the rate from that provider.
     * 
     * @return all aggregate {@link ExchangeRate}s
     */
    private Map<String, Map<String, ExchangeRate>> getAggregateExchangeRates(Map<String, Map<String, List<ExchangeRate>>> exchangeRates, boolean maybeLogDetails) {

        // aggregate exchange rates
        Map<String, Map<String, ExchangeRate>> aggregateRates = new HashMap<>();
        exchangeRates.forEach((baseCurrencyCode, counterCurrencyMap) -> {
            counterCurrencyMap.forEach((counterCurrencyCode, exchangeRateList) -> {

                // skip if no rates
                if (exchangeRateList.isEmpty()) return;

                // get aggregate rate
                ExchangeRate aggregateRate;
                if (exchangeRateList.size() == 1) {
                    aggregateRate = exchangeRateList.get(0);
                } else {
                    double priceAvg = priceAverageWithOutliersRemoved(exchangeRateList, baseCurrencyCode + "/" + counterCurrencyCode, maybeLogDetails);
                    long aggregateTimestamp = exchangeRateList.stream() // use the most recent timestamp
                            .mapToLong(ExchangeRate::getTimestamp)
                            .max()
                            .getAsLong();
                    aggregateRate = new ExchangeRate(
                            baseCurrencyCode,
                            counterCurrencyCode,
                            priceAvg,
                            aggregateTimestamp,
                            "Haveno-Aggregate");
                }

                // put aggregate rate
                if (!aggregateRates.containsKey(baseCurrencyCode)) aggregateRates.put(baseCurrencyCode, new HashMap<String, ExchangeRate>());
                aggregateRates.get(baseCurrencyCode).put(counterCurrencyCode, aggregateRate);
            });
        });

        // remove rates with the same base and counter currency
        aggregateRates.forEach((baseCurrencyCode, counterCurrencyMap) -> {
            counterCurrencyMap.entrySet().removeIf(entry -> entry.getKey().equals(baseCurrencyCode));
        });
        return aggregateRates;
    }

    private double priceAverageWithOutliersRemoved(
            List<ExchangeRate> exchangeRateList, String contextInfo, boolean logOutliers) {
        final List<Double> yValues = exchangeRateList.stream().
                mapToDouble(ExchangeRate::getPrice).boxed().collect(Collectors.toList());
        Tuple2<Double, Double> tuple = InlierUtil.findInlierRange(yValues, 0, getOutlierStdDeviation());
        double lowerBound = tuple.first;
        double upperBound = tuple.second;
        final List<ExchangeRate> filteredPrices = exchangeRateList.stream()
                .filter(e -> e.getPrice() >= lowerBound)
                .filter(e -> e.getPrice() <= upperBound)
                .collect(Collectors.toList());

        if (filteredPrices.size() < 1) {
            log.error("{}: could not filter, revert to plain average. lowerBound={}, upperBound={}, stdDev={}, yValues={}",
                    contextInfo, lowerBound, upperBound, getOutlierStdDeviation(), yValues);
            return exchangeRateList.stream().mapToDouble(ExchangeRate::getPrice).average().getAsDouble();
        }

        OptionalDouble opt = filteredPrices.stream().mapToDouble(ExchangeRate::getPrice).average();
        // List size > 1, so opt is always set
        double priceAvg = opt.orElseThrow(IllegalStateException::new);

        // log the outlier prices which were removed from the average, if any.
        if (logOutliers) {
            for (ExchangeRate badRate : exchangeRateList.stream()
                    .filter(e -> !filteredPrices.contains(e))
                    .collect(Collectors.toList())) {
                log.info("{} {} outlier price removed:{}, lower/upper bounds:{}/{}, consensus price:{}",
                        badRate.getProvider(),
                        badRate.getBaseCurrency() + "/" + badRate.getCounterCurrency(),
                        badRate.getPrice(),
                        lowerBound,
                        upperBound,
                        priceAvg);
            }
        }
        return priceAvg;
    }

    private double getOutlierStdDeviation() {
        return Double.parseDouble(env.getProperty("haveno.price.outlierStdDeviation", "1.1"));
    }

    /**
     * @param metadata Populated for all known providers, including those without rates.
     * @return Fresh {@link ExchangeRate}s from all providers.
     */
    private Map<String, Map<String, List<ExchangeRate>>> getAllExchangeRates(Map<String, Object> metadata) {
        Map<String, Map<String, List<ExchangeRate>>> exchangeRates = new HashMap<>();
        for (ExchangeRateProvider p : providers) {
            Set<ExchangeRate> providerRates = p.getFreshRates();
            metadata.putAll(getMetadata(p, providerRates));
            if (providerRates == null) continue;
            for (ExchangeRate providerRate : providerRates) {
                if (!exchangeRates.containsKey(providerRate.getBaseCurrency())) exchangeRates.put(providerRate.getBaseCurrency(), new HashMap<String, List<ExchangeRate>>());
                Map<String, List<ExchangeRate>> baseMap = exchangeRates.get(providerRate.getBaseCurrency());
                String counterCurrencyCode = providerRate.getCounterCurrency();
                if (!baseMap.containsKey(counterCurrencyCode)) baseMap.put(counterCurrencyCode, new ArrayList<ExchangeRate>());
                List<ExchangeRate> rates = baseMap.get(counterCurrencyCode);
                rates.add(providerRate);
            }
        }
        return exchangeRates;
    }

    private Map<String, Object> getMetadata(ExchangeRateProvider provider, Set<ExchangeRate> exchangeRates) {
        Map<String, Object> metadata = new LinkedHashMap<>();

        // In case a provider is not available we still want to deliver the data of the
        // other providers, so we catch a possible exception and leave timestamp at 0. The
        // Haveno app will check if the timestamp is in a tolerance window and if it is too
        // old it will show that the price is not available.
        long timestamp = 0;
        try {
            if (exchangeRates != null) {
                timestamp = getTimestamp(provider, exchangeRates);
            }
        } catch (Throwable t) {
            log.error(t.toString());
            if (log.isDebugEnabled())
                t.printStackTrace();
        }

        String prefix = provider.getPrefix();
        metadata.put(prefix + "Ts", timestamp);
        metadata.put(prefix + "Count", exchangeRates == null ? 0 : exchangeRates.size());

        return metadata;
    }

    private long getTimestamp(ExchangeRateProvider provider, Set<ExchangeRate> exchangeRates) {
        return exchangeRates.stream()
                .filter(e -> e.getProvider().startsWith(provider.getName()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No exchange rate data found for " + provider.getName()))
                .getTimestamp();
    }
}
