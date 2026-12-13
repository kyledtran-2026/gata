package net.peaxy.gata.intake.appconfig;


public enum AppConfigType {
    APP("App Copnfig"),
    ;

    private final String description;

    AppConfigType(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }
}
