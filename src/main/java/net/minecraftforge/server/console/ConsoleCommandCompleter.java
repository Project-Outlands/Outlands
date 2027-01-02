/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.server.console;

import static com.google.common.base.Preconditions.checkNotNull;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.minecraft.server.dedicated.DedicatedServer;
import org.jline.reader.Candidate;
import org.jline.reader.Completer;
import org.jline.reader.LineReader;
import org.jline.reader.ParsedLine;

final class ConsoleCommandCompleter implements Completer
{
    private static final Logger logger = LogManager.getLogger();
    private final DedicatedServer server;

    public ConsoleCommandCompleter(DedicatedServer server)
    {
        this.server = checkNotNull(server, "server");
    }

    @Override
    public void complete(LineReader reader, ParsedLine line, List<Candidate> candidates)
    {
        String buffer = line.line();
        boolean prefix;
        if (buffer.isEmpty() || buffer.charAt(0) != '/')
        {
            buffer = '/' + buffer;
            prefix = false;
        }
        else
        {
            prefix = true;
        }

        final String input = buffer;
        try
        {
            java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> suggestionsFuture =
                    new java.util.concurrent.CompletableFuture<>();
            Future<?> started = this.server.callFromMainThread(() -> {
                net.minecraftforge.common.command.CommandSource source =
                        net.minecraftforge.common.command.CommandSource.fromSender(this.server, this.server);
                net.minecraftforge.common.command.ServerCommandBridge
                        .getSuggestions(this.server, source, input, input.length(), this.server.getPosition())
                        .whenComplete((value, failure) -> {
                            if (failure != null) suggestionsFuture.completeExceptionally(failure);
                            else suggestionsFuture.complete(value);
                        });
                return null;
            });
            started.get(2, TimeUnit.SECONDS);
            com.mojang.brigadier.suggestion.Suggestions suggestions = suggestionsFuture.get(2, TimeUnit.SECONDS);
            if (suggestions != null && !suggestions.isEmpty())
            {
                for (com.mojang.brigadier.suggestion.Suggestion s : suggestions.getList())
                {
                    String val = s.getText();
                    if (val != null && !val.isEmpty())
                    {
                        boolean hasPrefix = prefix || val.charAt(0) != '/';
                        String clean = hasPrefix ? val : val.substring(1);
                        String descr = s.getTooltip() != null ? s.getTooltip().getString() : null;
                        candidates.add(new Candidate(clean, clean, null, descr, null, null, true));
                    }
                }
                return;
            }
            Future<List<String>> legacy = this.server.callFromMainThread(() ->
                    this.server.getTabCompletions(this.server, input, this.server.getPosition(), false));
            for (String completion : legacy.get(2, TimeUnit.SECONDS))
            {
                if (!completion.isEmpty())
                {
                    boolean hasPrefix = prefix || completion.charAt(0) != '/';
                    candidates.add(new Candidate(hasPrefix ? completion : completion.substring(1)));
                }
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (ExecutionException e)
        {
            logger.error("Failed to tab complete", e);
        }
        catch (TimeoutException e)
        {
            logger.debug("Timed out waiting for command suggestions", e);
        }
    }

}
