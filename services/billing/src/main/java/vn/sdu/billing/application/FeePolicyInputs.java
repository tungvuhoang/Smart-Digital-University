package vn.sdu.billing.application;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.billing.domain.FeePolicy;

final class FeePolicyInputs {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private FeePolicyInputs() {}

    static void emptyObject(byte[] raw) {
        decode(raw, Set.of());
    }

    static long price(byte[] raw) {
        var fields = decode(raw, Set.of("unitPriceVnd", "currency"));
        var price = integer(fields.get("unitPriceVnd"));
        if (!"VND".equals(fields.get("currency").asString(null)) || price.signum() <= 0
                || price.compareTo(BigDecimal.valueOf(FeePolicy.MAX_UNIT_PRICE)) > 0) {
            throw BillingFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
        return price.longValueExact();
    }

    static void freeze(byte[] raw) {
        var fields = decode(raw, Set.of("manifestVersion"));
        if (integer(fields.get("manifestVersion")).compareTo(BigDecimal.ONE) != 0) {
            throw BillingFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
    }

    private static BigDecimal integer(JsonNode value) {
        if (!value.isNumber()) {
            throw BillingFailure.INVALID_REQUEST.rejection();
        }
        BigDecimal number = value.decimalValue();
        if (number.scale() > 0 && number.stripTrailingZeros().scale() > 0) {
            throw BillingFailure.INVALID_BUSINESS_CONFIGURATION.rejection();
        }
        return number;
    }

    private static JsonNode decode(byte[] raw, Set<String> fields) {
        if (raw == null) {
            throw BillingFailure.INVALID_REQUEST.rejection();
        }
        try {
            var body = JSON.readTree(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString());
            if (body == null || !body.isObject() || body.size() != fields.size()
                    || !fields.containsAll(body.propertyNames())) {
                throw BillingFailure.INVALID_REQUEST.rejection();
            }
            return body;
        } catch (JacksonException | CharacterCodingException malformed) {
            throw BillingFailure.INVALID_REQUEST.rejection();
        }
    }
}
