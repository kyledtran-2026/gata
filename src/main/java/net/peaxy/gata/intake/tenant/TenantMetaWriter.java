package net.peaxy.gata.intake.tenant;

import net.peaxy.gata.intake.objectstore.ObjectKeys;
import net.peaxy.gata.intake.objectstore.ObjectStoreService;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Writes {@code _meta.json} for customers and projects (Phase 1 design, section 4.3). The file is
 * for people browsing the bucket; Postgres is the source of truth.
 *
 * <p>Callers write it inside their transaction after the flush, so the object exists before the row
 * that it describes is committed (design 4.4). If the write fails, the transaction rolls back.
 */
@Component
class TenantMetaWriter {

    private final ObjectStoreService store;
    private final JsonMapper json;

    TenantMetaWriter(ObjectStoreService store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    void customer(Customer customer) {
        write(ObjectKeys.customerPrefix(customer.getObjectName()), "customer", customer);
    }

    void project(Customer customer, Project project) {
        write(ObjectKeys.projectPrefix(customer.getObjectName(), project.getObjectName()), "project", project);
    }

    private void write(String prefix, String type, TenantEntity entity) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("type", type);
        meta.put("id", entity.getId().toString());
        meta.put("name", entity.getName());
        meta.put("objectName", entity.getObjectName());
        meta.put("created", String.valueOf(entity.getCreated()));
        meta.put("updated", String.valueOf(entity.getUpdated()));
        store.putBytes(ObjectKeys.meta(prefix), json.writeValueAsBytes(meta), "application/json");
    }
}
