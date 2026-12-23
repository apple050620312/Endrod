package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.SimpleServicesManager;
import org.slf4j.Logger;

/**
 * 直接執行的外掛取得排隊外掛提供的服務時，換成會先排隊的代理物件；其他情況照原樣交出，
 * 因為外掛之間常用 {@code instanceof} 判斷提供者。
 */
public final class PluginServices extends SimpleServicesManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** 是否已經提醒過。用 {@link ClassValue} 才不會讓已經卸載的外掛留在記憶體裡。 */
    private static final ClassValue<AtomicBoolean> WARNED = new ClassValue<>() {
        @Override
        protected AtomicBoolean computeValue(final Class<?> type) {
            return new AtomicBoolean();
        }
    };

    @Override
    public <T> T load(final Class<T> service) {
        final RegisteredServiceProvider<T> registration = this.getRegistration(service);
        return registration == null ? null : registration.getProvider();
    }

    @Override
    public <T> RegisteredServiceProvider<T> getRegistration(final Class<T> service) {
        final RegisteredServiceProvider<T> registration = super.getRegistration(service);
        return registration != null && needsQueue(registration) ? wrap(registration) : registration;
    }

    @Override
    public <T> List<RegisteredServiceProvider<T>> getRegistrations(final Class<T> service) {
        final List<RegisteredServiceProvider<T>> registrations = super.getRegistrations(service);
        if (!PluginTiers.isActive()) {
            return registrations;
        }
        final List<RegisteredServiceProvider<T>> result = new ArrayList<>(registrations.size());
        for (final RegisteredServiceProvider<T> registration : registrations) {
            result.add(needsQueue(registration) ? wrap(registration) : registration);
        }
        return List.copyOf(result);
    }

    private static boolean needsQueue(final RegisteredServiceProvider<?> registration) {
        if (!PluginTiers.isQueued(registration.getPlugin())) {
            return false;
        }
        final PluginMeta caller = PluginTiers.caller();
        return caller != null && !PluginTiers.isQueued(caller);
    }

    private static <T> RegisteredServiceProvider<T> wrap(final RegisteredServiceProvider<T> registration) {
        final Class<T> service = registration.getService();
        if (!service.isInterface()) {
            if (WARNED.get(service).compareAndSet(false, true)) {
                LOGGER.warn("服務 {} 不是介面，直接執行的外掛呼叫它時不會排隊", service.getName());
            }
            return registration;
        }
        return new RegisteredServiceProvider<>(service, wrap(service, registration.getProvider(), registration.getPlugin()),
            registration.getPriority(), registration.getPlugin());
    }

    static <T> T wrap(final Class<T> service, final T provider, final Plugin owner) {
        return service.cast(Proxy.newProxyInstance(service.getClassLoader(), new Class<?>[] {service}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class && method.getName().equals("equals")) {
                return args[0] == proxy || provider.equals(args[0]);
            }
            final PluginCalls.Scope scope = TickThread.isTickThread() ? PluginCalls.enter(owner) : null;
            try {
                return method.invoke(provider, args);
            } catch (final InvocationTargetException ex) {
                throw ex.getCause();
            } finally {
                PluginCalls.exit(scope);
            }
        }));
    }
}
