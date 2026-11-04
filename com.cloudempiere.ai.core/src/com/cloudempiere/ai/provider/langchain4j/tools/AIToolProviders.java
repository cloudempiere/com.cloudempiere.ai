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
        return collect(ctx, Service.locator().list(IAIToolProvider.class).getServices());
    }

    /**
     * The same as {@link #collect(Properties)} over an explicit provider list.
     * Public only so that the separate test bundle can call it.
     */
    public static List<Object> collect(Properties ctx, List<IAIToolProvider> providers) {
        List<IAIToolProvider> sorted = new ArrayList<>(providers);
        sorted.sort(Comparator.comparing(AIToolProviders::nameOf));
        List<Object> tools = new ArrayList<>();
        for (IAIToolProvider provider : sorted) {
            try {
                if (!provider.isAvailable(ctx))
                    continue;
                List<Object> created = provider.createTools(ctx);
                if (created != null)
                    tools.addAll(created);
            } catch (Exception e) {
                log.log(Level.WARNING, "AI tool provider " + nameOf(provider) + " skipped: " + e.getMessage(), e);
            }
        }
        return tools;
    }

    private static String nameOf(IAIToolProvider provider) {
        try {
            String name = provider.getName();
            return name != null ? name : "";
        } catch (Exception e) {
            return "";
        }
    }
}
