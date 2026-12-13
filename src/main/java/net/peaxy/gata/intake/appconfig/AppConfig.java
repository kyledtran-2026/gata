package net.peaxy.gata.intake.appconfig;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.HashMap;
import java.util.Map;

/** One configuration group (row of gata_app_config). */
@Entity
@Table(name = "gata_app_config")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED) // for JPA only
public class AppConfig {

    @Id
    @Enumerated(EnumType.STRING)
    @Column(name = "config_type", length = 64, nullable = false, updatable = false)
    private AppConfigType appConfigType;

    // Mapped natively as JSONB by Hibernate; no AttributeConverter needed.
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "parameters", nullable = false)
    private Map<String, Object> parameters = new HashMap<>();

    // A wrapper type on purpose: with an assigned id, Spring Data decides between persist and merge
    // by whether the version is null. A primitive long would make every new row look existing.
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    public AppConfig(AppConfigType appConfigType) {
        this.appConfigType = appConfigType;
    }

    public Object get(String key) {
        return parameters.get(key);
    }

    public void put(String key, Object value) {
        parameters.put(key, value);
    }

    public void putAll(Map<String, Object> values) {
        parameters.putAll(values);
    }

    public void remove(String key) {
        parameters.remove(key);
    }
}
