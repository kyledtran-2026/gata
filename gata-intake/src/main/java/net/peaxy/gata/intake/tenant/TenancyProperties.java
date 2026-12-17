package net.peaxy.gata.intake.tenant;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Tenancy settings ({@code gata.tenancy.*}).
 *
 * <p>GATA-IN runs as one deployment per customer (docs/intake/tenancy-readiness.md). The guard makes
 * that model enforceable: a deployment meant for one customer refuses to get a second one by
 * mistake, for example a script pointed at the wrong base URL.
 *
 * <p>It only refuses. It never resolves "the customer": services still take the customer or
 * project id from the caller (rule R2), so turning the guard off for a shared deployment changes
 * nothing else.
 *
 * @param singleCustomer when true, creating a customer while an active one exists is refused with
 *                       409. Soft-deleted customers do not count, so a customer can be replaced.
 */
@ConfigurationProperties("gata.tenancy")
public record TenancyProperties(@DefaultValue("false") boolean singleCustomer) {
}
