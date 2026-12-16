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
package com.cloudempiere.ai.test.unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.chat.IChatFileReceiver;
import com.cloudempiere.ai.component.ChatFileWait;
import com.cloudempiere.ai.test.categories.UnitTest;

/** The chat waits for the result of a file (CLD-3178): until it is there, the chat is closed or it takes too long. */
@UnitTest
public class ChatFileWaitTest {

    private static final IChatFileReceiver.Result READ = new IChatFileReceiver.Result("read", null);

    private final Pool pool = new Pool();
    private final Properties ctx = new Properties();
    private final List<IChatFileReceiver.Result> shown = new ArrayList<>();
    private int asked;
    private int readAfter = 3;
    private boolean open = true;
    private RuntimeException failure;

    private final IChatFileReceiver receiver = new IChatFileReceiver() {
        @Override
        public boolean isOn(Properties ctx) {
            return true;
        }

        @Override
        public Receipt receive(Properties ctx, String fileName, byte[] content) {
            throw new AssertionError("the file was given already");
        }

        @Override
        public Optional<Result> result(Properties given, String pending) {
            assertThat(given).as("the person's context, not the thread's").isSameAs(ctx);
            assertThat(pending).isEqualTo("77");
            asked++;
            if (failure != null)
                throw failure;
            return asked < readAfter ? Optional.empty() : Optional.of(READ);
        }
    };

    private void run() {
        new ChatFileWait(receiver, ctx, "77", () -> open, shown::add).start(pool);
        while (!pool.tasks.isEmpty())
            pool.tasks.poll().run();
    }

    @Test
    void theResultIsShownOnceAndTheQuestionsEnd() {
        run();
        assertThat(asked).isEqualTo(3);
        assertThat(shown).containsExactly(READ);
    }

    @Test
    void aClosedChatIsNotAskedFor() {
        open = false;
        run();
        assertThat(asked).isZero();
        assertThat(shown).isEmpty();
    }

    @Test
    void itGivesUp() {
        readAfter = Integer.MAX_VALUE;
        run();
        assertThat(asked).isEqualTo(ChatFileWait.MAX_CHECKS);
        assertThat(shown).isEmpty();
    }

    @Test
    void aFailureEndsTheWait() {
        failure = new IllegalStateException("no database");
        run();
        assertThat(asked).isEqualTo(1);
        assertThat(shown).isEmpty();
    }

    /** Keeps the tasks for the test to run one by one. */
    private static final class Pool extends ScheduledThreadPoolExecutor {
        private final Deque<Runnable> tasks = new ArrayDeque<>();

        Pool() {
            super(1);
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable task, long delay, TimeUnit unit) {
            tasks.add(task);
            return null;
        }
    }
}
