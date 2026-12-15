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
package com.cloudempiere.command.ai;

import java.util.Properties;
import java.util.function.Supplier;

import org.adempiere.util.ServerContext;
import org.adempiere.util.ServerContextPropertiesWrapper;

/**
 * Runs core code with the caller's context as the thread's server context. Core calls such as
 * {@code MRole.getDefault} and loading a role write into {@code Env.getCtx()}; on a LangChain4j tool or pool thread
 * that context belongs to another session (CLD-3132). The previous context is restored afterwards.
 */
final class CallerContext {

    private CallerContext() {
    }

    static <T> T call(Properties ctx, Supplier<T> work) {
        if (ctx instanceof ServerContextPropertiesWrapper) {
            // Env.getCtx() itself: it already reads the thread's context, and setting it as that context would make
            // every read call itself (StackOverflowError, CLD-3167)
            return work.get();
        }
        Properties previous = ServerContext.getCurrentInstance();
        ServerContext.setCurrentInstance(ctx);
        try {
            return work.get();
        } finally {
            ServerContext.setCurrentInstance(previous);
        }
    }
}
