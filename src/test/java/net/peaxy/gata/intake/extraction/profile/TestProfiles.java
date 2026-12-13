package net.peaxy.gata.intake.extraction.profile;

import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.Map;

/** The built-in profiles as conventions, loaded once for all tests. */
public final class TestProfiles {

    public static final YAMLMapper YAML = new YAMLMapper();
    private static final Map<String, BuiltinProfiles.Builtin> BUILTINS = BuiltinProfiles.load(YAML);

    public static final PatternConventions MIL_STD = conventions("mil-std");
    public static final PatternConventions GENERIC = conventions("generic");

    private TestProfiles() {
    }

    public static PatternConventions conventions(String name) {
        return new PatternConventions(BUILTINS.get(name).profile());
    }
}
