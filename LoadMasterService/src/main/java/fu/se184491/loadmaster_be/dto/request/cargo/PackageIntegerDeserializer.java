package fu.se184491.loadmaster_be.dto.request.cargo;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.core.JacksonException;

/** Package integer fields must never silently truncate fractional JSON numbers. */
public final class PackageIntegerDeserializer extends StdDeserializer<Integer> {
    public PackageIntegerDeserializer() { super(Integer.class); }
    @Override
    public Integer deserialize(JsonParser parser, DeserializationContext context) throws JacksonException {
        if (parser.hasToken(JsonToken.VALUE_NUMBER_INT)) return parser.getIntValue();
        if (parser.hasToken(JsonToken.VALUE_STRING)) {
            try { return Integer.valueOf(parser.getText().trim()); }
            catch (NumberFormatException ignored) { /* Use the field-aware API error below. */ }
        }
        return context.reportInputMismatch(Integer.class, "Expected an integer without a fractional part");
    }
}
