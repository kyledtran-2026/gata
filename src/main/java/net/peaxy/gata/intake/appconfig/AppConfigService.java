package net.peaxy.gata.intake.appconfig;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Runtime-editable settings. Concurrent updates of the same type are detected by the version column:
 * the later one fails with ObjectOptimisticLockingFailureException (map it to HTTP 409).
 */
@Service
@Transactional(readOnly = true)
public class AppConfigService {

    private final AppConfigRepository repository;
    private final JsonMapper jsonMapper;

    public AppConfigService(AppConfigRepository repository, JsonMapper jsonMapper) {
        this.repository = repository;
        this.jsonMapper = jsonMapper;
    }

    @Transactional
    public AppConfig getOrCreate(AppConfigType type) {
        repository.insertIfAbsent(type.name());
        return repository.findById(type).orElseThrow();
    }

    public Optional<AppConfig> findByType(AppConfigType type) {
        return repository.findById(type);
    }

    public List<AppConfig> getAll() {
        return repository.findAll();
    }

    public boolean exists(AppConfigType type) {
        return repository.existsById(type);
    }

    @Transactional
    public AppConfig updateParameter(AppConfigType type, String key, Object value) {
        AppConfig config = getOrCreate(type);
        config.put(key, value);
        return repository.save(config);
    }

    @Transactional
    public AppConfig updateParameters(AppConfigType type, Map<String, Object> values) {
        AppConfig config = getOrCreate(type);
        config.putAll(values);
        return repository.save(config);
    }

    @Transactional
    public AppConfig removeParameter(AppConfigType type, String key) {
        AppConfig config = getOrCreate(type);
        config.remove(key);
        return repository.save(config);
    }

    @Transactional
    public void delete(AppConfigType type) {
        repository.deleteById(type);
    }

    /**
     * Typed value, converted with Jackson. JSON numbers come back as Integer, Long or Double depending
     * on their size, so a plain cast or isInstance check fails for, say, Long.class on a small number.
     *
     * @throws IllegalArgumentException if the stored value cannot be converted to the type
     */
    public <T> T getValue(AppConfigType type, String key, Class<T> valueType, T defaultValue) {
        return findByType(type)
                .map(config -> config.get(key))
                .map(value -> jsonMapper.convertValue(value, valueType))
                .orElse(defaultValue);
    }

    public <T> T getValue(AppConfigType type, String key, Class<T> valueType) {
        return getValue(type, key, valueType, null);
    }
}
