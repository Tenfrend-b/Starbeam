package dev.starbeam.fabric;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.command.PlatformCommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Brigadier binding for the shared {@code PlatformCommandService}: registers {@code /starbeam} and
 * forwards execution + tab completion to the loader-neutral command layer, so Fabric gets the same
 * command set as Paper: {@code status groups at set break build selftest audit auditdeep save
 * archivecheck archiveload sbm-save sbm-verify sbm-load sbm-info regions region oracle notify perf
 * glass viz api runtime bench reload help}.
 *
 * <p>The tree is intentionally a single greedy argument: the shared layer owns the argument grammar
 * and localisation. Brigadier supplies the root literal, permission gate (vanilla permission level 2
 * = gamemasters/op; console/RCON pass), suggestions from {@code PlatformCommandService.complete}
 * and message delivery. A wrapped {@link PlatformCommandSource} gives the shared layer sender name,
 * world, position and permission checks.
 */
final class FabricCommands {
    /** Fallback top-level names (used for suggestions before the service is up). */
    private static final List<String> TOP_LEVEL = List.of(
            "status", "groups", "at", "set", "break", "build", "selftest", "audit", "auditdeep",
            "save", "archivecheck", "archiveload", "sbm-save", "sbm-verify", "sbm-load", "sbm-info",
            "regions", "region", "oracle", "notify", "perf", "glass", "viz", "api", "runtime",
            "bench", "reload", "help");

    private FabricCommands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("starbeam")
                // Paper's starbeam.admin defaults to op; level 2 = gamemasters/op in vanilla.
                .requires(src -> FabricCompat.hasCommandPermission(src, 2))
                .executes(ctx -> execute(ctx, new String[]{"help"}))
                .then(Commands.argument("args", StringArgumentType.greedyString())
                        .suggests(FabricCommands::suggest)
                        .executes(ctx -> execute(ctx, tokenize(StringArgumentType.getString(ctx, "args")))));
        dispatcher.register(root);
    }

    private static int execute(CommandContext<CommandSourceStack> ctx, String[] args) {
        CommandSourceStack src = ctx.getSource();
        PlatformService service = StarbeamFabric.serviceOrNull();
        if (service == null) {
            String why = StarbeamFabric.lastFailure() != null
                    ? StarbeamFabric.lastFailure() : StarbeamFabric.lastStartReport();
            src.sendSystemMessage(Component.literal("[Starbeam] adapter is not running: " + why));
            return 0;
        }
        String[] effective = args.length == 0 ? new String[]{"help"} : args;
        try {
            service.commands().execute(new FabricCommandSource(src), effective);
            return 1;
        } catch (Throwable t) {
            src.sendSystemMessage(Component.literal("[Starbeam] command failed: " + t));
            return 0;
        }
    }

    private static CompletableFuture<Suggestions> suggest(CommandContext<CommandSourceStack> ctx, SuggestionsBuilder builder) {
        String remaining = builder.getRemaining();
        PlatformService service = StarbeamFabric.serviceOrNull();
        List<String> options = null;
        if (service != null) {
            try {
                String[] tokens = tokenizeForCompletion(remaining);
                List<String> c = service.commands().complete(tokens);
                if (c != null) {
                    options = c;
                }
            } catch (Throwable ignored) {
                // fall through to the static list
            }
        }
        if (options == null || options.isEmpty()) {
            String prefix = currentTokenPrefix(remaining).toLowerCase(Locale.ROOT);
            options = new ArrayList<>();
            for (String s : TOP_LEVEL) {
                if (s.startsWith(prefix)) {
                    options.add(s);
                }
            }
        }
        for (String o : options) {
            if (o != null && !o.isBlank()) {
                builder.suggest(o);
            }
        }
        return builder.buildFuture();
    }

    /** Splits a command line into tokens; double quotes group words, backslash escapes a quote. */
    static String[] tokenize(String raw) {
        if (raw == null || raw.isBlank()) {
            return new String[0];
        }
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        boolean has = false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '"') {
                inQuote = !inQuote;
                has = true;
            } else if (ch == '\\' && i + 1 < raw.length() && (raw.charAt(i + 1) == '"' || raw.charAt(i + 1) == '\\')) {
                cur.append(raw.charAt(++i));
                has = true;
            } else if (Character.isWhitespace(ch) && !inQuote) {
                if (has || cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    has = false;
                }
            } else {
                cur.append(ch);
                has = true;
            }
        }
        if (has || cur.length() > 0) {
            out.add(cur.toString());
        }
        return out.toArray(new String[0]);
    }

    private static String currentTokenPrefix(String remaining) {
        int i = remaining.length() - 1;
        while (i >= 0 && !Character.isWhitespace(remaining.charAt(i))) {
            i--;
        }
        return remaining.substring(i + 1);
    }

    /**
     * Tokens for completion: the words typed so far, with the partial last word included (or an
     * empty trailing token when the input ends in whitespace so the service can list the next level).
     */
    private static String[] tokenizeForCompletion(String remaining) {
        if (remaining == null || remaining.isEmpty()) {
            return new String[0];
        }
        String trimmedEnd = remaining.stripTrailing();
        List<String> tokens = new ArrayList<>(Arrays.asList(tokenize(trimmedEnd)));
        if (remaining.length() != trimmedEnd.length()) {
            tokens.add("");
        }
        return tokens.toArray(new String[0]);
    }

    /** Adapter wrapper around a Brigadier source for the shared command layer. */
    static final class FabricCommandSource implements PlatformCommandSource {
        private final CommandSourceStack src;

        FabricCommandSource(CommandSourceStack src) {
            this.src = src;
        }

        @Override
        public String name() {
            String n = src.getTextName();
            return n == null || n.isBlank() ? "sender" : n;
        }

        @Override
        public boolean hasPermission(String permission) {
            return FabricCompat.hasCommandPermission(src, 2);
        }

        @Override
        public void sendMessage(String line) {
            src.sendSystemMessage(Component.literal(line == null ? "" : line));
        }

        @Override
        public String worldName() {
            try {
                return src.getLevel() == null ? null : FabricCompat.dimensionId(src.getLevel());
            } catch (RuntimeException e) {
                return null;
            }
        }

        @Override
        public int x() {
            return (int) Math.floor(src.getPosition().x);
        }

        @Override
        public int y() {
            return (int) Math.floor(src.getPosition().y);
        }

        @Override
        public int z() {
            return (int) Math.floor(src.getPosition().z);
        }

        @Override
        public boolean isPlayer() {
            return src.getEntity() != null;
        }
    }
}
