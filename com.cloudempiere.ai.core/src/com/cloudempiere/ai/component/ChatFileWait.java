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
package com.cloudempiere.ai.component;

import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;

import org.compiere.util.CLogger;

import com.cloudempiere.ai.chat.IChatFileReceiver;
import com.cloudempiere.ai.chat.IChatFileReceiver.Result;
import com.cloudempiere.ai.util.AuthorisedUserContext;

/**
 * Asks an {@link IChatFileReceiver} until a file given to the chat is done (CLD-3178): on a thread of the pool, with a copy of the
 * person's context, and only while the chat is open. It gives up after a while: the file waits in the inbox all the same.
 */
public final class ChatFileWait {

    private static final CLogger log = CLogger.getCLogger(ChatFileWait.class);

    static final int CHECK_SECONDS = 2;
    /** A queue that takes longer is busy or stopped: the chat has said already that the file waits in the inbox. */
    public static final int MAX_CHECKS = 60;

    private final IChatFileReceiver receiver;
    private final Properties ctx;
    private final String pending;
    private final BooleanSupplier open;
    private final Consumer<Result> done;

    /**
     * @param ctx  a copy of the person's context, {@link AuthorisedUserContext#capture()}
     * @param open whether someone can still see the result
     * @param done gets the result once, on the thread of the pool
     */
    public ChatFileWait(IChatFileReceiver receiver, Properties ctx, String pending, BooleanSupplier open, Consumer<Result> done) {
        this.receiver = receiver;
        this.ctx = ctx;
        this.pending = pending;
        this.open = open;
        this.done = done;
    }

    public void start(ScheduledExecutorService pool) {
        next(pool, 1);
    }

    private void next(ScheduledExecutorService pool, int check) {
        pool.schedule(AuthorisedUserContext.runAs(ctx, () -> {
            if (!open.getAsBoolean())
                return;
            try {
                Optional<Result> result = receiver.result(ctx, pending);
                if (result.isPresent())
                    done.accept(result.get());
                else if (check < MAX_CHECKS)
                    next(pool, check + 1);
            } catch (RuntimeException | LinkageError e) {
                // the file is safe in the inbox; only the news of it is missing here
                log.log(Level.WARNING, "No result for a file given to the chat: " + e, e);
            }
        }), CHECK_SECONDS, TimeUnit.SECONDS);
    }
}
