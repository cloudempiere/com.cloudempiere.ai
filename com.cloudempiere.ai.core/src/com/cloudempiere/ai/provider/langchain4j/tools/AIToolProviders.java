/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                       *
 * Copyright (C) 2026 Cloudempiere                                            *
 * This program is free software; you can redistribute it and/or modify it    *
 * under the terms version 2 of the GNU General Public License as published   *
 * by the Free Software Foundation. This program is distributed in the hope   *
 * that it will be useful, but WITHOUT ANY WARRANTY; without even the implied *
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
 * See the GNU General Public License for more details.                       *
 * You should have received a copy of the GNU General Public License along    *
 * with this program; if not, write to the Free Software Foundation, Inc.,    *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                     *
 *****************************************************************************/
package com.cloudempiere.ai.provider.langchain4j.tools;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.function.Function;
import java.util.logging.Level;

import org.adempiere.base.Service;
import org.compiere.util.CLogger;

/**
 * Collects the tool objects of all registered {@link IAIToolProvider} services.
 */
public final class AIToolProviders {

    private static final CLogger log = CLogger.getCLogger(AIToolProviders.class);

    private AIToolProviders() {
    }

    /**
     * Tool objects of all available providers, sorted by provider name; failures are logged and skipped.
     * Providers are looked up on each call (no caching), so stopped bundles drop out.
     */
    public static List<Object> collect(Properties ctx) {
        List<?> services = services();
        return services == null ? new ArrayList<>() : collect(ctx, services);
    }

    /**
     * Runtime tools of all available providers ({@link IAIToolProvider#createRuntimeTools}), with the
     * same order, lookup and failure handling as {@link #collect(Properties)}.
     */
    public static List<RuntimeTool> collectRuntime(Properties ctx, RuntimeToolContext call) {
        List<?> services = services();
        return services == null ? new ArrayList<>() : collectRuntime(ctx, call, services);
    }

    /** The provider services, or null when the lookup fails (logged). */
    private static List<?> services() {
        try {
            return Service.locator().list(IAIToolProvider.class).getServices();
        } catch (Exception | LinkageError e) {
            log.log(Level.WARNING, "AI tool providers could not be looked up: " + e, e);
            return null;
        }
    }

    /**
     * The same as {@link #collect(Properties)} over an explicit list of service objects.
     * Public only so that the separate test bundle can call it.
     * <p>
     * The list is raw on purpose: during a hot update a stale service object may implement the
     * {@code IAIToolProvider} of an old bundle revision. Such an object, an object that is no provider, and a
     * provider that throws (also {@link LinkageError}s such as {@code NoClassDefFoundError}) are skipped with a
     * WARNING, so one broken provider never takes down the chat or MCP.
     *
     * @param ctx the caller's context
     * @param providers service objects; null entries and non-providers are skipped
     */
    public static List<Object> collect(Properties ctx, List<?> providers) {
        return collectFrom(providers, provider -> provider.createTools(ctx), ctx);
    }

    /**
     * The same as {@link #collectRuntime(Properties, RuntimeToolContext)} over an explicit list of service objects, with the same
     * rules as {@link #collect(Properties, List)}. Public only so that the separate test bundle can call it.
     */
    public static List<RuntimeTool> collectRuntime(Properties ctx, RuntimeToolContext call, List<?> providers) {
        return collectFrom(providers, provider -> provider.createRuntimeTools(ctx, call), ctx);
    }

    private static <T> List<T> collectFrom(List<?> providers, Function<IAIToolProvider, List<T>> create,
            Properties ctx) {
        List<Candidate> sorted = new ArrayList<>();
        if (providers != null) {
            for (Object service : providers) {
                if (service != null)
                    sorted.add(new Candidate(service, nameOf(service)));
            }
        }
        sorted.sort(Comparator.comparing(Candidate::name));
        List<T> tools = new ArrayList<>();
        for (Candidate candidate : sorted) {
            try {
                if (!(candidate.service() instanceof IAIToolProvider provider)) {
                    log.log(Level.WARNING, "AI tool provider service " + candidate.service().getClass().getName()
                            + " skipped: it does not implement IAIToolProvider of this bundle (stale bundle?)");
                    continue;
                }
                if (!provider.isAvailable(ctx))
                    continue;
                List<T> created = create.apply(provider);
                if (created != null) {
                    for (T tool : created) {
                        if (tool != null)
                            tools.add(tool);
                    }
                }
            } catch (Exception | LinkageError e) {
                log.log(Level.WARNING, "AI tool provider " + candidate.label() + " skipped: " + e, e);
            }
        }
        return tools;
    }

    /** The sort key: the provider name, or "" when the object is no provider or getName fails. */
    private static String nameOf(Object service) {
        try {
            if (service instanceof IAIToolProvider provider) {
                String name = provider.getName();
                return name != null ? name : "";
            }
        } catch (Exception | LinkageError e) {
            log.log(Level.FINE, "AI tool provider name unavailable: " + e);
        }
        return "";
    }

    private record Candidate(Object service, String name) {
        String label() {
            String className;
            try {
                className = service.getClass().getName();
            } catch (Exception | LinkageError e) {
                className = "?";
            }
            return name.isEmpty() ? className : name + " (" + className + ")";
        }
    }
}
