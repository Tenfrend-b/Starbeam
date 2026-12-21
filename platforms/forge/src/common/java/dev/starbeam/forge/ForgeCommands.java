package dev.starbeam.forge;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.command.PlatformCommandService;
import dev.starbeam.platform.command.PlatformCommandSource;
import net.minecraft.commands.CommandSourceStack;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static com.mojang.brigadier.builder.LiteralArgumentBuilder.literal;
import static com.mojang.brigadier.builder.RequiredArgumentBuilder.argument;

/**
 * Brigadier bridge for the shared {@code /starbeam} command backend.
 *
 * <p>The full command tree, argument parsing, permissions, i18n and behaviour live in the
 * loader-neutral {@link PlatformCommandService} ({@code service.commands()}). This bridge only
 * registers the root literal plus the {@code sb}/{@code star} aliases, forwards raw arguments
 * (split on whitespace) as {@code String[]}, and delegates tab completion. Every subcommand of
 * Paper's plugin is available: {@code status, groups, at, set, break, build, selftest, audit,
 * auditdeep, save, archivecheck, archiveload, sbm-save, sbm-verify, sbm-load, sbm-info, regions,
 * region ..., oracle ..., notify, perf ..., glass, viz, api, runtime ..., bench, reload, help}.</p>
 *
 * <p>Permission: the root requires Forge permission level 2 (op / console / RCON); the shared
 * command service additionally checks {@code starbeam.admin} through the wrapped
 * {@link PlatformCommandSource}.</p>
 */
public final class ForgeCommands {

    private static final Logger LOGGER = LogManager.getLogger(StarbeamForge.MODID);
    private static final int REQUIRED_PERMISSION_LEVEL = 2;

    private ForgeCommands() {
    }

    /** Registers {@code /starbeam} and its aliases on the given dispatcher. Idempotent per dispatcher. */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralCommandNode<CommandSourceStack> root = dispatcher.register(build("starbeam"));
        try {
            LiteralArgumentBuilder<CommandSourceStack> sb = literal("sb");
            sb.redirect(root);
            dispatcher.register(sb);
        } catch (Throwable ignored) {
            // alias already registered by another reload; non-fatal
        }
        try {
            LiteralArgumentBuilder<CommandSourceStack> star = literal("star");
            star.redirect(root);
            dispatcher.register(star);
        } catch (Throwable ignored) {
            // alias already registered by another reload; non-fatal
        }
        int subcommands = 0;
        try {
            PlatformService svc = StarbeamForge.serviceOrNull();
            if (svc != null && svc.commands() != null) {
                List<String> subs = svc.commands().subcommands();
                subcommands = subs == null ? 0 : subs.size();
            }
        } catch (Throwable ignored) {
            // diagnostics only
        }
        LOGGER.info("Starbeam Forge commands registered: /starbeam (aliases /sb, /star), {} shared subcommands", subcommands);
    }

    private static LiteralArgumentBuilder<CommandSourceStack> build(String name) {
        LiteralArgumentBuilder<CommandSourceStack> root = literal(name);
        root.requires(src -> Compat.hasPermission(src, REQUIRED_PERMISSION_LEVEL));
        root.executes(ctx -> execute(ctx.getSource(), new String[0]));
        RequiredArgumentBuilder<CommandSourceStack, String> args = argument("args", StringArgumentType.greedyString());
        args.executes(ctx -> execute(ctx.getSource(), split(StringArgumentType.getString(ctx, "args"))));
        args.suggests(ForgeCommands::suggest);
        root.then(args);
        return root;
    }

    private static int execute(CommandSourceStack source, String[] args) {
        PlatformService svc = StarbeamForge.serviceOrNull();
        if (svc == null) {
            Compat.sendMessage(source, "[Starbeam] service is not running");
            return 0;
        }
        try {
            PlatformCommandService commands = svc.commands();
            if (commands == null) {
                Compat.sendMessage(source, "[Starbeam] command backend is not available");
                return 0;
            }
            commands.execute(new ForgeCommandSource(source), args);
            return 1;
        } catch (Throwable t) {
            LOGGER.error("Starbeam command failed for args {}", Arrays.toString(args), t);
            try {
                Compat.sendMessage(source, "[Starbeam] command failed: " + t);
            } catch (Throwable ignored) {
                // never throw out of a Brigadier command
            }
            return 0;
        }
    }

    private static CompletableFuture<Suggestions> suggest(CommandContext<CommandSourceStack> ctx, SuggestionsBuilder builder) {
        PlatformService svc = StarbeamForge.serviceOrNull();
        if (svc == null) {
            return builder.buildFuture();
        }
        try {
            PlatformCommandService commands = svc.commands();
            if (commands == null) {
                return builder.buildFuture();
            }
            String remaining = builder.getRemaining();
            String trimmed = remaining.trim();
            String[] parts = trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+");
            String prefix;
            String[] args;
            if (parts.length == 0) {
                prefix = "";
                args = new String[0];
            } else if (remaining.endsWith(" ")) {
                prefix = "";
                args = parts;
            } else {
                prefix = parts[parts.length - 1];
                args = Arrays.copyOf(parts, parts.length - 1);
            }
            List<String> candidates = commands.complete(args);
            if (candidates != null) {
                for (String c : candidates) {
                    if (c != null && c.startsWith(prefix)) {
                        builder.suggest(c);
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.debug("Starbeam command completion failed: {}", t.toString());
        }
        return builder.buildFuture();
    }

    private static String[] split(String raw) {
        if (raw == null) {
            return new String[0];
        }
        String t = raw.trim();
        return t.isEmpty() ? new String[0] : t.split("\\s+");
    }

    /** Wraps a Brigadier source as a loader-neutral {@link PlatformCommandSource}. */
    private static final class ForgeCommandSource implements PlatformCommandSource {
        private final CommandSourceStack source;

        ForgeCommandSource(CommandSourceStack source) {
            this.source = source;
        }

        @Override
        public String name() {
            try {
                return Compat.sourceName(source);
            } catch (Throwable t) {
                return "sender";
            }
        }

        @Override
        public boolean hasPermission(String permission) {
            try {
                return Compat.hasPermission(source, REQUIRED_PERMISSION_LEVEL);
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public void sendMessage(String line) {
            try {
                Compat.sendMessage(source, line);
            } catch (Throwable t) {
                LOGGER.info("[chat] {}", line);
            }
        }

        @Override
        public String worldName() {
            try {
                return StarbeamForge.worldNameFor(Compat.sourceLevel(source));
            } catch (Throwable t) {
                return StarbeamForge.defaultWorldName();
            }
        }

        @Override
        public int x() {
            try {
                return Compat.sourceX(source);
            } catch (Throwable t) {
                return 0;
            }
        }

        @Override
        public int y() {
            try {
                return Compat.sourceY(source);
            } catch (Throwable t) {
                return 0;
            }
        }

        @Override
        public int z() {
            try {
                return Compat.sourceZ(source);
            } catch (Throwable t) {
                return 0;
            }
        }

        @Override
        public boolean isPlayer() {
            try {
                return Compat.sourceIsPlayer(source);
            } catch (Throwable t) {
                return false;
            }
        }
    }
}
