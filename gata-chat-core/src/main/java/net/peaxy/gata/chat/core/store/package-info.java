/**
 * Where loaded releases live and how they are searched. Each GATA-CHAT flavor implements
 * {@link net.peaxy.gata.chat.core.store.ReleaseStore} on its own database, and every implementation
 * passes {@code ReleaseStoreContract} in this module's tests.
 */
@NullMarked
package net.peaxy.gata.chat.core.store;

import org.jspecify.annotations.NullMarked;
