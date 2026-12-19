package net.peaxy.gata.intake.catalog;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.util.ClassUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Every {@link Catalogued} enum, checked once at startup: what {@code GET /api/v1/enums} serves and
 * {@link CodedValueVerifier} compares with the schema.
 *
 * <p>The checks run when the catalog is built, so a mistake in an enum (two constants with one
 * code, an empty label, an annotated class that is not an enum) stops startup with a list of every
 * problem, rather than reaching a UI as a value it cannot show. Built from {@link Spec}s rather than
 * Spring beans, so tests build one from a few test enums.
 */
public final class EnumCatalog {

    /** The package scanned: both modules' code, so enums of {@code gata-core} are found as well. */
    public static final String BASE_PACKAGE = "net.peaxy.gata";

    private static final Pattern NAME = Pattern.compile("[a-z][A-Za-z0-9]*");
    private static final Pattern COLUMN = Pattern.compile("[a-z_][a-z0-9_]*\\.[a-z_][a-z0-9_]*");

    /**
     * What {@link Catalogued} says about a type, read from the annotation in one place
     * ({@link #of(Class)}), so the checks in {@link EnumCatalog#of(Collection)} work on plain values
     * and tests describe their enums without annotating them. An annotated test enum would be found
     * by {@link #scan()} in every test that starts the application.
     *
     * @param columns {@code table.column} of each column storing the codes
     */
    public record Spec(Class<?> type, String name, String description, List<String> columns) {

        public Spec {
            columns = List.copyOf(columns);
        }

        /** The spec a {@code @Catalogued} type declares. */
        public static Spec of(Class<?> type) {
            Catalogued annotation = type.getAnnotation(Catalogued.class);
            if (annotation == null) {
                throw new IllegalArgumentException(type.getName() + " is not @Catalogued");
            }
            return new Spec(type, annotation.name(), annotation.description(), List.of(annotation.columns()));
        }
    }

    private final List<CatalogEntry> entries;
    private final Map<String, CatalogEntry> byName;
    private final Map<String, CatalogEntry> byColumn;

    private EnumCatalog(List<CatalogEntry> entries) {
        this.entries = List.copyOf(entries);
        this.byName = entries.stream().collect(Collectors.toUnmodifiableMap(CatalogEntry::name, Function.identity()));
        Map<String, CatalogEntry> columns = new HashMap<>();
        entries.forEach(e -> e.columns().forEach(c -> columns.put(c, e)));
        this.byColumn = Map.copyOf(columns);
    }

    /** Every {@code @Catalogued} type under {@link #BASE_PACKAGE}, nested enums included. */
    public static EnumCatalog scan() {
        // Enums are not beans, so the bean-class candidate check is replaced by isIndependent:
        // top-level and static nested types, and every nested enum is static.
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
                return definition.getMetadata().isIndependent();
            }
        };
        scanner.addIncludeFilter(new AnnotationTypeFilter(Catalogued.class));
        ClassLoader loader = EnumCatalog.class.getClassLoader();
        List<Spec> specs = new ArrayList<>();
        for (BeanDefinition candidate : scanner.findCandidateComponents(BASE_PACKAGE)) {
            specs.add(Spec.of(ClassUtils.resolveClassName(candidate.getBeanClassName(), loader)));
        }
        return of(specs);
    }

    /**
     * The catalog of the given specs, sorted by name.
     *
     * @throws IllegalStateException listing every problem found, when there is any
     */
    public static EnumCatalog of(Collection<Spec> specs) {
        List<String> problems = new ArrayList<>();
        List<CatalogEntry> entries = new ArrayList<>();
        Map<String, String> names = new HashMap<>();
        Map<String, String> columns = new HashMap<>();
        for (Spec spec : specs) {
            Class<?> type = spec.type();
            String where = type.getName();
            if (!type.isEnum()) {
                problems.add(where + " is catalogued but not an enum");
                continue;
            }
            if (!CodedValue.class.isAssignableFrom(type)) {
                problems.add(where + " is catalogued but does not implement CodedValue");
                continue;
            }
            String name = spec.name();
            if (!NAME.matcher(name).matches()) {
                problems.add(where + ": catalog name '" + name + "' is not lower camel case");
            }
            String previous = names.putIfAbsent(name, where);
            if (previous != null) {
                problems.add(where + ": catalog name '" + name + "' is already used by " + previous);
            }
            if (spec.description().isBlank()) {
                problems.add(where + ": the catalog description is empty");
            }
            for (String column : spec.columns()) {
                if (!COLUMN.matcher(column).matches()) {
                    problems.add(where + ": column '" + column + "' is not table.column in lower case");
                }
                String owner = columns.putIfAbsent(column, name);
                if (owner != null) {
                    problems.add(where + ": column " + column + " is already claimed by " + owner);
                }
            }
            List<CatalogEntry.Value> values = values(type, where, problems);
            entries.add(new CatalogEntry(name, spec.description(), spec.columns(), values));
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("The enum catalog has " + problems.size() + " problem"
                    + (problems.size() == 1 ? "" : "s") + ":\n  - " + String.join("\n  - ", problems));
        }
        entries.sort(Comparator.comparing(CatalogEntry::name));
        return new EnumCatalog(entries);
    }

    private static List<CatalogEntry.Value> values(Class<?> type, String where, List<String> problems) {
        Object[] constants = type.getEnumConstants();
        if (constants.length == 0) {
            problems.add(where + " has no constants");
        }
        List<CatalogEntry.Value> values = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        for (int i = 0; i < constants.length; i++) {
            CodedValue value = (CodedValue) constants[i];
            String constant = where + "." + ((Enum<?>) value).name();
            String code = value.code();
            if (code == null || code.isBlank()) {
                problems.add(constant + " has no code");
                continue;
            }
            if (!codes.add(code)) {
                problems.add(constant + ": code '" + code + "' is used by another constant");
            }
            if (value.label() == null || value.label().isBlank()) {
                problems.add(constant + " has no label");
            }
            if (value.description() == null || value.description().isBlank()) {
                problems.add(constant + " has no description");
            }
            values.add(new CatalogEntry.Value(code, value.label(), value.description(), i + 1, value.attributes()));
        }
        return values;
    }

    /** Every entry, sorted by name. */
    public List<CatalogEntry> entries() {
        return entries;
    }

    public Optional<CatalogEntry> find(String name) {
        return Optional.ofNullable(byName.get(name));
    }

    /** The entry whose enum is stored in {@code table.column}, if one claims it. */
    public Optional<CatalogEntry> forColumn(String column) {
        return Optional.ofNullable(byColumn.get(column));
    }

    /** Every claimed {@code table.column}. */
    public Set<String> columns() {
        return byColumn.keySet();
    }
}
