package dev.tollgate.limits;

import dev.tollgate.TollgateProperties;
import dev.tollgate.TollgateProperties.Price;
import dev.tollgate.TollgateProperties.Target;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/**
 * What an answer would cost at the provider's published prices. Lookup order: "provider/model",
 * then "provider/*", then "default". The default is deliberately expensive, so a model missing
 * from the table can't be used to dodge a budget.
 */
@Component
public class PriceTable {

    private final Map<String, Price> prices;

    PriceTable(TollgateProperties properties) {
        this.prices = properties.prices() == null ? Map.of() : properties.prices();
        if (!prices.containsKey("default")) {
            throw new IllegalStateException("tollgate.prices.default must be set");
        }
    }

    public long costMicros(Target target, Usage usage) {
        Price price = prices.get(target.provider() + "/" + target.model());
        if (price == null) {
            price = prices.get(target.provider() + "/*");
        }
        if (price == null) {
            price = prices.get("default");
        }
        // Dollars per million tokens × tokens = millionths of a dollar. Round up: never under-charge.
        BigDecimal micros = price.input().multiply(BigDecimal.valueOf(usage.promptTokens()))
                .add(price.output().multiply(BigDecimal.valueOf(usage.completionTokens())));
        return micros.setScale(0, RoundingMode.CEILING).longValueExact();
    }
}
