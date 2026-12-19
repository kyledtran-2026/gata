package net.peaxy.gata.intake.catalog;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * One catalogued enum as the API serves it.
 *
 * @param name        the catalog name ({@code stepStatus})
 * @param columns     {@code table.column} of each column storing the codes; empty for values only the API carries
 * @param values      in declaration order
 */
public record CatalogEntry(String name, String description, List<String> columns, List<Value> values) {

    public CatalogEntry {
        columns = List.copyOf(columns);
        values = List.copyOf(values);
    }

    /** The codes in declaration order, for the verifier. */
    public List<String> codes() {
        return values.stream().map(Value::code).toList();
    }

    /**
     * One value of the enum.
     *
     * @param order      1 for the first constant declared: the order a UI sorts and lists filters in
     * @param attributes further facts ({@code Step}: id, phase, service); left out of JSON when empty
     */
    public record Value(String code, String label, String description, int order,
                        @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, @Nullable Object> attributes) {
    }
}
